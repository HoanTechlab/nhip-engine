import { type Int64Like, toBigInt } from "./int64.js";
import { batch, computed, type ReadSignal, type Signal, signal } from "./signal.js";

/** Hình dạng của `Balance` trong `@bzn/protocol`; khai báo tại đây để gói này không phụ thuộc gói nào. */
export interface BalanceLike {
  currency: number;
  amount: Int64Like;
  held?: Int64Like;
  epoch: Int64Like;
  version: Int64Like;
}

export interface BalanceEntry {
  readonly currency: number;
  /** Đơn vị nhỏ nhất, số nguyên (ADR-0015: bigint). */
  readonly amount: bigint;
  readonly held: bigint;
  readonly epoch: bigint;
  readonly version: bigint;
  /** Có thể đã cũ: mất kết nối hoặc resume thất bại mà chưa lấy lại số dư. */
  readonly needsSync: boolean;
}

/** So sánh từ điển `(epoch, version)`: âm nếu a < b, 0 nếu bằng, dương nếu a > b. */
export function compareVersion(aEpoch: bigint, aVersion: bigint, bEpoch: bigint, bVersion: bigint): number {
  if (aEpoch !== bEpoch) return aEpoch < bEpoch ? -1 : 1;
  if (aVersion !== bVersion) return aVersion < bVersion ? -1 : 1;
  return 0;
}

/**
 * Kho số dư của MỘT tài khoản, mỗi loại tiền một mục độc lập. Nhận một cập nhật khi và chỉ khi `(epoch, version)`
 * của nó lớn hơn hoặc bằng giá trị đang giữ của CHÍNH loại tiền đó (so sánh từ điển, ADR-0010); version của VIN và XU
 * không bao giờ so với nhau, version của hai tài khoản cũng vậy (xem `useAccount`).
 */
export class BalanceStore {
  private readonly slots = new Map<number, Signal<BalanceEntry | undefined>>();
  private readonly order = signal<readonly number[]>([]);
  /** Cờ cấp kho: bật khi `markNeedsSync` kể cả lúc chưa có mục nào; tắt khi áp ảnh chụp. */
  private readonly storeFlag = signal(false);
  private accountId: bigint | undefined;
  /** Mọi mục theo thứ tự loại tiền tăng dần. */
  readonly all: ReadSignal<readonly BalanceEntry[]>;
  /** Có bất kỳ số dư nào có thể đã cũ (hoặc chưa từng đồng bộ sau khi mất kết nối). */
  readonly needsSync: ReadSignal<boolean>;

  constructor() {
    this.all = computed(() => {
      const out: BalanceEntry[] = [];
      for (const currency of this.order.get()) {
        const entry = this.slot(currency).get();
        if (entry) out.push(entry);
      }
      return out;
    });
    this.needsSync = computed(() => this.storeFlag.get() || this.all.get().some((e) => e.needsSync));
  }

  private slot(currency: number): Signal<BalanceEntry | undefined> {
    let s = this.slots.get(currency);
    if (!s) {
      s = signal<BalanceEntry | undefined>(undefined);
      this.slots.set(currency, s);
    }
    return s;
  }

  /** Tài khoản đang giữ số dư (đặt bởi `useAccount`); `undefined` nếu chưa gắn hoặc đã đăng xuất. */
  get account(): bigint | undefined {
    return this.accountId;
  }

  /**
   * Gắn kho với tài khoản vừa được gateway xác thực (`undefined`: đã đăng xuất). Số dư của hai tài khoản không so
   * `(epoch, version)` với nhau được: giữ lại thì ảnh chụp của người sau có thể bị coi là cũ và UI tiếp tục hiện số dư
   * của người trước. Vì vậy khi đổi tài khoản, hoặc lần gắn đầu tiên mà kho đã có số dư không rõ của ai, mọi mục bị xoá
   * và kho bật cờ cần đồng bộ cho tới ảnh chụp kế tiếp. Cùng tài khoản thì không làm gì. Trả true nếu đã xoá.
   */
  useAccount(userId: Int64Like | undefined): boolean {
    const id = userId === undefined ? undefined : toBigInt(userId);
    if (this.accountId === id && (id !== undefined || this.order.peek().length === 0)) return false;
    const hadAccount = this.accountId !== undefined;
    this.accountId = id;
    if (!hadAccount && this.order.peek().length === 0) return false;
    batch(() => {
      for (const slot of this.slots.values()) slot.set(undefined);
      this.order.set([]);
      this.storeFlag.set(true);
    });
    return true;
  }

  /** Signal của một loại tiền (undefined nếu chưa có số dư). */
  balance(currency: number): ReadSignal<BalanceEntry | undefined> {
    return this.slot(currency);
  }

  /** Lấy giá trị hiện tại, không đăng ký phụ thuộc. */
  current(currency: number): BalanceEntry | undefined {
    return this.slot(currency).peek();
  }

  /**
   * Áp một sự kiện số dư. Trả `true` nếu được nhận. Sự kiện KHÔNG xoá `needsSync`: chỉ ảnh chụp (hoặc resume
   * thành công) mới xác nhận không còn lỡ gì.
   */
  applyEvent(balance: BalanceLike): boolean {
    return this.apply(balance, false);
  }

  /**
   * Áp kết quả `WALLET_OP_BALANCES_GET` (đủ mọi loại tiền). Mỗi mục theo cùng quy tắc `(epoch, version)` để một
   * ảnh chụp tới muộn không làm lùi số dư đã nhận từ sự kiện mới hơn; nhưng mọi loại tiền có trong ảnh chụp đều
   * được xoá `needsSync` (giá trị đang giữ đã bằng hoặc mới hơn ảnh chụp).
   */
  applySnapshot(balances: readonly BalanceLike[]): void {
    batch(() => {
      for (const b of balances) this.apply(b, true);
      this.storeFlag.set(false);
    });
  }

  private apply(balance: BalanceLike, clearFlag: boolean): boolean {
    if (!Number.isInteger(balance.currency) || balance.currency === 0) return false;
    const amount = toBigInt(balance.amount);
    const epoch = toBigInt(balance.epoch);
    const version = toBigInt(balance.version);
    const held = toBigInt(balance.held ?? 0);
    const slot = this.slot(balance.currency);
    const old = slot.peek();
    if (
      old &&
      (old.amount !== amount || old.held !== held) &&
      compareVersion(epoch, version, old.epoch, old.version) === 0
    ) {
      // Cùng (epoch, version) mà khác số tiền: dữ liệu mâu thuẫn, không biết bản nào đúng. Giữ bản cũ, đánh dấu cần
      // đồng bộ lại (kể cả khi đây là ảnh chụp) thay vì ghi đè lặng lẽ.
      if (!old.needsSync) slot.set(Object.freeze({ ...old, needsSync: true }));
      return false;
    }
    const newer = !old || compareVersion(epoch, version, old.epoch, old.version) >= 0;
    if (!newer) {
      if (clearFlag && old?.needsSync) slot.set({ ...old, needsSync: false });
      return false;
    }
    const needsSync = clearFlag ? false : (old?.needsSync ?? false);
    if (
      old &&
      old.amount === amount &&
      old.held === held &&
      old.epoch === epoch &&
      old.version === version &&
      old.needsSync === needsSync
    ) {
      return true;
    }
    batch(() => {
      if (!old) {
        this.order.set([...this.order.peek(), balance.currency].sort((x, y) => x - y));
      }
      slot.set(Object.freeze({ currency: balance.currency, amount, held, epoch, version, needsSync }));
    });
    return true;
  }

  /** Mất kết nối hoặc resume thất bại: mọi số dư đang giữ có thể đã cũ. */
  markNeedsSync(): void {
    batch(() => {
      this.storeFlag.set(true);
      for (const slot of this.slots.values()) {
        const e = slot.peek();
        if (e && !e.needsSync) slot.set({ ...e, needsSync: true });
      }
    });
  }

  /** Resume thành công (gateway đã phát lại đúng phần lỡ): không còn gì lỡ. */
  clearNeedsSync(): void {
    batch(() => {
      this.storeFlag.set(false);
      for (const slot of this.slots.values()) {
        const e = slot.peek();
        if (e?.needsSync) slot.set({ ...e, needsSync: false });
      }
    });
  }
}
