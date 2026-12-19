import { GameSessions, type RoomScope } from "@bzn/game-sdk";
import {
  type AppConfig,
  Connection,
  type ConnectionOptions,
  type CurrencyInfo,
  defaultTimers,
  HostedRoom,
  InstantKit,
  type KeyValueStorage,
  type ListedRoom,
  Lobby,
  type LobbySnapshot,
  RankedQueue,
  RoundKit,
  SeatClient,
  StateRoom,
  TableKit,
  type Timers,
} from "@bzn/net";
import { bindForeground, type Lifecycle } from "@bzn/platform";
import {
  type JackpotBalance,
  RoomAvailability,
  type RoomChatEvent,
  type RoomInvitation,
  type RoomRole,
} from "@bzn/protocol";
import { BalanceStore, bindConnection, type ReadSignal, SessionStore, signal } from "@bzn/state";
import { type ChatChannel, openChat } from "./chat.js";

export type { ChatChannel } from "./chat.js";

type Options = Omit<ConnectionOptions, "urls" | "storage"> & { storage: KeyValueStorage; lifecycle?: Lifecycle };
type Client = RoundKit | StateRoom | InstantKit | TableKit;

export type HostedEntry =
  | { action: "create"; nickname: string; inviteOnly?: boolean }
  | { action: "enter"; nickname: string; role?: RoomRole }
  | { action: "accept"; nickname: string; ticket: Parameters<HostedRoom["accept"]>[0] };

export interface OpenRoom extends RoomScope {
  readonly hosted?: HostedRoom;
  readonly id: bigint;
  readonly client: Client;
  readonly seats?: SeatClient;
  readonly conversation: ChatChannel;
  readonly messages: ReadSignal<readonly RoomChatEvent[]>;
  chat(text: string): Promise<void>;
}

function game(connection: Connection, room: ListedRoom): Client {
  const id = BigInt(room.roomId);
  switch (room.archetype) {
    case "manual":
    case "round":
      return new RoundKit(connection, id);
    case "table":
      return new TableKit(connection, id);
    case "state":
      return new StateRoom(connection, id);
    case "instant":
      return new InstantKit(connection, id);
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
  // Nhãn công khai còn hiệu lực khi mất kết nối. Chỉ thay toàn bộ sau khi tải đủ các trang.
  private readonly currencyRows = signal<readonly CurrencyInfo[]>([]);
  readonly currencies: ReadSignal<readonly CurrencyInfo[]> = this.currencyRows;
  private readonly pots = signal<readonly JackpotBalance[]>([]);
  readonly jackpots: ReadSignal<readonly JackpotBalance[]> = this.pots;
  private potsTimer: unknown;
  private readonly membership = signal<readonly OpenRoom[]>([]);
  readonly rooms: ReadSignal<readonly OpenRoom[]> = this.membership;
  private readonly connection: Connection;
  readonly lobby: Lobby;
  readonly lobbyChat: ChatChannel;
  private readonly timers: Timers;
  private readonly cleanup: (() => void)[];
  private readonly games = new GameSessions<OpenRoom>();
  private account: bigint | undefined;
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
      conn.on("authenticated", ({ userId }) => {
        if (this.account !== undefined && this.account !== userId) {
          this.close();
          return;
        }
        this.account = userId;
      }),
      conn.on("roomRemoved", ({ room }) => {
        void this.games.leave(room).catch(() => undefined);
      }),
      conn.on("roomRejected", ({ room }) => {
        void this.games.leave(room).catch(() => undefined);
      }),
      this.lobby.watchJackpots((snapshot) => {
        if (this.closed || !this.session.online.get()) return;
        const now = this.serverNow();
        const left = Math.min(Number(snapshot.serverTimeMs) + 4000, this.config.expiresAtMs) - now;
        if (left <= 0) return;
        this.timers.clearTimeout(this.potsTimer);
        this.potsTimer = this.timers.setTimeout(() => this.pots.set([]), left);
        this.showPots(snapshot.pots);
      }),
      conn.on("disconnected", () => this.clearLobby()),
      conn.on("state", ({ state }) => {
        if (state === "ready") {
          void this.refresh().catch(() => this.clearLobby());
          this.refreshPresence();
        }
      }),
    ];
    const lobbyChat = openChat(this.lobby, BigInt(0), () => this.session.online.get() && !!this.directory.get());
    this.lobbyChat = lobbyChat.channel;
    this.cleanup.push(lobbyChat.close);
    if (options.lifecycle)
      this.cleanup.push(
        bindForeground(
          options.lifecycle,
          () => this.onForeground(),
          options.onHandlerError ?? (() => this.clearLobby()),
        ),
      );
  }

  private clearLobby(): void {
    this.timers.clearTimeout(this.potsTimer);
    this.pots.set([]);
    this.listing.set(undefined);
  }

  private showPots(pots: readonly JackpotBalance[]): void {
    const games = new Set(
      this.listing
        .get()
        ?.rooms.filter((room) => room.archetype === "instant")
        .map((room) => room.gameId),
    );
    const next = pots.filter((pot) => games.has(pot.gameId));
    const prev = this.pots.get();
    if (
      prev.length === next.length &&
      prev.every((p, i) => {
        const n = next[i];
        return (
          n &&
          p.gameId === n.gameId &&
          p.jackpotId === n.jackpotId &&
          p.stake === n.stake &&
          p.currency === n.currency &&
          p.amount === n.amount &&
          p.version === n.version &&
          p.epoch === n.epoch
        );
      })
    )
      return;
    this.pots.set(next);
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
        if (!this.closed && this.session.online.get()) {
          this.currencyRows.set(snapshot.currencies ?? []);
          this.listing.set(snapshot);
          this.showPots(this.pots.get());
        }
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
      if (this.session.online.get()) void this.refresh().catch(() => this.clearLobby());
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
      this.refresh().catch(() => this.clearLobby()),
    ]);
  }

  async onForeground(): Promise<void> {
    if (this.closed) return;
    await this.connection.onForeground();
    if (this.session.online.get()) await this.refresh();
  }

  rankedQueue(referenceRoom: bigint) {
    return new RankedQueue(this.connection, referenceRoom);
  }

  replays(beforeId = "") {
    return HostedRoom.replays(this.connection, beforeId);
  }

  replay(roomId: bigint, match: bigint, fromFrame = BigInt(0)) {
    return new HostedRoom(this.connection, roomId).replay(match, fromFrame);
  }

  onInvitation(receive: (invitation: RoomInvitation) => void) {
    return HostedRoom.onInvitation(this.connection, receive);
  }

  async enter(id: bigint, entry?: HostedEntry): Promise<OpenRoom> {
    const current = this.membership.get().find((r) => r.id === id);
    if (current) return current;
    if (this.closed) throw new Error("Phiên đã đóng");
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
    const hosted = room.hosted ? new HostedRoom(this.connection, id) : undefined;
    if (entry && !hosted) throw new Error("Phòng chưa bật chế độ có chủ");
    const controller =
      hosted && entry
        ? {
            roomId: id,
            join: () => {
              switch (entry.action) {
                case "create":
                  return hosted.create(entry.nickname, entry.inviteOnly);
                case "enter":
                  return hosted.enter(entry.nickname, entry.role);
                case "accept":
                  return hosted.accept(entry.ticket, entry.nickname);
              }
            },
            leave: () => (this.connection.joinedRooms.includes(id) ? hosted.leave() : Promise.resolve()),
          }
        : client;
    return this.games.enter<unknown>(controller, (scope) => {
      if (this.closed) throw new Error("Phiên đã đóng");
      // Một phòng có thể tiếp tục phục hồi sau khi cổng đã sẵn sàng cho các phòng khác.
      const joined = signal(this.connection.joinedRooms.includes(id));
      scope.subscribe(() => this.connection.on("resynced", () => joined.set(this.connection.joinedRooms.includes(id))));
      scope.subscribe(() =>
        this.connection.on("roomSnapshot", ({ snapshot }) => {
          if (BigInt(snapshot.roomId) === id) joined.set(true);
        }),
      );
      const conversation = openChat(this.lobby, id, () => scope.active && this.session.online.get() && joined.get());
      scope.subscribe(() => conversation.close);
      const handle: OpenRoom = {
        id,
        client,
        ...(hosted ? { hosted } : {}),
        ...(room.seatCapacity > 0 && (!hosted || room.archetype === "table")
          ? { seats: new SeatClient(this.connection, id) }
          : {}),
        conversation: conversation.channel,
        messages: conversation.channel.messages,
        get active() {
          return scope.active;
        },
        subscribe: scope.subscribe,
        leave: scope.leave,
        chat: async (text) => {
          if (!scope.active) throw new Error("Đã rời phòng");
          await this.lobby.chat(id, text);
        },
      };
      scope.subscribe(() => () => {
        this.membership.set(this.membership.get().filter((r) => r !== handle));
        this.refreshPresence();
      });
      this.membership.set([...this.membership.get(), handle]);
      this.refreshPresence();
      return handle;
    });
  }

  /** Dùng cả khi yêu cầu vào phòng vẫn đang chờ. */
  leave(id: bigint): Promise<void> {
    return this.games.leave(id);
  }

  close(): void {
    if (this.closed) return;
    this.closed = true;
    this.timers.clearTimeout(this.presenceTimer);
    this.timers.clearTimeout(this.timer);
    void this.games.close().catch(() => undefined);
    this.clearLobby();
    this.currencyRows.set([]);
    this.connection.signOut();
    for (const off of this.cleanup) off();
  }
}
