import {
  type AppConfig,
  Connection,
  type ConnectionOptions,
  defaultTimers,
  InstantRoom,
  type KeyValueStorage,
  type ListedRoom,
  Lobby,
  type LobbySnapshot,
  RoundRoom,
  StateRoom,
  type Timers,
} from "@bzn/net";
import { RoomAvailability, type RoomChatEvent } from "@bzn/protocol";
import { BalanceStore, bindConnection, type ReadSignal, SessionStore, signal } from "@bzn/state";

type Options = Omit<ConnectionOptions, "urls" | "storage"> & { storage: KeyValueStorage };
type Client = RoundRoom | StateRoom | InstantRoom;

export interface OpenRoom {
  readonly id: bigint;
  readonly client: Client;
  readonly messages: ReadSignal<readonly RoomChatEvent[]>;
  chat(text: string): Promise<void>;
  leave(): Promise<void>;
}

function game(connection: Connection, room: ListedRoom): Client {
  const id = BigInt(room.roomId);
  switch (room.archetype) {
    case "manual":
    case "round":
      return new RoundRoom(connection, id);
    case "state":
      return new StateRoom(connection, id);
    case "instant":
      return new InstantRoom(connection, id);
    default:
      throw new Error("Kiểu phòng chưa được hỗ trợ");
  }
}

/** Một kết nối duy nhất cho sảnh và các trò. Tạo trước khi đăng nhập, đóng khi đổi tài khoản. */
export class AppShell {
  readonly balances = new BalanceStore();
  readonly session = new SessionStore();
  private readonly listing = signal<LobbySnapshot | undefined>(undefined);
  readonly directory: ReadSignal<LobbySnapshot | undefined> = this.listing;
  private readonly membership = signal<readonly OpenRoom[]>([]);
  readonly rooms: ReadSignal<readonly OpenRoom[]> = this.membership;
  private readonly connection: Connection;
  private readonly lobby: Lobby;
  private readonly timers: Timers;
  private readonly cleanup: (() => void)[];
  private readonly subscriptions = new Map<bigint, () => void>();
  private readonly opening = new Set<bigint>();
  private closed = false;
  private timer: unknown;
  private presenceTimer: unknown;
  private pending?: Promise<LobbySnapshot> | undefined;

  /** config đã được xác thực chữ ký bởi loadAppConfig hoặc verifyAppConfig. */
  constructor(
    private readonly config: AppConfig,
    options: Options,
  ) {
    this.timers = options.timers ?? defaultTimers;
    const conn = new Connection({ ...options, urls: config.gatewayUrls });
    this.connection = conn;
    this.lobby = new Lobby(conn, config);
    this.cleanup = [
      bindConnection(conn, { balances: this.balances, session: this.session }),
      conn.on("resynced", ({ failedRooms }) => {
        for (const id of failedRooms) this.detach(BigInt(id));
      }),
      conn.on("disconnected", () => this.listing.set(undefined)),
      conn.on("state", ({ state }) => {
        if (state === "ready") {
          void this.refresh().catch(() => this.listing.set(undefined));
          this.refreshPresence();
        }
      }),
    ];
  }

  async start(): Promise<LobbySnapshot> {
    if (this.closed) throw new Error("Phiên đã đóng");
    this.connection.start();
    await this.connection.whenReady();
    this.schedule();
    return this.refresh();
  }

  serverNow(): number {
    return this.connection.serverNow();
  }

  refresh(): Promise<LobbySnapshot> {
    if (this.pending) return this.pending;
    const ready = this.lobby
      .list()
      .then((snapshot) => {
        if (!this.closed && this.session.online.get()) this.listing.set(snapshot);
        return snapshot;
      })
      .finally(() => {
        if (this.pending === ready) this.pending = undefined;
      });
    this.pending = ready;
    return ready;
  }

  // Đợi qua một nhịp cập nhật hiện diện của cổng và gộp các thay đổi phòng liên tiếp.
  private refreshPresence(): void {
    this.timers.clearTimeout(this.presenceTimer);
    if (this.closed) return;
    this.presenceTimer = this.timers.setTimeout(() => {
      if (this.session.online.get()) void this.refresh().catch(() => this.listing.set(undefined));
    }, 1500);
  }

  // Đọc lại cả khi mất đúng sự kiện số dư cuối cùng và không có giao dịch nào nữa.
  private schedule(): void {
    this.timers.clearTimeout(this.timer);
    if (this.closed) return;
    this.timer = this.timers.setTimeout(() => {
      void this.reconcile().finally(() => this.schedule());
    }, 15_000);
  }

  async reconcile(): Promise<void> {
    if (!this.session.online.get()) return;
    await Promise.all([
      this.connection.refreshBalances("lobby").catch(() => this.balances.markNeedsSync()),
      this.refresh().catch(() => this.listing.set(undefined)),
    ]);
  }

  async onForeground(): Promise<void> {
    if (this.closed) return;
    await this.connection.onForeground();
    if (this.session.online.get()) await this.refresh();
  }

  async enter(id: bigint): Promise<OpenRoom> {
    const current = this.membership.get().find((r) => r.id === id);
    if (current) return current;
    if (this.opening.has(id)) throw new Error("Đang vào phòng");
    const room = this.listing.get()?.rooms.find((r) => BigInt(r.roomId) === id);
    if (
      !room ||
      !this.session.online.get() ||
      this.config.expiresAtMs <= this.serverNow() ||
      (room.availability !== RoomAvailability.ONLINE && room.availability !== RoomAvailability.LIMITED)
    ) {
      throw new Error("Phòng chưa sẵn sàng");
    }
    const client = game(this.connection, room);
    this.opening.add(id);
    try {
      await client.join();
      if (this.closed) throw new Error("Phiên đã đóng");
      const messages = signal<readonly RoomChatEvent[]>([]);
      const off = this.lobby.watchChat(id, (event) => messages.set([...messages.get().slice(-49), event]));
      this.subscriptions.set(id, () => {
        off();
        messages.set([]);
      });
      const handle: OpenRoom = {
        id,
        client,
        messages,
        chat: async (text) => {
          if (!this.membership.get().includes(handle)) throw new Error("Đã rời phòng");
          await this.lobby.chat(id, text);
        },
        leave: async () => {
          if (!this.membership.get().includes(handle)) return;
          this.detach(id);
          await client.leave();
        },
      };
      this.membership.set([...this.membership.get(), handle]);
      this.refreshPresence();
      return handle;
    } catch (error) {
      if (this.connection.joinedRooms.includes(id)) await client.leave().catch(() => undefined);
      throw error;
    } finally {
      this.opening.delete(id);
    }
  }

  private detach(id: bigint) {
    this.subscriptions.get(id)?.();
    this.subscriptions.delete(id);
    this.refreshPresence();
    this.membership.set(this.membership.get().filter((r) => r.id !== id));
  }

  close(): void {
    if (this.closed) return;
    this.closed = true;
    this.timers.clearTimeout(this.presenceTimer);
    this.timers.clearTimeout(this.timer);
    for (const id of this.subscriptions.keys()) this.detach(id);
    this.listing.set(undefined);
    this.connection.signOut();
    for (const off of this.cleanup) off();
  }
}
