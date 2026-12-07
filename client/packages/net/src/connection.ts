import {
  create,
  fromBinary,
  type Message,
  type MessageInitShape,
  type MessageShape,
  toBinary,
} from "@bufbuild/protobuf";
import type { GenMessage } from "@bufbuild/protobuf/codegenv2";
import {
  AuthRequestSchema,
  AuthResponseSchema,
  type Balance,
  BalanceEventSchema,
  BalancesGetRequestSchema,
  BalancesGetResponseSchema,
  type Envelope,
  EnvelopeSchema,
  ErrorCode,
  HelloRequestSchema,
  HelloResponseSchema,
  ResumeRequestSchema,
  ResumeResponseSchema,
  RoomSnapshotRequestSchema,
  type RoomSnapshotResponse,
  RoomSnapshotResponseSchema,
  SystemOp,
  WalletOp,
} from "@bzn/protocol";
import { backoffDelay } from "./backoff.js";
import { ServerClock } from "./clock.js";
import { Emitter } from "./emitter.js";
import {
  type BznNetError,
  ClosedError,
  ConnectionLostError,
  GatewayError,
  gatewayErrorFrom,
  NotConnectedError,
  RequestTimeoutError,
} from "./errors.js";
import { type PendingAction, PendingActionStore } from "./pending-actions.js";
import { defaultSocketFactory, defaultTimers, type SocketFactory, type SocketLike, type Timers } from "./socket.js";
import { type KeyValueStorage, MemoryStorage } from "./storage.js";

/** Số hiệu phiên bản giao thức mà client này nói (HelloRequest.protocol_version). */
export const PROTOCOL_VERSION = 1;

export type ConnectionState =
  | "idle"
  | "connecting"
  | "handshaking"
  | "resuming"
  | "authenticating"
  | "resyncing"
  | "ready"
  | "backoff"
  | "stopped";

export interface ConnectionOptions {
  /** Danh sách gateway (ws:// hoặc wss://, đường dẫn /ws). Xoay vòng khi lỗi hoặc rút êm. Token không bao giờ nằm trên URL. */
  urls: readonly string[];
  /** Lấy JWT mới cho mỗi lần AUTH (có thể làm mới phiên đăng nhập). */
  getToken: () => Promise<string>;
  clientVersion: string;
  platform: string;
  /** Kho lưu bền cho lệnh đang chờ. Mặc định: trong bộ nhớ (KHÔNG sống qua khởi động lại app). */
  storage?: KeyValueStorage;
  /** Khoá lưu lệnh đang chờ; nên chứa mã user để hai tài khoản trên một máy không dùng chung. */
  storageKey?: string;
  socketFactory?: SocketFactory;
  timers?: Timers;
  /** Trả số trong [0, 1). Mặc định Math.random. */
  random?: () => number;
  /** Giờ máy (ms). Mặc định Date.now. */
  now?: () => number;
  backoffBaseMs?: number;
  backoffCapMs?: number;
  requestTimeoutMs?: number;
  /** Thời gian chờ mở socket. */
  connectTimeoutMs?: number;
  /** Không có khung nào trong `heartbeat_ms * hệ số này` thì coi socket đã chết. Mặc định 2. */
  deadAfterHeartbeats?: number;
  /** Thử RESUME cả khi đã đổi sang URL gateway khác (mặc định false: phiên chỉ sống ở một gateway nên đi thẳng AUTH). */
  tryResumeOnOtherGateway?: boolean;
  /** Lùi khi gửi lại lệnh đang chờ gặp lỗi tạm thời. */
  actionRetryBaseMs?: number;
  actionRetryCapMs?: number;
  onStateChange?: (state: ConnectionState, previous: ConnectionState) => void;
  /** Lỗi trong handler sự kiện của ứng dụng. Mặc định: console.error. */
  onHandlerError?: (error: unknown) => void;
}

export interface ResyncedEvent {
  /** Vì sao đồng bộ lại: "connect", "resume-failed", "gateway-switch", "gap", "server", ... */
  reason: string;
  balances: Balance[];
  snapshots: RoomSnapshotResponse[];
  /** Phòng không vào lại hoặc không lấy được ảnh chụp (lỗi dứt khoát); đã bị bỏ khỏi danh sách phòng. */
  failedRooms: bigint[];
}

export interface ActionSettled {
  actionId: string;
  ok: boolean;
  /** Phản hồi thành công. */
  reply?: Envelope;
  /** Lỗi dứt khoát của server. */
  error?: GatewayError;
}

export interface ConnectionEvents {
  state: { state: ConnectionState; previous: ConnectionState };
  authenticated: { userId: bigint; sessionId: string };
  /** `resyncPending`: còn một lượt đồng bộ lại chưa xong từ trước khi rớt (thiếu seq, server đòi, đồng bộ dở); nó chạy ngay sau đó. */
  resumed: { nextSeq: bigint; resyncPending: boolean };
  resumeFailed: { reason: string };
  resynced: ResyncedEvent;
  /** Lấy lại số dư ngoài quy trình đồng bộ (trở lại tiền cảnh, gọi tay `refreshBalances`). */
  balances: { balances: Balance[]; reason: string };
  balance: { eventId: string; balance: Balance };
  /** Ảnh chụp của một phòng vừa vào (`joinRoom`). Đồng bộ lại đi qua `resynced`. */
  roomSnapshot: { snapshot: RoomSnapshotResponse };
  disconnected: { reason: string; url: string };
  draining: { url: string };
  gap: { expected: bigint; received: bigint };
  actionSettled: ActionSettled;
  error: { error: unknown; where: string };
}

interface PendingRequest {
  resolve(env: Envelope): void;
  reject(error: unknown): void;
  timer: unknown;
  op: number;
  onReply: ((env: Envelope) => void) | undefined;
}

interface SessionInfo {
  id: string;
  resumeToken: string;
  url: string;
  userId: bigint;
}

interface Deferred<T> {
  promise: Promise<T>;
  resolve(v: T): void;
  reject(e: unknown): void;
}

const ZERO = BigInt(0);
const EMPTY = new Uint8Array(0);
const DEFAULT_HEARTBEAT_MS = 15_000;
/** Số lần thử lại một yêu cầu của bước đồng bộ lại khi gặp RATE_LIMITED/UNAVAILABLE. */
const RESYNC_RETRIES = 3;

function deferred<T>(): Deferred<T> {
  let resolve!: (v: T) => void;
  let reject!: (e: unknown) => void;
  const promise = new Promise<T>((res, rej) => {
    resolve = res;
    reject = rej;
  });
  return { promise, resolve, reject };
}

/** int64 từ protobuf-es là bigint, trừ khi môi trường thiếu BigInt đầy đủ (khi đó là chuỗi): luôn đưa về bigint. */
function big(value: bigint | number | string): bigint {
  return typeof value === "bigint" ? value : BigInt(value);
}

function toBytes(data: unknown): Uint8Array | undefined {
  if (data instanceof ArrayBuffer) return new Uint8Array(data);
  if (ArrayBuffer.isView(data)) return new Uint8Array(data.buffer, data.byteOffset, data.byteLength);
  return undefined;
}

/**
 * Lỗi tạm thời của lệnh đang chờ: giữ lệnh, gửi lại đúng actionId (server chống trùng). `INTERNAL` thuộc nhóm này vì
 * gateway trả nó cả khi phòng đã chạy lệnh nhưng trả lời hỏng ("bad reply from upstream"): kết quả chưa rõ, không
 * được báo thất bại. `ROOM_MOVED`: phòng đổi chủ, lệnh chưa được chủ mới nhận; gửi lại khi định tuyến cập nhật.
 */
function isTransientForAction(error: GatewayError): boolean {
  return (
    error.code === ErrorCode.OUTCOME_UNKNOWN ||
    error.code === ErrorCode.INTERNAL ||
    error.code === ErrorCode.ROOM_MOVED ||
    error.code === ErrorCode.UNAVAILABLE ||
    error.code === ErrorCode.RATE_LIMITED ||
    error.code === ErrorCode.SERVER_DRAINING ||
    error.code === ErrorCode.UNAUTHENTICATED
  );
}

/**
 * Một kết nối WebSocket tới gateway cho mọi game (ADR-0002, ADR-0003, ADR-0010).
 *
 * Vòng đời một socket: HELLO, rồi RESUME (nếu còn phiên) hoặc AUTH + đồng bộ lại, rồi `ready`. Mọi chuyển
 * trạng thái đi qua `setState`. Mỗi socket có một "thế hệ" (`gen`); callback của socket cũ bị bỏ qua.
 */
export class Connection {
  private readonly opts: Required<
    Pick<
      ConnectionOptions,
      | "backoffBaseMs"
      | "backoffCapMs"
      | "requestTimeoutMs"
      | "connectTimeoutMs"
      | "deadAfterHeartbeats"
      | "tryResumeOnOtherGateway"
      | "actionRetryBaseMs"
      | "actionRetryCapMs"
    >
  >;
  private readonly urls: readonly string[];
  private readonly getToken: () => Promise<string>;
  private readonly socketFactory: SocketFactory;
  private readonly timers: Timers;
  private readonly random: () => number;
  private readonly now: () => number;
  private readonly emitter: Emitter<ConnectionEvents>;
  private readonly clock: ServerClock;
  private readonly store: PendingActionStore;
  private readonly clientVersion: string;
  private readonly platform: string;

  private currentState: ConnectionState = "idle";
  private gen = 0;
  private socket: SocketLike | null = null;
  private urlIndex = 0;
  private attempt = 0;
  private linkEstablished = false;
  private reconnectTimer: unknown;
  private connectTimer: unknown;
  private pingTimer: unknown;
  private deadTimer: unknown;
  private heartbeatMs = DEFAULT_HEARTBEAT_MS;
  private lastRx = 0;
  private ridCounter = 0;
  private readonly requests = new Map<bigint, PendingRequest>();
  private session: SessionInfo | null = null;
  private lastSeq = ZERO;
  private readonly joined = new Map<bigint, Uint8Array>();
  private readonly subscribers = new Map<number, Set<(env: Envelope) => void>>();
  /** Lý do của lượt đồng bộ lại đang chạy (chặn hoặc nền). */
  private resyncRunning: string | undefined;
  /**
   * Lượt đồng bộ lại còn nợ: yêu cầu tới khi chưa `ready` hoặc khi đang chạy một lượt, hoặc lượt đang chạy bị cắt
   * ngang vì rớt kết nối. Giữ qua các lần nối lại: RESUME chỉ phát lại sau `lastSeq`, không bù phần đã thiếu trước đó.
   */
  private resyncOwed: string | undefined;
  private readonly pauses = new Map<unknown, (e: unknown) => void>();

  private readonly waiters = new Map<string, Deferred<Envelope>>();
  private readonly inFlight = new Set<string>();
  private readonly actionAttempts = new Map<string, number>();
  private readonly actionTimers = new Map<string, unknown>();

  constructor(options: ConnectionOptions) {
    if (options.urls.length === 0) throw new Error("cần ít nhất một URL gateway");
    this.urls = [...options.urls];
    this.getToken = options.getToken;
    this.clientVersion = options.clientVersion;
    this.platform = options.platform;
    this.socketFactory = options.socketFactory ?? defaultSocketFactory;
    this.timers = options.timers ?? defaultTimers;
    this.random = options.random ?? Math.random;
    this.now = options.now ?? (() => Date.now());
    this.opts = {
      backoffBaseMs: options.backoffBaseMs ?? 500,
      backoffCapMs: options.backoffCapMs ?? 30_000,
      requestTimeoutMs: options.requestTimeoutMs ?? 10_000,
      connectTimeoutMs: options.connectTimeoutMs ?? 10_000,
      deadAfterHeartbeats: options.deadAfterHeartbeats ?? 2,
      tryResumeOnOtherGateway: options.tryResumeOnOtherGateway ?? false,
      actionRetryBaseMs: options.actionRetryBaseMs ?? 500,
      actionRetryCapMs: options.actionRetryCapMs ?? 10_000,
    };
    this.emitter = new Emitter<ConnectionEvents>(
      options.onHandlerError ?? ((e) => console.error("[bzn/net] handler lỗi", e)),
    );
    this.clock = new ServerClock(this.now);
    this.store = new PendingActionStore(
      options.storage ?? new MemoryStorage(),
      options.storageKey ?? "bzn.pending-actions",
      (error) => this.emitter.emit("error", { error, where: "pending-actions persist" }),
    );
    if (this.store.loadError !== undefined) {
      queueMicrotask(() => this.emitter.emit("error", { error: this.store.loadError, where: "pending-actions" }));
    }
    if (options.onStateChange) this.emitter.on("state", (e) => options.onStateChange?.(e.state, e.previous));
  }

  // ---------------------------------------------------------------- API công khai

  get state(): ConnectionState {
    return this.currentState;
  }

  /** Số lệnh đang chờ (kể cả đã nạp lại từ kho sau khi khởi động). */
  get pendingActionCount(): number {
    return this.store.size;
  }

  pendingActions(): PendingAction[] {
    return this.store.list();
  }

  get sessionId(): string | undefined {
    return this.session?.id;
  }

  /** Seq cuối đã nhận trong phiên hiện tại. */
  get lastSeqReceived(): bigint {
    return this.lastSeq;
  }

  /** URL đang dùng hoặc sẽ dùng cho lần nối kế tiếp. */
  get currentUrl(): string {
    return this.urls[this.urlIndex % this.urls.length] as string;
  }

  /** Giờ server ước lượng (ms kể từ epoch). */
  serverNow(): number {
    return this.clock.serverNow();
  }

  get clockOffsetMs(): number {
    return this.clock.offsetMs;
  }

  get clockRttMs(): number | undefined {
    return this.clock.rttMs;
  }

  on<K extends keyof ConnectionEvents>(event: K, handler: (payload: ConnectionEvents[K]) => void): () => void {
    return this.emitter.on(event, handler);
  }

  /** Nhận sự kiện (khung không phải trả lời) theo mã lệnh. Trả hàm huỷ. */
  subscribe(op: number, handler: (env: Envelope) => void): () => void {
    let set = this.subscribers.get(op);
    if (!set) {
      set = new Set();
      this.subscribers.set(op, set);
    }
    set.add(handler);
    return () => {
      set.delete(handler);
    };
  }

  /** Như `subscribe` nhưng giải mã thân theo schema; thân hỏng được báo qua sự kiện `error`. */
  subscribeMessage<D extends GenMessage<Message>>(
    op: number,
    schema: D,
    handler: (message: MessageShape<D>, env: Envelope) => void,
  ): () => void {
    return this.subscribe(op, (env) => {
      let msg: MessageShape<D>;
      try {
        msg = fromBinary(schema, env.body);
      } catch (e) {
        this.emitter.emit("error", { error: e, where: `decode op ${op}` });
        return;
      }
      handler(msg, env);
    });
  }

  start(): void {
    if (this.currentState !== "idle" && this.currentState !== "stopped") return;
    this.connect();
  }

  /** Dừng hẳn: đóng socket, không nối lại. Lệnh đang chờ vẫn nằm trong kho cho lần khởi động sau. */
  stop(): void {
    if (this.currentState === "stopped") return;
    this.gen++;
    this.clearLinkTimers();
    this.clearTimer("reconnectTimer");
    this.clearPauses();
    for (const t of this.actionTimers.values()) this.timers.clearTimeout(t);
    this.actionTimers.clear();
    this.inFlight.clear();
    if (this.resyncRunning !== undefined) this.resyncOwed ??= this.resyncRunning;
    this.resyncRunning = undefined;
    const sock = this.socket;
    this.socket = null;
    this.detach(sock);
    this.failRequests(new ClosedError());
    for (const d of this.waiters.values()) d.reject(new ClosedError());
    this.waiters.clear();
    this.setState("stopped");
  }

  /** Chờ tới khi `ready`. Từ chối nếu kết nối bị dừng. */
  whenReady(): Promise<void> {
    if (this.currentState === "ready") return Promise.resolve();
    if (this.currentState === "stopped") return Promise.reject(new ClosedError());
    return new Promise((resolve, reject) => {
      const off = this.on("state", (e) => {
        if (e.state === "ready") {
          off();
          resolve();
        } else if (e.state === "stopped") {
          off();
          reject(new ClosedError());
        }
      });
    });
  }

  /**
   * Yêu cầu/trả lời theo `rid`. Dùng cho lệnh CHỈ ĐỌC: nếu socket rớt khi yêu cầu đang bay, yêu cầu bị từ chối
   * với `ConnectionLostError` (có thể thử lại), không bao giờ tự gửi lại. Lệnh đổi trạng thái/tiền phải dùng
   * `sendAction`.
   */
  request(
    op: number,
    body: Uint8Array = EMPTY,
    opts?: { room?: bigint | number; timeoutMs?: number },
  ): Promise<Envelope> {
    if (this.currentState !== "ready") return Promise.reject(new NotConnectedError(this.currentState));
    return this.send(this.gen, op, body, opts?.room, opts?.timeoutMs);
  }

  /** `request` với thân và phản hồi protobuf có kiểu. */
  async requestMessage<I extends GenMessage<Message>, O extends GenMessage<Message>>(
    op: number,
    inSchema: I,
    init: MessageInitShape<I>,
    outSchema: O,
    opts?: { room?: bigint | number; timeoutMs?: number },
  ): Promise<MessageShape<O>> {
    const reply = await this.request(op, toBinary(inSchema, create(inSchema, init)), opts);
    return fromBinary(outSchema, reply.body);
  }

  /**
   * Gửi lệnh đổi trạng thái/tiền. `body` đã chứa `actionId` theo schema của game (Envelope không có trường riêng).
   * Thứ tự: (1) lưu bền, (2) gửi. Lệnh nằm trong kho cho tới khi có trả lời DỨT KHOÁT (thành công hoặc lỗi
   * nghiệp vụ); `OUTCOME_UNKNOWN`, `UNAVAILABLE`, `RATE_LIMITED`, hết giờ, rớt kết nối đều giữ lệnh và gửi lại
   * đúng nội dung + actionId (server chống trùng). Promise trả về xong khi có kết quả dứt khoát; nếu app khởi động
   * lại thì kết quả của lệnh nạp lại từ kho chỉ ra qua sự kiện `actionSettled`.
   */
  sendAction(op: number, room: bigint | number, body: Uint8Array, actionId: string): Promise<Envelope> {
    if (this.currentState === "stopped") return Promise.reject(new ClosedError());
    if (!actionId) return Promise.reject(new Error("actionId rỗng"));
    const existing = this.waiters.get(actionId);
    try {
      // Chép body: người gọi có thể dùng lại bộ đệm; bản trong bộ nhớ phải giống bản đã lưu bền.
      this.store.add({ actionId, op, room: big(room), body: body.slice(), createdAt: this.now() });
    } catch (e) {
      return Promise.reject(e);
    }
    let waiter = existing;
    if (!waiter) {
      waiter = deferred<Envelope>();
      this.waiters.set(actionId, waiter);
    }
    this.dispatchAction(actionId);
    return waiter.promise;
  }

  /**
   * Vào phòng rồi lấy ảnh chụp phòng (sự kiện phòng đã tới từ lúc JOIN, nên kho cần ảnh chụp để lọc theo phiên bản).
   * `body` (tuỳ chọn) được lưu để JOIN lại đúng nội dung khi đồng bộ lại. Phát `roomSnapshot`.
   */
  async joinRoom(room: bigint | number, body: Uint8Array = EMPTY): Promise<RoomSnapshotResponse> {
    const id = big(room);
    await this.request(SystemOp.ROOM_JOIN, body, { room: id });
    this.joined.set(id, body);
    const snapshot = await this.getRoomSnapshot(id);
    this.emitter.emit("roomSnapshot", { snapshot });
    return snapshot;
  }

  async leaveRoom(room: bigint | number): Promise<void> {
    const id = big(room);
    this.joined.delete(id);
    if (this.currentState === "ready") await this.request(SystemOp.ROOM_LEAVE, EMPTY, { room: id });
  }

  get joinedRooms(): bigint[] {
    return [...this.joined.keys()];
  }

  async getRoomSnapshot(room: bigint | number): Promise<RoomSnapshotResponse> {
    return this.requestMessage(SystemOp.ROOM_SNAPSHOT, RoomSnapshotRequestSchema, {}, RoomSnapshotResponseSchema, {
      room,
    });
  }

  /** Lấy số dư của MỌI loại tiền (WALLET_OP_BALANCES_GET). */
  async getBalances(): Promise<Balance[]> {
    const res = await this.requestMessage(
      WalletOp.BALANCES_GET,
      BalancesGetRequestSchema,
      {},
      BalancesGetResponseSchema,
    );
    return res.balances;
  }

  /** Lấy lại số dư và phát `balances` (kho áp ảnh chụp, xoá cờ cần đồng bộ). */
  async refreshBalances(reason = "manual"): Promise<Balance[]> {
    const balances = await this.getBalances();
    this.emitter.emit("balances", { balances, reason });
    return balances;
  }

  /**
   * App trở lại tiền cảnh (kế hoạch 7.3): lấy lại số dư; nếu đang chờ nối lại thì nối ngay, không chờ hết lùi;
   * nếu socket có vẻ đã chết (lấy số dư hết giờ) thì bỏ socket và nối lại.
   */
  async onForeground(): Promise<void> {
    if (this.currentState === "backoff") {
      this.clearTimer("reconnectTimer");
      this.attempt = 0;
      this.connect();
      return;
    }
    if (this.currentState !== "ready") return;
    const gen = this.gen;
    try {
      await this.refreshBalances("foreground");
    } catch (e) {
      if (gen !== this.gen) return;
      if (e instanceof RequestTimeoutError) this.linkLost(gen, "foreground check timed out", false);
      else this.emitter.emit("error", { error: e, where: "foreground" });
    }
  }

  /** Làm mới JWT trên kết nối đang sống (AUTH lại, cùng user). Gọi trước khi JWT hết hạn. */
  async reauthenticate(): Promise<void> {
    if (this.currentState !== "ready") throw new NotConnectedError(this.currentState);
    const token = await this.getToken();
    await this.requestMessage(SystemOp.AUTH, AuthRequestSchema, { accessToken: token }, AuthResponseSchema);
  }

  // ---------------------------------------------------------------- vòng đời socket

  private setState(next: ConnectionState): void {
    const previous = this.currentState;
    if (previous === next) return;
    this.currentState = next;
    this.emitter.emit("state", { state: next, previous });
  }

  private clearTimer(name: "reconnectTimer" | "connectTimer" | "pingTimer" | "deadTimer"): void {
    const t = this[name];
    if (t !== undefined) this.timers.clearTimeout(t);
    this[name] = undefined;
  }

  private clearLinkTimers(): void {
    this.clearTimer("connectTimer");
    this.clearTimer("pingTimer");
    this.clearTimer("deadTimer");
  }

  private detach(sock: SocketLike | null): void {
    if (!sock) return;
    sock.onopen = null;
    sock.onmessage = null;
    sock.onclose = null;
    sock.onerror = null;
    try {
      sock.close(1000, "client");
    } catch {
      // đã đóng
    }
  }

  private connect(): void {
    this.clearTimer("reconnectTimer");
    const gen = ++this.gen;
    const url = this.currentUrl;
    this.setState("connecting");
    let sock: SocketLike;
    try {
      sock = this.socketFactory(url);
      sock.binaryType = "arraybuffer";
    } catch (e) {
      this.emitter.emit("error", { error: e, where: "socketFactory" });
      this.linkLost(gen, "socket creation failed", true);
      return;
    }
    this.socket = sock;
    this.lastRx = this.now();
    sock.onopen = () => {
      if (gen !== this.gen) return;
      this.clearTimer("connectTimer");
      void this.runLink(gen, url);
    };
    sock.onmessage = (ev) => {
      if (gen === this.gen) this.onFrame(gen, ev.data);
    };
    sock.onclose = () => this.linkLost(gen, "socket closed", false);
    sock.onerror = () => {
      // `onclose` luôn theo sau; xử lý ở đó.
    };
    this.connectTimer = this.timers.setTimeout(() => {
      this.connectTimer = undefined;
      this.linkLost(gen, "connect timeout", true);
    }, this.opts.connectTimeoutMs);
  }

  private async runLink(gen: number, url: string): Promise<void> {
    try {
      this.setState("handshaking");
      const sentAt = this.now();
      const hello = await this.send(
        gen,
        SystemOp.HELLO,
        toBinary(
          HelloRequestSchema,
          create(HelloRequestSchema, {
            clientVersion: this.clientVersion,
            platform: this.platform,
            protocolVersion: PROTOCOL_VERSION,
          }),
        ),
      );
      const helloBody = fromBinary(HelloResponseSchema, hello.body);
      this.clock.sample(sentAt, this.now(), Number(big(helloBody.serverTimeMs)));
      this.heartbeatMs = helloBody.heartbeatMs > 0 ? helloBody.heartbeatMs : DEFAULT_HEARTBEAT_MS;
      this.startHeartbeat(gen);

      let reason = "connect";
      const session = this.session;
      if (session) {
        reason = "resume-failed";
        if (session.url === url || this.opts.tryResumeOnOtherGateway) {
          if (await this.tryResume(gen, session)) {
            const owed = this.resyncOwed;
            if (owed !== undefined) await this.resyncLink(gen, owed);
            this.linkReady(gen);
            return;
          }
        } else {
          reason = "gateway-switch";
          this.emitter.emit("resumeFailed", { reason: "gateway-switch" });
        }
        this.session = null;
      }

      await this.authenticate(gen, url);
      await this.resyncLink(gen, reason);
      this.linkReady(gen);
    } catch (e) {
      if (gen !== this.gen) return;
      this.emitter.emit("error", { error: e, where: "link" });
      this.linkLost(gen, e instanceof Error ? e.message : "link failed", !this.linkEstablished);
    }
  }

  /** Hoàn tất vào lại phòng trước khi phát `ready` và gửi các lệnh đang chờ. */
  private async resyncLink(gen: number, reason: string): Promise<void> {
    this.assertLive(gen);
    this.resyncOwed = undefined;
    this.resyncRunning = reason;
    await this.resync(gen, reason, true);
    if (gen === this.gen) this.resyncRunning = undefined;
  }

  private async tryResume(gen: number, session: SessionInfo): Promise<boolean> {
    this.assertLive(gen);
    this.setState("resuming");
    try {
      const reply = await this.send(
        gen,
        SystemOp.RESUME,
        toBinary(
          ResumeRequestSchema,
          create(ResumeRequestSchema, {
            sessionId: session.id,
            resumeToken: session.resumeToken,
            lastSeq: this.lastSeq,
          }),
        ),
      );
      const body = fromBinary(ResumeResponseSchema, reply.body);
      this.assertLive(gen);
      this.emitter.emit("resumed", { nextSeq: big(body.nextSeq), resyncPending: this.resyncOwed !== undefined });
      return true;
    } catch (e) {
      // RESUME_FAILED: gateway giữ socket mở để AUTH ngay trên đó.
      if (e instanceof GatewayError && e.code === ErrorCode.RESUME_FAILED) {
        this.emitter.emit("resumeFailed", { reason: "rejected" });
        return false;
      }
      throw e;
    }
  }

  private async authenticate(gen: number, url: string): Promise<void> {
    this.assertLive(gen);
    this.setState("authenticating");
    const token = await this.getToken();
    // Trong lúc chờ token có thể đã `stop()` hoặc rớt: dừng ở đây, không đổi trạng thái của thế hệ mới.
    this.assertLive(gen);
    const reply = await this.send(
      gen,
      SystemOp.AUTH,
      toBinary(AuthRequestSchema, create(AuthRequestSchema, { accessToken: token })),
      undefined,
      undefined,
      (env) => {
        // Chạy đồng bộ khi nhận phản hồi, trước khi khung sự kiện kế tiếp được xử lý: seq của phiên mới bắt đầu từ 1.
        const body = fromBinary(AuthResponseSchema, env.body);
        this.session = { id: body.sessionId, resumeToken: body.resumeToken, url, userId: big(body.userId) };
        this.lastSeq = ZERO;
      },
    );
    const body = fromBinary(AuthResponseSchema, reply.body);
    this.emitter.emit("authenticated", { userId: big(body.userId), sessionId: body.sessionId });
  }

  /**
   * Đồng bộ lại: vào lại các phòng, lấy ảnh chụp từng phòng và số dư MỌI loại tiền; phát một sự kiện `resynced`.
   * `blocking`: đang dựng kết nối (trạng thái `resyncing`); ngược lại chạy nền khi đang `ready` (thiếu seq, server yêu cầu).
   */
  private async resync(gen: number, reason: string, blocking: boolean): Promise<void> {
    this.assertLive(gen);
    if (blocking) this.setState("resyncing");
    const failedRooms: bigint[] = [];
    const dead = (e: unknown) =>
      !(e instanceof GatewayError) || e.retryable || e.outcomeUnknown || e.code === ErrorCode.UNAUTHENTICATED;
    const rooms = [...this.joined.entries()];
    const joined: bigint[] = [];
    await Promise.all(
      rooms.map(async ([room, body]) => {
        try {
          await this.sendForResync(gen, SystemOp.ROOM_JOIN, body, room);
          joined.push(room);
        } catch (e) {
          if (dead(e)) throw e;
          failedRooms.push(room);
          this.joined.delete(room);
        }
      }),
    );
    const snapshots: RoomSnapshotResponse[] = [];
    const [balances] = await Promise.all([
      this.fetchBalances(gen),
      ...joined.map(async (room) => {
        try {
          const reply = await this.sendForResync(
            gen,
            SystemOp.ROOM_SNAPSHOT,
            toBinary(RoomSnapshotRequestSchema, create(RoomSnapshotRequestSchema, {})),
            room,
          );
          snapshots.push(fromBinary(RoomSnapshotResponseSchema, reply.body));
        } catch (e) {
          if (dead(e)) throw e;
          failedRooms.push(room);
          this.joined.delete(room);
        }
      }),
    ]);
    if (gen !== this.gen) return;
    this.emitter.emit("resynced", { reason, balances, snapshots, failedRooms });
  }

  private async fetchBalances(gen: number): Promise<Balance[]> {
    const reply = await this.sendForResync(
      gen,
      WalletOp.BALANCES_GET,
      toBinary(BalancesGetRequestSchema, create(BalancesGetRequestSchema, {})),
    );
    return fromBinary(BalancesGetResponseSchema, reply.body).balances;
  }

  private linkReady(gen: number): void {
    if (gen !== this.gen) return;
    this.linkEstablished = true;
    this.attempt = 0;
    this.setState("ready");
    this.dispatchAllActions();
    // Còn nợ đồng bộ lại (yêu cầu tới lúc đang dựng kết nối, hoặc lượt trước bị cắt ngang): chạy ngay.
    const owed = this.resyncOwed;
    if (owed !== undefined) this.requestResync(owed);
  }

  /**
   * Yêu cầu đồng bộ lại (thiếu seq, server đòi, nợ từ lần trước). Đang `ready` và không có lượt nào chạy thì chạy
   * nền ngay; còn lại ghi nợ để chạy khi `ready`. Các yêu cầu chồng nhau gộp thành một lượt kế tiếp.
   */
  private requestResync(reason: string): void {
    if (this.currentState === "idle" || this.currentState === "stopped") return;
    if (this.currentState !== "ready" || this.resyncRunning !== undefined) {
      this.resyncOwed = reason;
      return;
    }
    const gen = this.gen;
    this.resyncOwed = undefined;
    this.resyncRunning = reason;
    this.resync(gen, reason, false).then(
      () => {
        if (gen !== this.gen) return; // bị cắt ngang: `linkLost`/`stop` đã ghi nợ
        this.resyncRunning = undefined;
        const again = this.resyncOwed;
        if (again !== undefined) this.requestResync(again);
      },
      (e) => {
        if (gen === this.gen) this.linkLost(gen, `resync failed: ${String(e)}`, false);
      },
    );
  }

  /** Ném nếu thế hệ `gen` đã bị thay (dừng, rớt): bước bắt tay cũ không được đổi trạng thái của kết nối nữa. */
  private assertLive(gen: number): void {
    if (gen !== this.gen) throw new ConnectionLostError("liên kết đã bị thay");
  }

  /** Thử lại các lệnh đồng bộ có thể lặp, kể cả khi gateway cũ trả OUTCOME_UNKNOWN cho ROOM_JOIN. */
  private async sendForResync(gen: number, op: number, body: Uint8Array, room?: bigint): Promise<Envelope> {
    for (let attempt = 0; ; attempt++) {
      try {
        return await this.send(gen, op, body, room);
      } catch (e) {
        const retry =
          e instanceof GatewayError &&
          (e.outcomeUnknown ||
            e.code === ErrorCode.RATE_LIMITED ||
            e.code === ErrorCode.UNAVAILABLE ||
            e.code === ErrorCode.ROOM_MOVED);
        if (!retry || attempt >= RESYNC_RETRIES) throw e;
        await this.pause(gen, Math.max(e.retryAfterMs, 100));
      }
    }
  }

  /** Chờ `ms` trên đồng hồ được tiêm; bị huỷ (từ chối) khi rớt hoặc `stop()`. */
  private pause(gen: number, ms: number): Promise<void> {
    return new Promise((resolve, reject) => {
      const timer = this.timers.setTimeout(() => {
        this.pauses.delete(timer);
        if (gen === this.gen) resolve();
        else reject(new ConnectionLostError("liên kết đã bị thay"));
      }, ms);
      this.pauses.set(timer, reject);
    });
  }

  private clearPauses(): void {
    const all = [...this.pauses.entries()];
    this.pauses.clear();
    for (const [timer, reject] of all) {
      this.timers.clearTimeout(timer);
      reject(new ConnectionLostError("liên kết đã bị thay"));
    }
  }

  /**
   * Mất liên kết (đóng, lỗi, chết heartbeat, rút êm): đóng socket, từ chối yêu cầu đang bay (chỉ đọc), giữ lệnh đang
   * chờ, rồi hẹn nối lại. `rotate`: đổi sang URL kế tiếp. Socket vừa mất sau khi đã `ready` thì thử lại cùng URL trước.
   */
  private linkLost(gen: number, reason: string, rotate: boolean, delayMs?: number): void {
    if (gen !== this.gen || this.currentState === "stopped") return;
    this.gen++;
    this.clearLinkTimers();
    const sock = this.socket;
    this.socket = null;
    this.detach(sock);
    this.failRequests(new ConnectionLostError(reason));
    this.clearPauses();
    for (const t of this.actionTimers.values()) this.timers.clearTimeout(t);
    this.actionTimers.clear();
    this.inFlight.clear();
    if (this.resyncRunning !== undefined) this.resyncOwed ??= this.resyncRunning;
    this.resyncRunning = undefined;
    const wasEstablished = this.linkEstablished;
    this.linkEstablished = false;
    this.emitter.emit("disconnected", { reason, url: this.currentUrl });
    if (rotate || !wasEstablished) this.urlIndex = (this.urlIndex + 1) % this.urls.length;
    const delay = delayMs ?? backoffDelay(this.attempt++, this.opts.backoffBaseMs, this.opts.backoffCapMs, this.random);
    this.setState("backoff");
    this.reconnectTimer = this.timers.setTimeout(() => {
      this.reconnectTimer = undefined;
      this.connect();
    }, delay);
  }

  // ---------------------------------------------------------------- heartbeat

  private startHeartbeat(gen: number): void {
    this.clearTimer("pingTimer");
    this.clearTimer("deadTimer");
    const hb = this.heartbeatMs;
    const deadAfter = hb * this.opts.deadAfterHeartbeats;
    const ping = () => {
      if (gen !== this.gen) return;
      this.pingTimer = this.timers.setTimeout(ping, hb);
      this.sendRaw(gen, SystemOp.PING, EMPTY, undefined, ++this.ridCounter);
    };
    this.pingTimer = this.timers.setTimeout(ping, hb);
    const check = () => {
      if (gen !== this.gen) return;
      const silent = this.now() - this.lastRx;
      if (silent >= deadAfter) {
        this.linkLost(gen, "heartbeat timeout", false);
        return;
      }
      this.deadTimer = this.timers.setTimeout(check, deadAfter - silent);
    };
    this.deadTimer = this.timers.setTimeout(check, deadAfter);
  }

  // ---------------------------------------------------------------- gửi và nhận khung

  private sendRaw(gen: number, op: number, body: Uint8Array, room: bigint | number | undefined, rid: number): boolean {
    const sock = this.socket;
    if (!sock || gen !== this.gen) return false;
    const frame = toBinary(
      EnvelopeSchema,
      create(EnvelopeSchema, { op, rid: BigInt(rid), room: room === undefined ? ZERO : big(room), body }),
    );
    try {
      sock.send(frame);
      return true;
    } catch {
      return false;
    }
  }

  /** Gửi một yêu cầu và chờ trả lời theo `rid`. Lỗi trong `Envelope.error` thành `GatewayError` có kiểu. */
  private send(
    gen: number,
    op: number,
    body: Uint8Array,
    room?: bigint | number,
    timeoutMs?: number,
    onReply?: (env: Envelope) => void,
  ): Promise<Envelope> {
    if (gen !== this.gen || !this.socket) return Promise.reject(new ConnectionLostError());
    const rid = ++this.ridCounter;
    const ms = timeoutMs ?? this.opts.requestTimeoutMs;
    return new Promise<Envelope>((resolve, reject) => {
      const key = BigInt(rid);
      const timer = this.timers.setTimeout(() => {
        this.requests.delete(key);
        reject(new RequestTimeoutError(op, ms));
      }, ms);
      this.requests.set(key, { resolve, reject, timer, op, onReply });
      if (!this.sendRaw(gen, op, body, room, rid)) {
        this.timers.clearTimeout(timer);
        this.requests.delete(key);
        reject(new ConnectionLostError("không gửi được khung"));
      }
    });
  }

  private failRequests(error: BznNetError): void {
    const all = [...this.requests.values()];
    this.requests.clear();
    for (const r of all) {
      this.timers.clearTimeout(r.timer);
      r.reject(error);
    }
  }

  private onFrame(gen: number, data: unknown): void {
    this.lastRx = this.now();
    const bytes = toBytes(data);
    if (!bytes) {
      // Khung văn bản: không thuộc giao thức.
      this.emitter.emit("error", { error: new Error("nhận khung văn bản"), where: "frame" });
      this.linkLost(gen, "text frame", true);
      return;
    }
    let env: Envelope;
    try {
      env = fromBinary(EnvelopeSchema, bytes);
    } catch (e) {
      this.emitter.emit("error", { error: e, where: "decode envelope" });
      return;
    }
    const rid = big(env.rid);
    if (rid !== ZERO) {
      this.onReply(rid, env);
      return;
    }
    const seq = big(env.seq);
    if (seq !== ZERO) {
      const expected = this.lastSeq + BigInt(1);
      if (seq <= this.lastSeq) return; // trùng
      this.lastSeq = seq;
      if (seq > expected) {
        this.emitter.emit("gap", { expected, received: seq });
        this.requestResync("gap");
      }
    }
    this.onEvent(gen, env);
  }

  private onReply(rid: bigint, env: Envelope): void {
    const req = this.requests.get(rid);
    if (!req) return; // đã hết giờ hoặc là PONG
    this.requests.delete(rid);
    this.timers.clearTimeout(req.timer);
    if (env.error && env.error.code !== ErrorCode.UNSPECIFIED) {
      const error = gatewayErrorFrom(env.error, req.op);
      req.reject(error);
      // Gateway gửi lỗi rồi mới đóng socket, nên phải xử lý ngay tại đây (trước khi sự kiện đóng làm đổi thế hệ).
      if (req.op === SystemOp.HELLO || req.op === SystemOp.AUTH) {
        this.emitter.emit("error", { error, where: "handshake" });
      }
      if (error.code === ErrorCode.VERSION_UNSUPPORTED) this.stop(); // nối lại không giúp được: app báo "cần cập nhật"
      return;
    }
    try {
      req.onReply?.(env);
    } catch (e) {
      req.reject(e);
      return;
    }
    req.resolve(env);
  }

  private onEvent(gen: number, env: Envelope): void {
    switch (env.op) {
      case SystemOp.SERVER_DRAINING: {
        const url = this.currentUrl;
        this.emitter.emit("draining", { url });
        const retry = env.error?.retryAfterMs ? env.error.retryAfterMs : 1000;
        // Chuyển sang gateway khác; rải ngẫu nhiên để các client không nối lại cùng lúc.
        this.linkLost(gen, "server draining", true, Math.floor(this.random() * retry));
        return;
      }
      case SystemOp.RESYNC_REQUIRED:
        this.requestResync("server");
        return;
      case SystemOp.PONG:
        return;
      case WalletOp.BALANCE_EVENT: {
        try {
          const ev = fromBinary(BalanceEventSchema, env.body);
          if (ev.balance) this.emitter.emit("balance", { eventId: ev.eventId, balance: ev.balance });
        } catch (e) {
          this.emitter.emit("error", { error: e, where: "decode BalanceEvent" });
        }
        break;
      }
      default:
        break;
    }
    const subs = this.subscribers.get(env.op);
    if (!subs) return;
    for (const handler of [...subs]) {
      try {
        handler(env);
      } catch (e) {
        this.emitter.emit("error", { error: e, where: `subscriber op ${env.op}` });
      }
    }
  }

  // ---------------------------------------------------------------- lệnh đang chờ

  private dispatchAllActions(): void {
    for (const a of this.store.list()) this.dispatchAction(a.actionId);
  }

  private dispatchAction(actionId: string): void {
    // Đang chờ hẹn gửi lại (lùi, `retry_after_ms`): để hẹn đó gửi, không gửi thêm một bản.
    if (this.currentState !== "ready" || this.inFlight.has(actionId) || this.actionTimers.has(actionId)) return;
    const action = this.store.get(actionId);
    if (!action) return;
    const gen = this.gen;
    this.inFlight.add(actionId);
    this.actionAttempts.set(actionId, (this.actionAttempts.get(actionId) ?? 0) + 1);
    this.send(gen, action.op, action.body, action.room).then(
      (reply) => this.settleAction(actionId, { actionId, ok: true, reply }),
      (error) => this.onActionFailure(gen, actionId, error),
    );
  }

  private onActionFailure(gen: number, actionId: string, error: unknown): void {
    if (gen !== this.gen) return; // socket đã đổi: lệnh được gửi lại khi `ready`
    this.inFlight.delete(actionId);
    if (error instanceof GatewayError && !isTransientForAction(error)) {
      this.settleAction(actionId, { actionId, ok: false, error });
      return;
    }
    // Hết giờ, OUTCOME_UNKNOWN, UNAVAILABLE, RATE_LIMITED, ...: giữ lệnh, gửi lại đúng actionId sau một lúc.
    const hint = error instanceof GatewayError ? error.retryAfterMs : 0;
    const attempts = this.actionAttempts.get(actionId) ?? 1;
    const delay = Math.max(
      hint,
      backoffDelay(attempts - 1, this.opts.actionRetryBaseMs, this.opts.actionRetryCapMs, this.random),
    );
    const old = this.actionTimers.get(actionId);
    if (old !== undefined) this.timers.clearTimeout(old);
    const timer = this.timers.setTimeout(() => {
      this.actionTimers.delete(actionId);
      this.dispatchAction(actionId);
    }, delay);
    this.actionTimers.set(actionId, timer);
  }

  private settleAction(actionId: string, result: ActionSettled): void {
    this.inFlight.delete(actionId);
    this.actionAttempts.delete(actionId);
    const timer = this.actionTimers.get(actionId);
    if (timer !== undefined) this.timers.clearTimeout(timer);
    this.actionTimers.delete(actionId);
    // Xoá khỏi kho đúng một lần, rồi mới báo.
    if (!this.store.remove(actionId)) return;
    const waiter = this.waiters.get(actionId);
    this.waiters.delete(actionId);
    if (result.ok && result.reply) waiter?.resolve(result.reply);
    else waiter?.reject(result.error);
    this.emitter.emit("actionSettled", result);
  }
}
