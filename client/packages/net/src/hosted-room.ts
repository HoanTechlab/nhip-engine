import type { MessageInitShape } from "@bufbuild/protobuf";
import {
  RoomOperation as Op,
  RoomControlSchema,
  type RoomInvitation,
  RoomInvitationSchema,
  RoomRole,
  RoomViewSchema,
  SystemOp,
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
  play(match: bigint, expectedVersion: bigint, actionId: string, command: number, payload: Uint8Array) {
    return this.run(Op.PLAY, { match, play: { actionId, expectedVersion, command, payload } });
  }
}
