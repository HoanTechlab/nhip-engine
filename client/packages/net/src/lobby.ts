import { create, toBinary } from "@bufbuild/protobuf";
import {
  type ChatAction,
  ChatHistoryRequestSchema,
  ChatHistorySchema,
  ChatModerationSchema,
  type Currency,
  DirectoryWatchSchema,
  type JackpotSnapshot,
  JackpotSnapshotSchema,
  LobbyListRequestSchema,
  LobbyListResponseSchema,
  type LobbyRoom,
  QuickSeatRequestSchema,
  QuickSeatResponseSchema,
  type RoomChatEvent,
  RoomChatEventSchema,
  RoomChatRequestSchema,
  type RoomSeat,
  SeatAction,
  type SeatGroup,
  SeatRequestSchema,
  SeatSnapshotSchema,
  SystemOp,
  WalletHistoryRequestSchema,
  WalletHistorySchema,
  WalletOp,
} from "@bzn/protocol";
import type { Connection } from "./connection.js";
import { type CurrencyInfo, readCurrencies } from "./currency-display.js";
import type { AppConfig } from "./signed-config.js";

export type ListedRoom = LobbyRoom & { readonly gameName: string };
export interface LobbySnapshot {
  readonly rooms: readonly ListedRoom[];
  readonly onlinePlayers: number;
  readonly currencies?: readonly CurrencyInfo[];
}

async function readRooms<T>(
  connection: Connection,
  select: (room: LobbyRoom) => T | undefined,
  ensureValid?: () => void,
  publicModuleId = "",
): Promise<{ rooms: T[]; onlinePlayers: number; currencies: readonly CurrencyInfo[] }> {
  const owner = connection.pendingOwner;
  if (!owner) throw new Error("Chưa xác thực người chơi");
  const rooms: T[] = [];
  let afterRoomId = BigInt(0);
  let currencies: readonly CurrencyInfo[] = [];
  for (;;) {
    ensureValid?.();
    const page = await connection.requestMessage(
      SystemOp.LOBBY_LIST,
      LobbyListRequestSchema,
      { afterRoomId, publicModuleId },
      LobbyListResponseSchema,
    );
    ensureValid?.();
    if (owner.userId !== connection.pendingOwner?.userId) throw new Error("Đã đổi tài khoản");
    if (!afterRoomId) currencies = readCurrencies(page.currencies);
    let last = afterRoomId;
    for (const room of page.rooms) {
      const id = BigInt(room.roomId);
      if (id <= last) throw new Error("Danh mục phòng sai thứ tự");
      last = id;
      const selected = select(room);
      if (selected !== undefined) rooms.push(selected);
    }
    if (!BigInt(page.nextAfterRoomId)) return { rooms, onlinePlayers: page.onlinePlayers, currencies };
    if (last <= afterRoomId || last !== BigInt(page.nextAfterRoomId)) throw new Error("Trang phòng không hợp lệ");
    afterRoomId = last;
  }
}

/** Sảnh của game độc lập dùng cùng phân trang và kiểm tra phiên với sảnh đa game. */
export async function publicRooms(connection: Connection, moduleId: string): Promise<readonly LobbyRoom[]> {
  if (!/^[a-z][a-z0-9-]{0,62}$/.test(moduleId)) throw new Error("Mã trò không hợp lệ");
  // Giữ bộ lọc ứng dụng khi máy chủ cũ chưa hiểu publicModuleId.
  const { rooms } = await readRooms(
    connection,
    (room) => (room.moduleId === moduleId && room.hosted && room.occupied && !room.inviteOnly ? room : undefined),
    undefined,
    moduleId,
  );
  return rooms;
}

/** Gom tín hiệu sảnh, không dời hạn khi nhiều phòng thay đổi liên tục. Dùng riêng cho từng đăng ký. */
export function groupDirectoryChanges(refresh: () => void) {
  let timer: ReturnType<typeof setTimeout> | undefined;
  let next = -Infinity;
  function changed() {
    if (timer !== undefined) return;
    timer = setTimeout(
      () => {
        timer = undefined;
        next = performance.now() + 2000;
        refresh();
      },
      Math.ceil(Math.max(100, next - performance.now())),
    );
  }
  function cancel() {
    clearTimeout(timer);
    timer = undefined;
  }
  function reset() {
    cancel();
    next = -Infinity;
  }
  return { changed, cancel, reset };
}

/** Một kết nối chỉ theo dõi một nhóm. Đăng ký trước khi đọc trang đầu để khép khoảng trống. */
const active = new WeakMap<Connection, () => void>();
export function watchPublicRooms(connection: Connection, moduleId: string, changed: () => void) {
  if (!/^[a-z][a-z0-9-]{0,62}$/.test(moduleId)) throw new Error("Mã trò không hợp lệ");
  active.get(connection)?.();
  const owner = connection.pendingOwner?.userId;
  if (!owner) throw new Error("Chưa xác thực người chơi");
  const set = (moduleId: string) =>
    connection.requestMessage(SystemOp.DIRECTORY_WATCH, DirectoryWatchSchema, { moduleId }, DirectoryWatchSchema);
  const listening = () => active.get(connection) === stop && connection.pendingOwner?.userId === owner;
  const off = connection.subscribeMessage(SystemOp.DIRECTORY_CHANGED, DirectoryWatchSchema, (msg, envelope) => {
    if (listening() && BigInt(envelope.room) === BigInt(0) && msg.moduleId === moduleId) changed();
  });
  const offline = connection.on("state", ({ state }) => {
    if (state !== "ready") stop();
  });
  function stop() {
    if (active.get(connection) !== stop) return;
    active.delete(connection);
    off();
    offline();
    if (connection.state === "ready") void set("").catch(() => {});
  }
  active.set(connection, stop);
  const ready = set(moduleId).then(
    (ack) => listening() && ack.moduleId === moduleId,
    () => false,
  );
  return { ready, stop, listening };
}

/** Kênh chữ của một game độc lập hoặc của sảnh đã xác thực cấu hình. */
export class ChatClient {
  constructor(
    protected readonly connection: Connection,
    protected readonly chatExpiry = Number.POSITIVE_INFINITY,
  ) {}

  protected ensureValid(): void {
    if (this.chatExpiry <= this.connection.serverNow()) throw new Error("Cấu hình sảnh hết hạn");
  }

  /** Đăng ký nhận tin sảnh trên gateway hiện tại. Không cần lấy hết danh mục phòng. */
  async openLobby() {
    this.ensureValid();
    await this.connection.requestMessage(SystemOp.LOBBY_LIST, LobbyListRequestSchema, {}, LobbyListResponseSchema);
  }

  async chat(room: bigint, text: string): Promise<void> {
    const body = toBinary(RoomChatRequestSchema, create(RoomChatRequestSchema, { text }));
    this.ensureValid();
    await this.connection.request(room === BigInt(0) ? SystemOp.LOBBY_CHAT : SystemOp.ROOM_CHAT, body, { room });
  }

  history(room: bigint) {
    this.ensureValid();
    return this.connection.requestMessage(SystemOp.CHAT_HISTORY, ChatHistoryRequestSchema, {}, ChatHistorySchema, {
      room,
    });
  }

  watchChat(room: bigint, listener: (event: RoomChatEvent) => void): () => void {
    return this.connection.subscribeMessage(SystemOp.CHAT_EVENT, RoomChatEventSchema, (event, frame) => {
      if (
        BigInt(frame.room) === room &&
        BigInt(event.roomId) === room &&
        this.connection.pendingOwner &&
        this.connection.serverNow() < this.chatExpiry &&
        (room === BigInt(0) || this.connection.joinedRooms.includes(room))
      ) {
        listener(event);
      }
    });
  }
}

/** Dùng cùng kết nối với ví và các phòng. Truyền cấu hình đã qua verifyAppConfig. */
export class Lobby extends ChatClient {
  private readonly names: ReadonlyMap<string, string>;

  constructor(connection: Connection, config: AppConfig) {
    super(connection, config.expiresAtMs);
    this.names = new Map(config.games.map(({ id, name }) => [id, name]));
  }

  list(): Promise<LobbySnapshot> {
    return readRooms(
      this.connection,
      (room) => {
        const gameName = this.names.get(room.moduleId);
        return gameName === undefined ? undefined : { ...room, gameName };
      },
      () => this.ensureValid(),
    );
  }

  /** Mỗi ảnh thay thế ảnh trước. Gateway bắt đầu phát sau khi đọc danh mục thành công. */
  watchJackpots(listener: (snapshot: JackpotSnapshot) => void): () => void {
    let last = 0;
    return this.connection.subscribeMessage(WalletOp.JACKPOT_EVENT, JackpotSnapshotSchema, (snapshot) => {
      const now = this.connection.serverNow();
      const at = Number(snapshot.serverTimeMs);
      if (
        !this.connection.pendingOwner ||
        now >= this.chatExpiry ||
        at <= last ||
        at <= now - 4000 ||
        at > now + 1000 ||
        snapshot.pots.length > 512
      )
        return;
      if (
        snapshot.pots.some(
          (p) =>
            BigInt(p.amount) < BigInt(0) || BigInt(p.stake) < BigInt(0) || !BigInt(p.gameId) || !BigInt(p.jackpotId),
        )
      )
        return;
      last = at;
      listener(snapshot);
    });
  }

  async walletHistory(currency: Currency, referenceId = "", beforeTxId = "") {
    this.ensureValid();
    const user = this.connection.pendingOwner?.userId;
    if (!user) throw new Error("Chưa đăng nhập");
    const page = await this.connection.requestMessage(
      WalletOp.HISTORY,
      WalletHistoryRequestSchema,
      { currency, referenceId, beforeTxId },
      WalletHistorySchema,
    );
    if (user !== this.connection.pendingOwner?.userId) throw new Error("Đã đổi người chơi");
    return page;
  }

  async quickSeat(group: SeatGroup, reservationId: string) {
    this.ensureValid();
    if (!this.names.has(group.moduleId)) throw new Error("Trò chưa có trong danh mục");
    const reply = await this.connection.requestMessage(
      SystemOp.QUICK_SEAT,
      QuickSeatRequestSchema,
      { group, reservationId },
      QuickSeatResponseSchema,
    );
    if (!reply.seat || !BigInt(reply.roomId) || reply.seat.reservationId !== reservationId)
      throw new Error("Kết quả giữ ghế không hợp lệ");
    return { roomId: BigInt(reply.roomId), seat: reply.seat };
  }

  async moderate(
    room: bigint,
    command: {
      action: ChatAction;
      reason: string;
      userId?: bigint;
      messageId?: bigint;
      durationSeconds?: number;
    },
  ): Promise<void> {
    this.ensureValid();
    const body = toBinary(ChatModerationSchema, create(ChatModerationSchema, command));
    await this.connection.request(SystemOp.CHAT_MODERATE, body, { room });
  }
}

/** Giữ cùng mã cho đến khi có kết quả. Có thể tra lại từ thiết bị khác của cùng tài khoản. */
export class SeatClient {
  constructor(
    private readonly connection: Connection,
    readonly roomId: bigint,
  ) {}

  private read(action: SeatAction, position: number, reservationId: string) {
    if (!Number.isInteger(position) || position < 0 || position >= 256) throw new RangeError("Vị trí ghế không hợp lệ");
    return this.connection.requestMessage(
      SystemOp.ROOM_SEATS,
      SeatRequestSchema,
      { action, position, reservationId },
      SeatSnapshotSchema,
      { room: this.roomId },
    );
  }

  list() {
    return this.read(SeatAction.LIST, 0, "");
  }

  reserve(position: number, reservationId: string) {
    return this.read(SeatAction.RESERVE, position, reservationId);
  }

  confirm({ position, reservationId }: Pick<RoomSeat, "position" | "reservationId">) {
    return this.read(SeatAction.CONFIRM, position, reservationId);
  }

  release({ position, reservationId }: Pick<RoomSeat, "position" | "reservationId">) {
    return this.read(SeatAction.RELEASE, position, reservationId);
  }
}
