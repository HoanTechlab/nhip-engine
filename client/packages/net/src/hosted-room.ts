import type { MessageInitShape } from "@bufbuild/protobuf";
import {
  RoomOperation as Op,
  QueueAction,
  QueuePhase,
  QueueRequestSchema,
  type QueueTicket,
  QueueTicketSchema,
  type ReplayFrame,
  ReplayPageSchema,
  ReplayRequestSchema,
  RoomControlSchema,
  type RoomInvitation,
  RoomInvitationSchema,
  RoomRole,
  RoomViewSchema,
  SystemOp,
  type TeamChatEvent,
  TeamChatEventSchema,
  TeamChatHistorySchema,
  TeamChatRequestSchema,
} from "@bzn/protocol";
import type { Connection } from "./connection.js";

type Ticket = Pick<RoomInvitation, "roomId" | "invitationId" | "key">;

function checkTicket(ticket: Ticket) {
  if (
    BigInt(ticket.roomId) <= BigInt(0) ||
    BigInt(ticket.roomId) > BigInt("9223372036854775807") ||
    !/^[0-9a-f]{8}-[0-9a-f]{4}-7[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/.test(ticket.invitationId) ||
    !/^[A-Za-z0-9_-]{43}$/.test(ticket.key)
  )
    throw new Error("Lời mời không hợp lệ");
}

/** Giữ khóa trong fragment để trình duyệt không gửi cho máy chủ web. */
export function invitationLink(base: string, ticket: Ticket) {
  checkTicket(ticket);
  const url = new URL(base);
  if (url.protocol !== "https:" || url.username || url.password) throw new Error("Cần địa chỉ HTTPS của ứng dụng");
  url.hash = new URLSearchParams({
    room: String(ticket.roomId),
    invitation: ticket.invitationId,
    key: ticket.key,
  }).toString();
  return url.href;
}

export function parseInvitationLink(link: string): Ticket {
  const url = new URL(link);
  const params = new URLSearchParams(url.hash.slice(1));
  const id = params.get("room") ?? "";
  if (url.protocol !== "https:" || !/^[1-9][0-9]{0,18}$/.test(id)) throw new Error("Địa chỉ phòng không hợp lệ");
  const ticket = { roomId: BigInt(id), invitationId: params.get("invitation") ?? "", key: params.get("key") ?? "" };
  checkTicket(ticket);
  return ticket;
}

export class HostedRoom {
  constructor(
    private readonly connection: Connection,
    readonly roomId: bigint,
  ) {}

  private run(operation: Op, fields: MessageInitShape<typeof RoomControlSchema> = {}) {
    return this.connection.requestMessage(
      SystemOp.ROOM_CONTROL,
      RoomControlSchema,
      { ...fields, operation },
      RoomViewSchema,
      { room: this.roomId },
    );
  }

  private async join(operation: Op, fields: MessageInitShape<typeof RoomControlSchema>) {
    await this.run(operation, fields);
    await this.connection.joinRoom(this.roomId);
    return this.view();
  }

  create(nickname: string, inviteOnly = false) {
    return this.join(Op.CREATE, { nickname, inviteOnly });
  }
  enter(nickname: string, role = RoomRole.PLAYER) {
    return this.join(Op.ENTER, { nickname, role });
  }
  async accept(ticket: Ticket, nickname: string) {
    if (BigInt(ticket.roomId) !== this.roomId) throw new Error("Sai phòng");
    return this.join(Op.ACCEPT, { nickname, invitationId: ticket.invitationId, key: ticket.key });
  }

  /** Chỉ gọi khi người dùng chủ động xác nhận vẫn đang theo dõi. */
  stay() {
    return this.run(Op.STAY);
  }
  leave() {
    return this.connection.leaveRoom(this.roomId);
  }
  view() {
    return this.run(Op.VIEW);
  }
  standings() {
    return this.run(Op.STANDINGS);
  }
  history(before = BigInt(0)) {
    return this.run(Op.HISTORY, { match: before });
  }
  async invite(target = BigInt(0), role = RoomRole.PLAYER) {
    const invitation = (await this.run(Op.INVITE, { target, role })).invitation;
    if (!invitation) throw new Error("Thiếu lời mời");
    return invitation;
  }
  static onInvitation(connection: Connection, receive: (ticket: RoomInvitation) => void) {
    return connection.subscribeMessage(SystemOp.ROOM_INVITED, RoomInvitationSchema, receive);
  }
  onChange(refresh: () => void) {
    return this.connection.subscribe(SystemOp.ROOM_CHANGED, (env) => {
      if (BigInt(env.room) === this.roomId) refresh();
    });
  }
  revoke(invitationId: string) {
    return this.run(Op.REVOKE, { invitationId });
  }
  transfer(target: bigint) {
    return this.run(Op.TRANSFER, { target });
  }
  kick(target: bigint, lastMatch: bigint) {
    return this.run(Op.KICK, { target, match: lastMatch });
  }
  schedule(target: bigint, match: bigint, enable = true) {
    return this.run(enable ? Op.SCHEDULE : Op.UNSCHEDULE, { target, match });
  }
  takeSeat(seat: number) {
    return this.run(Op.TAKE_SEAT, { seat });
  }
  stand() {
    return this.run(Op.STAND);
  }
  ready(enable = true) {
    return this.run(enable ? Op.READY : Op.UNREADY);
  }
  start(lastMatch: bigint) {
    return this.run(Op.START, { match: lastMatch });
  }
  propose(match: bigint, proposal: "STOP" | "RESTART") {
    return this.run(Op[proposal], { match });
  }
  vote(match: bigint, voteId: string, yes: boolean) {
    return this.run(yes ? Op.YES : Op.NO, { match, voteId });
  }
  teamChat(match: bigint, text: string) {
    return this.connection.requestMessage(
      SystemOp.TEAM_CHAT,
      TeamChatRequestSchema,
      { match, text },
      TeamChatEventSchema,
      { room: this.roomId },
    );
  }

  removeTeamMessage(match: bigint, removeMessageId: bigint) {
    return this.connection.requestMessage(
      SystemOp.TEAM_CHAT,
      TeamChatRequestSchema,
      { match, removeMessageId },
      TeamChatEventSchema,
      { room: this.roomId },
    );
  }

  teamHistory(match: bigint) {
    return this.connection.requestMessage(
      SystemOp.TEAM_HISTORY,
      TeamChatRequestSchema,
      { match },
      TeamChatHistorySchema,
      { room: this.roomId },
    );
  }

  watchTeam(match: bigint, receive: (event: TeamChatEvent) => void) {
    return this.connection.subscribeMessage(SystemOp.TEAM_EVENT, TeamChatEventSchema, (event, env) => {
      if (
        BigInt(env.room) === this.roomId &&
        BigInt(event.match) === match &&
        event.message &&
        BigInt(event.message.roomId) === this.roomId
      )
        receive(event);
    });
  }

  replay(match: bigint, fromFrame = BigInt(0)) {
    return this.connection.requestMessage(
      SystemOp.MATCH_REPLAY,
      ReplayRequestSchema,
      { match, fromFrame },
      ReplayPageSchema,
      { room: this.roomId },
    );
  }

  /** Bắt đầu ở khung tùy chọn. Tạm dừng bằng cách ngừng đọc, tiếp tục bằng next(). */
  async *frames(match: bigint, fromFrame = BigInt(0)): AsyncGenerator<ReplayFrame> {
    let next = fromFrame;
    for (;;) {
      const page = await this.replay(match, next);
      if (BigInt(page.roomId) !== this.roomId || BigInt(page.match) !== match || !page.frames.length)
        throw new Error("Sai bản phát lại");
      for (const frame of page.frames) {
        if (BigInt(frame.index) !== next) throw new Error("Sai thứ tự khung");
        yield frame;
        next += BigInt(1);
      }
      if (BigInt(page.nextFrame) === BigInt(0)) return;
      if (BigInt(page.nextFrame) !== next) throw new Error("Thiếu khung phát lại");
    }
  }

  async playback(
    match: bigint,
    show: (frame: ReplayFrame) => void | Promise<void>,
    options: { fromFrame?: bigint; speed?: number; signal?: AbortSignal } = {},
  ) {
    const { speed = 1, signal } = options;
    if (!Number.isFinite(speed) || speed < 0.25 || speed > 16) throw new RangeError("Tốc độ từ 0,25 đến 16");
    let previous: number | undefined;
    if (signal?.aborted) return;
    for await (const frame of this.frames(match, options.fromFrame)) {
      if (signal?.aborted) return;
      const at = Number(frame.elapsedMs);
      if (previous !== undefined && at > previous)
        await new Promise<void>((resolve) => {
          const finish = () => {
            clearTimeout(timer);
            signal?.removeEventListener("abort", finish);
            resolve();
          };
          const timer = setTimeout(finish, (at - Number(previous)) / speed);
          signal?.addEventListener("abort", finish, { once: true });
        });
      if (signal?.aborted) return;
      await show(frame);
      if (signal?.aborted) return;
      previous = at;
    }
  }

  play(match: bigint, expectedVersion: bigint, actionId: string, command: number, payload: Uint8Array) {
    return this.run(Op.PLAY, { match, play: { actionId, expectedVersion, command, payload } });
  }
}

/** Dùng một phòng mẫu để xác định trò, phiên bản luật và mùa do máy chủ công bố. */
export class RankedQueue {
  constructor(
    private readonly connection: Connection,
    readonly referenceRoom: bigint,
  ) {}

  private run(action: QueueAction, ticket?: QueueTicket, nickname = "") {
    return this.connection.requestMessage(
      SystemOp.MATCHMAKING,
      QueueRequestSchema,
      { action, nickname, ticketId: ticket?.ticketId ?? "", offerId: ticket?.offerId ?? "" },
      QueueTicketSchema,
      { room: this.referenceRoom },
    );
  }

  find(nickname: string) {
    return this.run(QueueAction.FIND, undefined, nickname);
  }
  poll(ticket: QueueTicket) {
    return this.run(QueueAction.POLL, ticket);
  }
  accept(ticket: QueueTicket) {
    return this.run(QueueAction.ACCEPT, ticket);
  }
  cancel(ticket: QueueTicket) {
    return this.run(QueueAction.CANCEL, ticket);
  }
  async join(ticket: QueueTicket) {
    const current = await this.poll(ticket);
    if (current.phase !== QueuePhase.MATCHED || !BigInt(current.roomId)) throw new Error("Cặp đấu chưa sẵn sàng");
    const id = BigInt(current.roomId);
    await this.connection.joinRoom(id);
    const room = new HostedRoom(this.connection, id);
    const view = await room.view();
    if (!view.current || BigInt(view.current.match) !== BigInt(current.match)) throw new Error("Trận đã thay đổi");
    return room;
  }
}
