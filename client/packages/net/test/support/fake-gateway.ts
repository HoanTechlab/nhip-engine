import { create, fromBinary, type Message, toBinary } from "@bufbuild/protobuf";
import type { GenMessage } from "@bufbuild/protobuf/codegenv2";
import {
  AuthRequestSchema,
  AuthResponseSchema,
  type Balance,
  BalanceEventSchema,
  BalanceSchema,
  BalancesGetResponseSchema,
  Currency,
  EnvelopeSchema,
  ErrorCode,
  HelloRequestSchema,
  HelloResponseSchema,
  ResumeRequestSchema,
  ResumeResponseSchema,
  RoomMembershipSchema,
  RoomSnapshotResponseSchema,
  SystemOp,
  WalletOp,
} from "@bzn/protocol";
import type { SocketFactory, SocketLike } from "../../src/index.js";

// Gateway giả bằng TypeScript, mô phỏng đúng ngữ nghĩa của gateway Java thật (docs/agile/sprints/P0.2-S2.md):
// - phản hồi mang `rid`, KHÔNG mang `seq`; sự kiện mang `seq` tăng từ 1 theo phiên, `rid` = 0;
// - RESUME đúng thì phản hồi `ResumeResponse{next_seq}` rồi phát lại đúng phần lỡ; sai thì `RESUME_FAILED` và GIỮ socket mở;
// - chưa AUTH chỉ nhận HELLO/AUTH/RESUME/PING; AUTH lỗi thì báo lỗi rồi đóng;
// - rút êm: khung SERVER_DRAINING (kèm lỗi) rồi đóng 1001; hết giờ lệnh đổi trạng thái: OUTCOME_UNKNOWN,
//   không có ai nhận: UNAVAILABLE kèm retry_after_ms; giới hạn tần suất: RATE_LIMITED kèm retry_after_ms.
// Mọi giao khung đi qua queueMicrotask (hoặc setTimeout khi đặt latencyMs) để chạy dưới fake timer.

export const OP_ECHO = 2001;
export const OP_REJECT = 2002;
export const OP_PLACE_BET = 2010;
export const OP_ROOM_EVENT = 2101;

const enc = new TextEncoder();
const dec = new TextDecoder();

export function bytesOf<D extends GenMessage<Message>>(schema: D, init: Parameters<typeof create<D>>[1]): Uint8Array {
  return toBinary(schema, create(schema, init));
}

/** Thân lệnh đặt cược của game giả: `actionId|số tiền` (số nguyên, có thể lớn hơn 2^53). */
export function betBody(actionId: string, amount: number | bigint): Uint8Array {
  return enc.encode(`${actionId}|${amount}`);
}

export type Behavior =
  | { kind: "error"; code: ErrorCode; retryAfterMs?: number }
  | { kind: "silent" }
  /** Lệnh đã chạy nhưng gateway hết giờ chờ phòng: OUTCOME_UNKNOWN. */
  | { kind: "executeThenUnknown" }
  /** Lệnh đã chạy (tiền đã đi, sự kiện số dư đã phát) nhưng phản hồi bị mất trên đường về. */
  | { kind: "executeThenSilent" };

interface Ring {
  seq: number;
  frame: Uint8Array;
}

class Session {
  seq = 0;
  ring: Ring[] = [];
  rooms = new Set<bigint>();
  out: ServerConn | null = null;
  constructor(
    readonly id: string,
    readonly userId: bigint,
    readonly resumeToken: string,
    readonly gateway: FakeGateway,
  ) {}
}

/** Ví giả nhiều loại tiền, mỗi loại có `version` riêng (như ví thật). */
export class FakeWorld {
  private readonly balances = new Map<string, Balance>();
  readonly roomVersions = new Map<bigint, number>();
  /** actionId → số lần lệnh THỰC SỰ chạy (phải là 1) và kết quả trả cho lần đầu. */
  readonly executions = new Map<string, number>();
  readonly results = new Map<string, Uint8Array>();
  readonly gateways: FakeGateway[] = [];
  /** Nhật ký mọi khung lệnh tới phòng (kể cả lệnh trùng), để test đếm số lần gửi; `user` là chủ phiên đã gửi. */
  readonly commandLog: { op: number; body: Uint8Array; user: bigint }[] = [];

  private key(user: bigint, currency: Currency): string {
    return `${user}:${currency}`;
  }

  balance(user: bigint, currency: Currency): Balance | undefined {
    return this.balances.get(this.key(user, currency));
  }

  allBalances(user: bigint): Balance[] {
    return [...this.balances.entries()].filter(([k]) => k.startsWith(`${user}:`)).map(([, b]) => b);
  }

  /** Đổi số dư, tăng version của CHÍNH loại tiền đó; phát sự kiện nếu `publish`. */
  set(user: bigint, currency: Currency, amount: number | bigint, publish = true): Balance {
    const old = this.balance(user, currency);
    const b = create(BalanceSchema, {
      currency,
      amount: BigInt(amount),
      epoch: BigInt(1),
      version: BigInt(old?.version ?? 0) + BigInt(1),
    });
    this.balances.set(this.key(user, currency), b);
    if (publish) this.publishBalance(user, b);
    return b;
  }

  publishBalance(user: bigint, b: Balance): void {
    const body = bytesOf(BalanceEventSchema, { eventId: crypto.randomUUID(), balance: b });
    for (const g of this.gateways) g.publishUser(user, WalletOp.BALANCE_EVENT, body);
  }

  publishRoomEvent(room: bigint, payload: string): number {
    const version = (this.roomVersions.get(room) ?? 0) + 1;
    this.roomVersions.set(room, version);
    const body = enc.encode(`${version}|${payload}`);
    for (const g of this.gateways) g.publishRoom(room, OP_ROOM_EVENT, body);
    return version;
  }

  roomVersion(room: bigint): number {
    return this.roomVersions.get(room) ?? 0;
  }
}

class ServerConn {
  session: Session | null = null;
  helloDone = false;
  closed = false;
  constructor(
    readonly gateway: FakeGateway,
    readonly client: FakeClientSocket,
  ) {}

  send(frame: Uint8Array): void {
    if (this.closed) return;
    this.gateway.net.deliverToClient(this.client, frame);
  }

  close(code = 1000): void {
    if (this.closed) return;
    this.closed = true;
    this.gateway.net.closeFromServer(this.client, code);
  }
}

export interface FakeGatewayOptions {
  heartbeatMs?: number;
  /** Độ lệch đồng hồ gateway so với giờ máy (ms). */
  clockSkewMs?: number;
  ringSize?: number;
}

export class FakeGateway {
  up = true;
  readonly sessions = new Map<string, Session>();
  readonly conns = new Set<ServerConn>();
  readonly heartbeatMs: number;
  clockSkewMs: number;
  readonly ringSize: number;
  private sessionCounter = 0;
  private readonly script: { op: number; behavior: Behavior }[] = [];
  /** Số lệnh kế tiếp sẽ bị từ chối RATE_LIMITED. */
  rateLimitNext = 0;
  readonly received: { op: number; rid: bigint; room: bigint }[] = [];
  /** Phòng bị cô lập trả UNAVAILABLE liên tục cho tới khi được sửa. */
  readonly unavailableRooms = new Map<bigint, number>();
  resumeAttempts = 0;
  authCount = 0;
  /** Từ chối HELLO với VERSION_UNSUPPORTED (client quá cũ). */
  rejectProtocol = false;
  helloVersion = 1;
  helloLimit = 0;
  offeredVersion = 0;

  constructor(
    readonly net: FakeNetwork,
    readonly url: string,
    opts: FakeGatewayOptions = {},
  ) {
    this.heartbeatMs = opts.heartbeatMs ?? 1000;
    this.clockSkewMs = opts.clockSkewMs ?? 0;
    this.ringSize = opts.ringSize ?? 256;
  }

  /** Kịch bản: lệnh kế tiếp có `op` này sẽ gặp `behavior`. */
  failNext(op: number, behavior: Behavior): void {
    this.script.push({ op, behavior });
  }

  /** Chết đột ngột: mọi socket bị đóng không báo, phiên mất (RAM). */
  abort(): void {
    this.up = false;
    for (const c of [...this.conns]) c.close(1006);
    this.conns.clear();
    this.sessions.clear();
  }

  restart(): void {
    this.up = true;
  }

  /** Rút êm: ngừng nhận, báo SERVER_DRAINING rồi đóng 1001 (phiên vẫn còn vì tiến trình chưa chết). */
  drain(): void {
    this.up = false;
    const frame = toBinary(
      EnvelopeSchema,
      create(EnvelopeSchema, {
        op: SystemOp.SERVER_DRAINING,
        error: { code: ErrorCode.SERVER_DRAINING, message: "gateway draining", retryAfterMs: 1000 },
      }),
    );
    for (const c of [...this.conns]) {
      c.send(frame);
      c.close(1001);
    }
  }

  /** Ngắt TCP của mọi kết nối nhưng gateway và phiên vẫn sống (mạng chập chờn, đổi wifi). */
  dropConnections(): void {
    for (const c of [...this.conns]) c.close(1006);
  }

  publishUser(user: bigint, op: number, body: Uint8Array): void {
    if (!this.up) return;
    for (const s of this.sessions.values()) if (s.userId === user) this.emit(s, op, BigInt(0), body);
  }

  removeMember(room: bigint, user: bigint, reason: string) {
    const body = toBinary(RoomMembershipSchema, create(RoomMembershipSchema, { membershipId: "test", reason }));
    for (const session of this.sessions.values()) {
      if (session.userId === user && session.rooms.delete(room)) this.emit(session, SystemOp.ROOM_REMOVED, room, body);
    }
  }

  publishRoom(room: bigint, op: number, body: Uint8Array): void {
    if (!this.up) return;
    for (const s of this.sessions.values()) if (s.rooms.has(room)) this.emit(s, op, room, body);
  }

  /** Ép một sự kiện với seq tuỳ ý (để thử trùng/thiếu seq). */
  injectRaw(client: Session, frame: Uint8Array): void {
    client.out?.send(frame);
  }

  sessionOf(user: bigint): Session | undefined {
    return [...this.sessions.values()].find((s) => s.userId === user);
  }

  private emit(s: Session, op: number, room: bigint, body: Uint8Array): void {
    s.seq += 1;
    const frame = toBinary(EnvelopeSchema, create(EnvelopeSchema, { op, seq: BigInt(s.seq), room, body }));
    s.ring.push({ seq: s.seq, frame });
    if (s.ring.length > this.ringSize) s.ring.shift();
    s.out?.send(frame);
  }

  // ---------------------------------------------------------------- nhận khung từ client

  onOpen(conn: ServerConn): void {
    this.conns.add(conn);
  }

  onClose(conn: ServerConn): void {
    this.conns.delete(conn);
    if (conn.session && conn.session.out === conn) conn.session.out = null;
  }

  private reply(conn: ServerConn, op: number, rid: bigint, room: bigint, body: Uint8Array = new Uint8Array()): void {
    conn.send(toBinary(EnvelopeSchema, create(EnvelopeSchema, { op, rid, room, body })));
  }

  private error(
    conn: ServerConn,
    op: number,
    rid: bigint,
    room: bigint,
    code: ErrorCode,
    retryAfterMs = 0,
    message = "fake error",
  ): void {
    conn.send(
      toBinary(EnvelopeSchema, create(EnvelopeSchema, { op, rid, room, error: { code, message, retryAfterMs } })),
    );
  }

  onFrame(conn: ServerConn, bytes: Uint8Array): void {
    const env = fromBinary(EnvelopeSchema, bytes);
    // int64 từ protobuf-es có thể là chuỗi (chế độ không BigInt): chuẩn hoá để gateway giả chạy được ở cả hai chế độ.
    const op = env.op;
    const rid = BigInt(env.rid);
    const room = BigInt(env.room);
    this.received.push({ op, rid, room });
    const preAuth = op === SystemOp.HELLO || op === SystemOp.AUTH || op === SystemOp.RESUME || op === SystemOp.PING;
    if (!conn.session && !preAuth) {
      this.error(conn, op, rid, room, ErrorCode.UNAUTHENTICATED, 0, "authenticate first");
      conn.close(1008);
      return;
    }
    if (this.unavailableRooms.get(room) === op) {
      this.error(conn, op, rid, room, ErrorCode.UNAVAILABLE);
      return;
    }
    if (
      (op === SystemOp.ROOM_JOIN || op === SystemOp.ROOM_SNAPSHOT || op === WalletOp.BALANCES_GET) &&
      this.scripted(conn, op, rid, room)
    ) {
      return;
    }
    switch (op) {
      case SystemOp.PING:
        this.reply(conn, SystemOp.PONG, rid, BigInt(0));
        return;
      case SystemOp.HELLO: {
        const req = fromBinary(HelloRequestSchema, env.body);
        this.offeredVersion = req.maxProtocolVersion;
        if (this.rejectProtocol || (req.protocolVersion !== 0 && req.protocolVersion !== 1)) {
          this.error(conn, op, rid, BigInt(0), ErrorCode.VERSION_UNSUPPORTED);
          conn.close(1008);
          return;
        }
        conn.helloDone = true;
        this.reply(
          conn,
          op,
          rid,
          BigInt(0),
          bytesOf(HelloResponseSchema, {
            serverTimeMs: BigInt(this.net.now() + this.clockSkewMs),
            heartbeatMs: this.heartbeatMs,
            protocolVersion: this.helloVersion,
            maxFrameBytes: this.helloLimit,
          }),
        );
        return;
      }
      case SystemOp.AUTH:
        this.onAuth(conn, { op, rid, body: env.body });
        return;
      case SystemOp.RESUME:
        this.onResume(conn, { op, rid, body: env.body });
        return;
      case SystemOp.ROOM_JOIN:
        conn.session?.rooms.add(room);
        this.reply(conn, op, rid, room);
        return;
      case SystemOp.ROOM_LEAVE:
        conn.session?.rooms.delete(room);
        this.reply(conn, op, rid, room);
        return;
      case SystemOp.ROOM_SNAPSHOT: {
        const v = this.net.world.roomVersion(room);
        this.reply(
          conn,
          op,
          rid,
          room,
          bytesOf(RoomSnapshotResponseSchema, { roomId: room, version: BigInt(v), state: enc.encode(`state-${v}`) }),
        );
        return;
      }
      case WalletOp.BALANCES_GET: {
        const user = conn.session?.userId ?? BigInt(0);
        this.reply(
          conn,
          op,
          rid,
          BigInt(0),
          bytesOf(BalancesGetResponseSchema, { balances: this.net.world.allBalances(user) }),
        );
        return;
      }
      default:
        this.onCommand(conn, { op, rid, room, body: env.body });
    }
  }

  /** Hành vi cài sẵn (`failNext`) cho lệnh hệ thống của bước đồng bộ lại. Trả true nếu đã xử lý (im lặng hoặc lỗi). */
  private scripted(conn: ServerConn, op: number, rid: bigint, room: bigint): boolean {
    const i = this.script.findIndex((x) => x.op === op);
    if (i < 0) return false;
    const behavior = this.script.splice(i, 1)[0]?.behavior;
    if (behavior?.kind === "silent") return true;
    if (behavior?.kind === "error") {
      this.error(conn, op, rid, room, behavior.code, behavior.retryAfterMs ?? 0);
      return true;
    }
    return false;
  }

  private onAuth(conn: ServerConn, env: { op: number; rid: bigint; body: Uint8Array }): void {
    if (!conn.helloDone) {
      this.error(conn, env.op, env.rid, BigInt(0), ErrorCode.INVALID_ARGUMENT, 0, "HELLO required");
      conn.close(1008);
      return;
    }
    const token = fromBinary(AuthRequestSchema, env.body).accessToken;
    const m = /^jwt:(\d+)$/.exec(token);
    if (!m) {
      this.error(conn, env.op, env.rid, BigInt(0), ErrorCode.UNAUTHENTICATED, 0, "invalid token");
      conn.close(1008);
      return;
    }
    const userId = BigInt(m[1] as string);
    if (conn.session) {
      // Như gateway thật (ConnectionHandler.onAuth): AUTH lại chỉ để làm mới JWT, không được đổi user.
      if (conn.session.userId !== userId) {
        this.error(conn, env.op, env.rid, BigInt(0), ErrorCode.UNAUTHENTICATED, 0, "user mismatch");
        conn.close(1008);
        return;
      }
      this.reply(conn, env.op, env.rid, BigInt(0), bytesOf(AuthResponseSchema, authResponse(conn.session)));
      return;
    }
    this.authCount++;
    const s = new Session(`${this.url}#s${++this.sessionCounter}`, userId, `rt-${this.sessionCounter}`, this);
    this.sessions.set(s.id, s);
    conn.session = s;
    s.out = conn;
    this.reply(conn, env.op, env.rid, BigInt(0), bytesOf(AuthResponseSchema, authResponse(s)));
  }

  private onResume(conn: ServerConn, env: { op: number; rid: bigint; body: Uint8Array }): void {
    this.resumeAttempts++;
    const req = fromBinary(ResumeRequestSchema, env.body);
    const s = this.sessions.get(req.sessionId);
    const last = Number(req.lastSeq);
    const covers = !s || last >= s.seq || (s.ring[0] !== undefined && s.ring[0].seq <= last + 1);
    if (!conn.helloDone || conn.session || !s || s.resumeToken !== req.resumeToken || last > s.seq || !covers) {
      // Giữ socket mở để client AUTH ngay trên đó.
      this.error(conn, env.op, env.rid, BigInt(0), ErrorCode.RESUME_FAILED, 0, "resume failed: resync required");
      return;
    }
    this.reply(conn, env.op, env.rid, BigInt(0), bytesOf(ResumeResponseSchema, { nextSeq: BigInt(s.seq + 1) }));
    for (const r of s.ring) if (r.seq > last) conn.send(r.frame);
    const old = s.out;
    s.out = conn;
    conn.session = s;
    if (old && old !== conn) old.close(1000);
  }

  private onCommand(conn: ServerConn, env: { op: number; rid: bigint; room: bigint; body: Uint8Array }): void {
    const { op, rid, room, body } = env;
    this.net.world.commandLog.push({ op, body, user: conn.session?.userId ?? BigInt(0) });
    if (this.rateLimitNext > 0) {
      this.rateLimitNext--;
      this.error(conn, op, rid, room, ErrorCode.RATE_LIMITED, 500, "rate limited");
      return;
    }
    const i = this.script.findIndex((x) => x.op === op);
    const behavior = i >= 0 ? this.script.splice(i, 1)[0]?.behavior : undefined;
    if (behavior?.kind === "silent") return;
    if (behavior?.kind === "error") {
      this.error(conn, op, rid, room, behavior.code, behavior.retryAfterMs ?? 0);
      return;
    }
    const result = this.execute(conn, op, body);
    if (behavior?.kind === "executeThenSilent") return;
    if (behavior?.kind === "executeThenUnknown") {
      this.error(conn, op, rid, room, ErrorCode.OUTCOME_UNKNOWN, 0, "no reply in time; check by actionId");
      return;
    }
    if (result === "reject") {
      this.error(conn, op, rid, room, ErrorCode.INSUFFICIENT_FUNDS);
      return;
    }
    this.reply(conn, op, rid, room, result);
  }

  /** Thực thi lệnh của game giả; chống trùng theo actionId như phòng thật (ADR-0006/0009). */
  private execute(conn: ServerConn, op: number, body: Uint8Array): Uint8Array | "reject" {
    const world = this.net.world;
    if (op === OP_ECHO) return body;
    if (op === OP_REJECT) return "reject";
    if (op === OP_PLACE_BET) {
      const [actionId, amountText] = dec.decode(body).split("|") as [string, string];
      const prior = world.results.get(actionId);
      if (prior) return prior;
      world.executions.set(actionId, (world.executions.get(actionId) ?? 0) + 1);
      const user = conn.session?.userId ?? BigInt(0);
      const bal = world.balance(user, Currency.VIN);
      // Số nguyên chính xác, không qua Number: số dư và tiền cược có thể lớn hơn 2^53.
      const amount = BigInt(amountText);
      if (!bal || BigInt(bal.amount) < amount) {
        const out = enc.encode(`REJECT:${actionId}`);
        world.results.set(actionId, out);
        return "reject";
      }
      world.set(user, Currency.VIN, BigInt(bal.amount) - amount, true);
      const out = enc.encode(`OK:${actionId}`);
      world.results.set(actionId, out);
      return out;
    }
    return new Uint8Array();
  }
}

function authResponse(s: Session) {
  return { userId: s.userId, sessionId: s.id, resumeToken: s.resumeToken };
}

export class FakeClientSocket implements SocketLike {
  binaryType = "blob";
  onopen: ((event: unknown) => void) | null = null;
  onmessage: ((event: { data: unknown }) => void) | null = null;
  onclose: ((event: { code?: number; reason?: string }) => void) | null = null;
  onerror: ((event: unknown) => void) | null = null;
  /** Gateway "nuốt" khung mà không đóng (mạng treo): dùng để thử chết heartbeat. */
  blackholed = false;
  closed = false;
  conn: ServerConn | null = null;

  constructor(
    private readonly net: FakeNetwork,
    readonly url: string,
  ) {}

  send(data: Uint8Array): void {
    if (this.closed) throw new Error("socket đóng");
    if (this.blackholed) return;
    const bytes = new Uint8Array(data);
    this.net.later(() => {
      if (this.conn && !this.conn.closed && !this.blackholed) this.conn.gateway.onFrame(this.conn, bytes);
    });
  }

  close(code = 1000): void {
    if (this.closed) return;
    this.closed = true;
    const conn = this.conn;
    this.net.later(() => {
      if (conn) {
        conn.closed = true;
        conn.gateway.onClose(conn);
      }
    });
    void code;
  }
}

/** Mạng giả: nhiều gateway chung một thế giới (ví, phòng); trả về `socketFactory` cho `Connection`. */
export class FakeNetwork {
  readonly world = new FakeWorld();
  readonly gateways = new Map<string, FakeGateway>();
  readonly sockets: FakeClientSocket[] = [];
  /** Độ trễ một chiều (ms); 0 thì giao bằng microtask. */
  latencyMs = 0;
  now: () => number = () => Date.now();

  addGateway(url: string, opts?: FakeGatewayOptions): FakeGateway {
    const g = new FakeGateway(this, url, opts);
    this.gateways.set(url, g);
    this.world.gateways.push(g);
    return g;
  }

  later(fn: () => void): void {
    if (this.latencyMs > 0) setTimeout(fn, this.latencyMs);
    else queueMicrotask(fn);
  }

  readonly socketFactory: SocketFactory = (url) => {
    const sock = new FakeClientSocket(this, url);
    this.sockets.push(sock);
    const g = this.gateways.get(url);
    this.later(() => {
      if (sock.closed) return;
      if (!g?.up) {
        sock.closed = true;
        sock.onerror?.({});
        sock.onclose?.({ code: 1006 });
        return;
      }
      const conn = new ServerConn(g, sock);
      sock.conn = conn;
      g.onOpen(conn);
      sock.onopen?.({});
    });
    return sock;
  };

  deliverToClient(client: FakeClientSocket, frame: Uint8Array): void {
    this.later(() => {
      if (client.closed || client.blackholed) return;
      const copy = frame.slice();
      client.onmessage?.({ data: copy.buffer });
    });
  }

  closeFromServer(client: FakeClientSocket, code: number): void {
    this.later(() => {
      const conn = client.conn;
      if (conn) conn.gateway.onClose(conn);
      if (client.closed) return;
      client.closed = true;
      client.onclose?.({ code });
    });
  }

  /** Socket client cuối cùng đã mở tới `url`. */
  lastSocket(url?: string): FakeClientSocket | undefined {
    const list = url ? this.sockets.filter((s) => s.url === url) : this.sockets;
    return list[list.length - 1];
  }
}
