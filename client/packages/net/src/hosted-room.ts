import type { MessageInitShape } from "@bufbuild/protobuf";
import {
  LiveAckSchema,
  type LiveFrame,
  LiveFrameSchema,
  LiveInputSchema,
  RoomOperation as Op,
  QueueAction,
  QueuePhase,
  QueueRequestSchema,
  type QueueTicket,
  QueueTicketSchema,
  type ReplayFrame,
  ReplayListRequestSchema,
  ReplayListSchema,
  ReplayPageSchema,
  ReplayRequestSchema,
  RoomControlSchema,
  type RoomInvitation,
  RoomInvitationSchema,
  type RoomMatch,
  RoomRole,
  RoomViewSchema,
  SystemOp,
  type TeamChatEvent,
  TeamChatEventSchema,
  TeamChatHistorySchema,
  TeamChatRequestSchema,
  VoiceAccessSchema,
  type VoiceSignal,
  VoiceSignalSchema,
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

async function pause(ms: number, signal?: AbortSignal) {
  if (signal?.aborted || ms <= 0) return;
  await new Promise<void>((resolve) => {
    const finish = () => {
      clearTimeout(timer);
      signal?.removeEventListener("abort", finish);
      resolve();
    };
    const timer = setTimeout(finish, ms);
    signal?.addEventListener("abort", finish, { once: true });
  });
}

export interface OpenRoomOptions {
  requestId: string;
  moduleId: string;
  rulesVersion: number;
  firstRoom: bigint;
  roomCount: number;
  nickname: string;
  roomId?: bigint;
  inviteOnly?: boolean;
  role?: RoomRole;
  ticket?: Ticket;
}

export class HostedRoom {
  /** Một UUIDv7 cho cả lần cấp phòng, vào và nhận ghế. Thử lại chính yêu cầu này nếu mất phản hồi. */
  static async open(connection: Connection, options: OpenRoomOptions) {
    const { ticket, requestId, moduleId, rulesVersion, firstRoom, roomCount, nickname } = options;
    const roomId = options.roomId ?? BigInt(0);
    if (ticket && BigInt(ticket.roomId) !== roomId) throw new Error("Sai phòng");
    if (ticket?.key) checkTicket(ticket);
    const receipt = await connection.requestMessage(
      SystemOp.ROOM_CONTROL,
      RoomControlSchema,
      {
        operation: Op.OPEN,
        entry: { requestId, moduleId, rulesVersion, firstRoom, roomCount },
        nickname,
        inviteOnly: options.inviteOnly ?? false,
        role: options.role ?? RoomRole.PLAYER,
        invitationId: ticket?.invitationId ?? "",
        key: ticket?.key ?? "",
      },
      RoomViewSchema,
      { room: roomId },
    );
    const id = BigInt(receipt.roomId);
    if (
      id < firstRoom ||
      id >= firstRoom + BigInt(roomCount) ||
      (roomId && id !== roomId) ||
      !receipt.membershipId ||
      receipt.profile?.moduleId !== moduleId ||
      receipt.profile.rulesVersion !== rulesVersion
    )
      throw new Error("Biên nhận không khớp phòng");
    await connection.joinRoom(id);
    const room = new HostedRoom(connection, id);
    const snapshot = await room.view();
    if (snapshot.membershipId !== receipt.membershipId) throw new Error("Tư cách thành viên đã thay đổi");
    return { room, snapshot };
  }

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
  /** Tín hiệu tức thời. Không đưa SDP vào hàng đợi bền hoặc gửi lại sau khi nối phiên. */
  signalVoice(signal: MessageInitShape<typeof VoiceSignalSchema>) {
    return this.connection.requestMessage(SystemOp.ROOM_VOICE, VoiceSignalSchema, signal, VoiceAccessSchema, {
      room: this.roomId,
      timeoutMs: 4000,
    });
  }

  watchVoice(receive: (signal: VoiceSignal) => void) {
    return this.connection.subscribeMessage(SystemOp.VOICE_EVENT, VoiceSignalSchema, (event, env) => {
      if (BigInt(env.room) === this.roomId && BigInt(env.seq) === BigInt(0)) receive(event);
    });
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

  /** Chỉ lấy những trận của tài khoản đang đăng nhập và còn trong hạn lưu. */
  static replays(connection: Connection, beforeId = "") {
    return connection.requestMessage(SystemOp.REPLAY_LIST, ReplayListRequestSchema, { beforeId }, ReplayListSchema);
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
    if (match <= BigInt(0) || fromFrame < BigInt(0)) throw new RangeError("Mã trận hoặc vị trí không hợp lệ");
    let next = fromFrame;
    let previous = BigInt(0);
    for (;;) {
      const page = await this.replay(match, next);
      if (BigInt(page.roomId) !== this.roomId || BigInt(page.match) !== match || !page.frames.length)
        throw new Error("Sai bản phát lại");
      for (const frame of page.frames) {
        if (BigInt(frame.index) !== next) throw new Error("Sai thứ tự khung");
        if (BigInt(frame.elapsedMs) < previous) throw new Error("Thời gian phát lại bị đảo");
        previous = BigInt(frame.elapsedMs);
        yield frame;
        next += BigInt(1);
      }
      if (BigInt(page.nextFrame) === BigInt(0)) {
        if (page.frames.at(-1)?.stage !== "FINISHED") throw new Error("Thiếu kết thúc trận");
        return;
      }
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
    let started: number | undefined;
    if (signal?.aborted) return;
    for await (const frame of this.frames(match, options.fromFrame)) {
      if (signal?.aborted) return;
      // Bù thời gian đọc trang và dựng khung, không cộng dồn độ trễ lên toàn trận.
      const at = Number(frame.elapsedMs) / speed;
      const now = globalThis.performance?.now() ?? Date.now();
      started ??= now - at;
      await pause(started + at - now, signal);
      if (signal?.aborted) return;
      await show(frame);
      if (signal?.aborted) return;
    }
  }

  /** Chỉ đếm ngược để hiển thị. Máy chủ chốt hạn khi giữ khóa phòng. */
  remainingMs(match: RoomMatch): number | undefined {
    if (match.stage !== "PLAYING" || BigInt(match.turn) === BigInt(0)) return undefined;
    return Math.max(0, Math.ceil(Number(match.turnDeadlineMs) - this.connection.serverNow()));
  }

  playTurn(current: RoomMatch, actionId: string, command: number, payload: Uint8Array) {
    if (current.stage !== "PLAYING" || BigInt(current.turn) <= BigInt(0)) throw new RangeError("Thiếu lượt");
    return this.run(Op.PLAY, {
      match: current.match,
      play: { actionId, expectedVersion: current.version, turn: current.turn, command, payload },
    });
  }

  /** Gửi một mẫu điều khiển hoàn chỉnh. Không tự phát lại mẫu cũ sau khi nối lại. */
  input(match: bigint, sequence: bigint, payload: Uint8Array) {
    if (match <= BigInt(0) || sequence <= BigInt(0) || sequence > BigInt("9223372036854775807") || payload.length > 256)
      throw new RangeError("Mẫu điều khiển không hợp lệ");
    return this.connection.requestMessage(
      SystemOp.LIVE_INPUT,
      LiveInputSchema,
      { match, sequence, payload },
      LiveAckSchema,
      { room: this.roomId },
    );
  }

  watchLive(match: bigint, receive: (frame: LiveFrame) => void, afterTick = BigInt(0)) {
    let last = afterTick;
    return this.connection.subscribeMessage(SystemOp.LIVE_FRAME, LiveFrameSchema, (frame, env) => {
      if (BigInt(env.room) !== this.roomId || BigInt(frame.match) !== match || BigInt(frame.tick) <= last) return;
      last = BigInt(frame.tick);
      receive(frame);
    });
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
  /** Chỉ chờ đổi pha. Hủy chờ cục bộ không thay người chơi hủy vé hoặc nhận lời. */
  async wait(ticket: QueueTicket, signal?: AbortSignal) {
    let current = ticket;
    while (current.phase === QueuePhase.WAITING || current.phase === QueuePhase.CONFIRMED) {
      await pause(1000, signal);
      if (signal?.aborted) return current;
      current = await this.poll(current);
    }
    return current;
  }
  async join(ticket: QueueTicket, nickname?: string) {
    const current = await this.poll(ticket);
    if (current.phase !== QueuePhase.MATCHED || !BigInt(current.roomId)) throw new Error("Cặp đấu chưa sẵn sàng");
    const id = BigInt(current.roomId);
    const room = new HostedRoom(this.connection, id);
    if (!nickname) await this.connection.joinRoom(id);
    const view = nickname ? await room.enter(nickname) : await room.view();
    if (!view.current || BigInt(view.current.match) !== BigInt(current.match)) throw new Error("Trận đã thay đổi");
    return room;
  }
}
