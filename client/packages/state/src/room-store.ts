import { type Int64Like, toBigInt } from "./int64.js";
import { batch, type ReadSignal, type Signal, signal } from "./signal.js";

export interface RoomSnapshotLike {
  roomId: Int64Like;
  version: Int64Like;
  state: Uint8Array;
}

export interface RoomEntry {
  readonly roomId: bigint;
  /** Phiên bản của trạng thái đã biết: lớn nhất trong ảnh chụp và các sự kiện đã nhận. */
  readonly version: bigint;
  readonly snapshotVersion: bigint;
  readonly state: Uint8Array;
  readonly needsSync: boolean;
}

/** Game cung cấp: lấy phiên bản (và nội dung đã giải mã) từ thân sự kiện phòng. */
export type RoomEventDecoder<E> = (body: Uint8Array) => { version: Int64Like; event: E };

export interface AcceptedRoomEvent<E> {
  readonly roomId: bigint;
  readonly version: bigint;
  readonly event: E;
}

/** Số sự kiện tối đa giữ chờ ảnh chụp đầu tiên của một phòng; quá thì bỏ cái cũ nhất (đếm vào `dropped`). */
const MAX_BUFFERED_EVENTS = 1000;

/**
 * Kho phòng. Ảnh chụp mang `version` = phiên bản trạng thái SAU khi đã áp mọi sự kiện tới phiên bản đó, nên sự
 * kiện có `version <= snapshotVersion` đã nằm trong ảnh chụp và bị bỏ. Sự kiện tới trước ảnh chụp đầu tiên của phòng
 * (JOIN đăng ký nhận sự kiện trước khi ảnh chụp về) được giữ lại rồi phát theo thứ tự phiên bản khi ảnh chụp tới.
 */
export class RoomStore<E = Uint8Array> {
  private readonly slots = new Map<bigint, Signal<RoomEntry | undefined>>();
  private readonly buffered = new Map<bigint, { version: bigint; event: E }[]>();
  private readonly listeners = new Set<(e: AcceptedRoomEvent<E>) => void>();
  private readonly snapshotListeners = new Set<(entry: RoomEntry) => void>();
  private readonly droppedCount = signal(0);
  private readonly flagged = signal(false);
  private accountId: bigint | undefined;
  /** Có phòng nào đang đánh dấu cần đồng bộ lại. */
  readonly needsSync: ReadSignal<boolean> = this.flagged;

  constructor(private readonly decode: RoomEventDecoder<E>) {}

  private refreshFlag(): void {
    let any = false;
    for (const s of this.slots.values()) {
      if (s.peek()?.needsSync) any = true;
    }
    this.flagged.set(any);
  }

  private slot(roomId: bigint): Signal<RoomEntry | undefined> {
    let s = this.slots.get(roomId);
    if (!s) {
      s = signal<RoomEntry | undefined>(undefined);
      this.slots.set(roomId, s);
    }
    return s;
  }

  /** Tài khoản đang giữ trạng thái phòng (đặt bởi `useAccount`); `undefined` nếu chưa gắn hoặc đã đăng xuất. */
  get account(): bigint | undefined {
    return this.accountId;
  }

  /**
   * Gắn kho với tài khoản vừa được gateway xác thực (`undefined`: đã đăng xuất). Ảnh chụp phòng là của phiên nên có thể
   * chứa phần riêng của người chơi (cược của mình...). Đổi tài khoản, hoặc lần gắn đầu tiên mà kho đã có phòng không rõ
   * của ai: bỏ mọi phòng và sự kiện đang giữ (người sau tự vào phòng lại). Cùng tài khoản thì không làm gì. Trả true
   * nếu đã xoá.
   */
  useAccount(userId: Int64Like | undefined): boolean {
    const id = userId === undefined ? undefined : toBigInt(userId);
    let held = this.buffered.size > 0;
    for (const s of this.slots.values()) if (s.peek()) held = true;
    if (this.accountId === id && (id !== undefined || !held)) return false;
    const hadAccount = this.accountId !== undefined;
    this.accountId = id;
    if (!hadAccount && !held) return false;
    this.buffered.clear();
    batch(() => {
      for (const s of this.slots.values()) s.set(undefined);
      this.refreshFlag();
    });
    return true;
  }

  room(roomId: Int64Like): ReadSignal<RoomEntry | undefined> {
    return this.slot(toBigInt(roomId));
  }

  current(roomId: Int64Like): RoomEntry | undefined {
    return this.slot(toBigInt(roomId)).peek();
  }

  /** Số sự kiện đã bị bỏ vì cũ hơn ảnh chụp (để theo dõi). */
  get dropped(): ReadSignal<number> {
    return this.droppedCount;
  }

  /** Đăng ký nhận sự kiện đã được nhận (đã qua lọc phiên bản). Trả hàm huỷ. */
  onEvent(listener: (e: AcceptedRoomEvent<E>) => void): () => void {
    this.listeners.add(listener);
    return () => this.listeners.delete(listener);
  }

  /** Đăng ký nhận ảnh chụp đã áp (game đặt lại mô hình của mình theo ảnh chụp). */
  onSnapshot(listener: (entry: RoomEntry) => void): () => void {
    this.snapshotListeners.add(listener);
    return () => this.snapshotListeners.delete(listener);
  }

  /**
   * Áp ảnh chụp. Phòng đang `needsSync` (mất kết nối, thiếu seq) nhận mọi ảnh chụp: trạng thái cũ không còn tin được,
   * và sự kiện tới trong lúc đó đã được giữ lại để phát sau ảnh chụp. Phòng đang khớp thì từ chối (trả false) ảnh
   * chụp cũ hơn phiên bản đã biết: đó là ảnh chụp tới muộn, trạng thái hiện có đã mới hơn.
   */
  applySnapshot(snapshot: RoomSnapshotLike): boolean {
    const roomId = toBigInt(snapshot.roomId);
    const version = toBigInt(snapshot.version);
    const slot = this.slot(roomId);
    const old = slot.peek();
    if (old && !old.needsSync && version < old.version) return false;
    const entry: RoomEntry = Object.freeze({
      roomId,
      version,
      snapshotVersion: version,
      state: snapshot.state,
      needsSync: false,
    });
    const pending = this.buffered.get(roomId);
    this.buffered.delete(roomId);
    batch(() => {
      slot.set(entry);
      this.refreshFlag();
    });
    for (const l of this.snapshotListeners) l(entry);
    if (pending) {
      pending.sort((a, b) => (a.version < b.version ? -1 : a.version > b.version ? 1 : 0));
      for (const p of pending) this.accept(roomId, p.version, p.event);
    }
    return true;
  }

  /**
   * Áp một sự kiện phòng thô (thân do game mã hoá). Trả true nếu được nhận hoặc đang chờ. Phòng chưa có ảnh chụp
   * hoặc đang `needsSync`: giữ sự kiện lại (không áp lên trạng thái đã cũ), phát khi ảnh chụp tới hoặc khi
   * `clearNeedsSync` (resume thành công: gateway đã phát lại đủ).
   */
  applyEvent(roomId: Int64Like, body: Uint8Array): boolean {
    const id = toBigInt(roomId);
    const decoded = this.decode(body);
    const version = toBigInt(decoded.version);
    const old = this.slot(id).peek();
    if (!old || old.needsSync) {
      let list = this.buffered.get(id);
      if (!list) {
        list = [];
        this.buffered.set(id, list);
      }
      if (list.length >= MAX_BUFFERED_EVENTS) {
        list.shift();
        this.droppedCount.update((n) => n + 1);
      }
      list.push({ version, event: decoded.event });
      return true;
    }
    if (version <= old.version) {
      this.droppedCount.update((n) => n + 1);
      return false;
    }
    this.accept(id, version, decoded.event);
    return true;
  }

  private accept(roomId: bigint, version: bigint, event: E): void {
    const slot = this.slot(roomId);
    const old = slot.peek();
    if (old && version <= old.version) {
      this.droppedCount.update((n) => n + 1);
      return;
    }
    if (old) slot.set(Object.freeze({ ...old, version }));
    for (const l of this.listeners) l({ roomId, version, event });
  }

  markNeedsSync(): void {
    batch(() => {
      for (const s of this.slots.values()) {
        const e = s.peek();
        if (e && !e.needsSync) s.set({ ...e, needsSync: true });
      }
      this.refreshFlag();
    });
  }

  clearNeedsSync(): void {
    const flush: bigint[] = [];
    batch(() => {
      for (const [roomId, s] of this.slots) {
        const e = s.peek();
        if (e?.needsSync) {
          s.set({ ...e, needsSync: false });
          flush.push(roomId);
        }
      }
      this.refreshFlag();
    });
    // Sự kiện giữ lại trong lúc `needsSync`: phát theo thứ tự phiên bản (lọc bản đã có).
    for (const roomId of flush) {
      const pending = this.buffered.get(roomId);
      this.buffered.delete(roomId);
      if (!pending) continue;
      pending.sort((a, b) => (a.version < b.version ? -1 : a.version > b.version ? 1 : 0));
      for (const p of pending) this.accept(roomId, p.version, p.event);
    }
  }

  /** Rời phòng: bỏ mục và sự kiện đang chờ. */
  remove(roomId: Int64Like): void {
    const id = toBigInt(roomId);
    this.buffered.delete(id);
    this.slot(id).set(undefined);
    this.refreshFlag();
  }
}
