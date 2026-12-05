import { ActionMismatchError, PersistError } from "./errors.js";
import type { KeyValueStorage } from "./storage.js";

/** Lệnh đổi trạng thái/tiền đang chờ kết quả dứt khoát. `body` là byte của thân lệnh, đã chứa `actionId` của game. */
export interface PendingAction {
  readonly actionId: string;
  readonly op: number;
  /** 0n nếu không gắn phòng. */
  readonly room: bigint;
  readonly body: Uint8Array;
  readonly createdAt: number;
}

interface StoredAction {
  id: string;
  op: number;
  room: string;
  body: string;
  at: number;
}

interface StoredShape {
  v: 1;
  actions: StoredAction[];
}

const HEX = "0123456789abcdef".split("");

function toHex(bytes: Uint8Array): string {
  let out = "";
  for (const b of bytes) out += `${HEX[b >> 4]}${HEX[b & 15]}`;
  return out;
}

function fromHex(text: string): Uint8Array {
  if (text.length % 2 !== 0) throw new Error("hex lẻ");
  const out = new Uint8Array(text.length / 2);
  for (let i = 0; i < out.length; i++) {
    const byte = Number.parseInt(text.slice(i * 2, i * 2 + 2), 16);
    if (Number.isNaN(byte)) throw new Error("hex sai");
    out[i] = byte;
  }
  return out;
}

function sameBytes(a: Uint8Array, b: Uint8Array): boolean {
  if (a.length !== b.length) return false;
  for (let i = 0; i < a.length; i++) if (a[i] !== b[i]) return false;
  return true;
}

function parseStored(a: unknown): PendingAction {
  const x = a as Partial<StoredAction> | null;
  if (!x || typeof x.id !== "string" || x.id === "") throw new Error("thiếu id");
  if (typeof x.op !== "number" || !Number.isInteger(x.op)) throw new Error("op sai");
  if (typeof x.room !== "string" || typeof x.body !== "string") throw new Error("room/body sai");
  return {
    actionId: x.id,
    op: x.op,
    room: BigInt(x.room),
    body: fromHex(x.body),
    createdAt: typeof x.at === "number" ? x.at : 0,
  };
}

/**
 * Kho lệnh đang chờ, lưu bền qua `KeyValueStorage` (một khoá, JSON). `add` ghi xuống trước khi trả về: người gọi
 * chỉ được gửi lệnh sau khi `add` thành công. `remove` chỉ gọi khi có trả lời dứt khoát. Thứ tự chèn được giữ để gửi
 * lại theo thứ tự tạo lệnh.
 */
export class PendingActionStore {
  private readonly actions = new Map<string, PendingAction>();
  /**
   * Lỗi đọc dữ liệu cũ. Mục hỏng được cách ly từng mục (các lệnh còn đọc được vẫn giữ và gửi lại); phần hỏng được
   * NỐI THÊM vào khoá `<key>.corrupt` (danh sách `{at, raw}`), không ghi đè lần hỏng trước.
   */
  readonly loadError: unknown;

  constructor(
    private readonly storage: KeyValueStorage,
    private readonly key: string,
    /** Ghi xuống kho lỗi ở chỗ không ném được cho người gọi (xoá lệnh đã xong, cách ly dữ liệu hỏng). */
    private readonly onPersistError: (error: unknown) => void = () => {},
  ) {
    let loadError: unknown;
    try {
      const raw = storage.getItem(key);
      if (raw) {
        let entries: unknown[] | undefined;
        try {
          const parsed = JSON.parse(raw) as StoredShape;
          if (parsed?.v !== 1 || !Array.isArray(parsed.actions)) throw new Error("định dạng không hỗ trợ");
          entries = parsed.actions;
        } catch (e) {
          loadError = e;
          this.quarantine(raw);
        }
        const bad: unknown[] = [];
        for (const a of entries ?? []) {
          try {
            const action = parseStored(a);
            if (!this.actions.has(action.actionId)) this.actions.set(action.actionId, action);
          } catch (e) {
            loadError ??= e;
            bad.push(a);
          }
        }
        if (bad.length > 0) this.quarantine(JSON.stringify(bad));
      }
    } catch (e) {
      loadError ??= e;
    }
    this.loadError = loadError;
  }

  /** Nối dữ liệu hỏng vào `<key>.corrupt`, giữ các lần trước. */
  private quarantine(raw: string): void {
    const corruptKey = `${this.key}.corrupt`;
    try {
      let list: unknown[] = [];
      try {
        const old = this.storage.getItem(corruptKey);
        const parsed: unknown = old ? JSON.parse(old) : [];
        list = Array.isArray(parsed) ? parsed : [{ at: 0, raw: old }];
      } catch {
        list = [{ at: 0, raw: this.storage.getItem(corruptKey) }];
      }
      list.push({ at: Date.now(), raw });
      this.storage.setItem(corruptKey, JSON.stringify(list));
    } catch (e) {
      this.onPersistError(e);
    }
  }

  get size(): number {
    return this.actions.size;
  }

  has(actionId: string): boolean {
    return this.actions.has(actionId);
  }

  get(actionId: string): PendingAction | undefined {
    return this.actions.get(actionId);
  }

  /** Theo thứ tự tạo. */
  list(): PendingAction[] {
    return [...this.actions.values()];
  }

  /**
   * Lưu lệnh mới. Cùng actionId và cùng nội dung: không làm gì (trả lệnh cũ). Khác nội dung: `ActionMismatchError`.
   * Ghi xuống kho lỗi thì ném `PersistError` và không giữ lệnh trong bộ nhớ.
   */
  add(action: PendingAction): PendingAction {
    const old = this.actions.get(action.actionId);
    if (old) {
      if (old.op !== action.op || old.room !== action.room || !sameBytes(old.body, action.body)) {
        throw new ActionMismatchError(action.actionId);
      }
      return old;
    }
    this.actions.set(action.actionId, action);
    try {
      this.persist();
    } catch (e) {
      this.actions.delete(action.actionId);
      throw new PersistError(e);
    }
    return action;
  }

  /** Xoá khi đã có trả lời dứt khoát. Trả true nếu có lệnh bị xoá. */
  remove(actionId: string): boolean {
    if (!this.actions.delete(actionId)) return false;
    try {
      this.persist();
    } catch (e) {
      // Lần khởi động sau lệnh được gửi lại (server chống trùng theo actionId, trả lại cùng kết quả) và được báo
      // `actionSettled` thêm một lần: app phải xử lý kết quả theo actionId một cách idempotent. Báo lỗi để app biết.
      this.onPersistError(e);
    }
    return true;
  }

  private persist(): void {
    if (this.actions.size === 0) {
      this.storage.removeItem(this.key);
      return;
    }
    const shape: StoredShape = {
      v: 1,
      actions: [...this.actions.values()].map((a) => ({
        id: a.actionId,
        op: a.op,
        room: a.room.toString(),
        body: toHex(a.body),
        at: a.createdAt,
      })),
    };
    this.storage.setItem(this.key, JSON.stringify(shape));
  }
}
