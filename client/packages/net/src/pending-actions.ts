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

/**
 * Kho lệnh đang chờ, lưu bền qua `KeyValueStorage` (một khoá, JSON). `add` ghi xuống trước khi trả về: người gọi
 * chỉ được gửi lệnh sau khi `add` thành công. `remove` chỉ gọi khi có trả lời dứt khoát. Thứ tự chèn được giữ để gửi
 * lại theo thứ tự tạo lệnh.
 */
export class PendingActionStore {
  private readonly actions = new Map<string, PendingAction>();
  /** Lỗi đọc dữ liệu cũ (hỏng định dạng); dữ liệu hỏng được giữ ở khoá `<key>.corrupt` thay vì mất lặng lẽ. */
  readonly loadError: unknown;

  constructor(
    private readonly storage: KeyValueStorage,
    private readonly key: string,
  ) {
    let loadError: unknown;
    try {
      const raw = storage.getItem(key);
      if (raw) {
        try {
          const parsed = JSON.parse(raw) as StoredShape;
          if (parsed.v !== 1 || !Array.isArray(parsed.actions)) throw new Error("định dạng không hỗ trợ");
          for (const a of parsed.actions) {
            this.actions.set(a.id, {
              actionId: a.id,
              op: a.op,
              room: BigInt(a.room),
              body: fromHex(a.body),
              createdAt: a.at,
            });
          }
        } catch (e) {
          loadError = e;
          this.actions.clear();
          storage.setItem(`${key}.corrupt`, raw);
        }
      }
    } catch (e) {
      loadError = e;
    }
    this.loadError = loadError;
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
    } catch {
      // Không ghi được thì lần khởi động sau lệnh được gửi lại: server chống trùng theo actionId nên an toàn.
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
