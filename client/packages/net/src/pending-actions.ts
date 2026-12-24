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

/**
 * Chủ của một kho lệnh chờ: môi trường server và tài khoản đã được gateway xác thực (`AuthResponse.user_id`). Lệnh chỉ
 * được gửi lại trên phiên của đúng chủ này; hai môi trường hoặc hai tài khoản trên cùng máy không bao giờ dùng chung.
 */
export interface PendingOwner {
  readonly environment: string;
  readonly userId: bigint;
}

interface StoredAction {
  id: string;
  op: number;
  room: string;
  body: string;
  at: number;
}

/** Định dạng 2: ghi rõ chủ để khi nạp chứng minh được dữ liệu thuộc đúng môi trường và tài khoản. */
interface StoredShape {
  v: 2;
  env: string;
  user: string;
  actions: StoredAction[];
}

/** Khoá mặc định của bản trước (định dạng 1, không ghi chủ, dùng chung mọi tài khoản trên máy). */
export const LEGACY_PENDING_KEY = "bzn.pending-actions";

/**
 * Khoá lưu của một chủ: `<tiền tố>.<môi trường>.<userId>`. Môi trường được mã hoá (kể cả dấu chấm) nên phần cuối luôn
 * là userId thập phân và hai chủ khác nhau không bao giờ trùng khoá.
 */
export function pendingActionsKey(prefix: string, owner: PendingOwner): string {
  return `${prefix}.${encodeURIComponent(owner.environment).replaceAll(".", "%2E")}.${owner.userId.toString()}`;
}

const HEX = "0123456789abcdef".split("");

function toHex(bytes: Uint8Array): string {
  let out = "";
  for (const b of bytes) out += `${HEX[b >> 4]}${HEX[b & 15]}`;
  return out;
}

function fromHex(text: string): Uint8Array {
  if (text.length % 2 !== 0) throw new Error("hex lẻ");
  if (!/^[0-9a-f]*$/i.test(text)) throw new Error("hex sai");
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
 * Nối dữ liệu không dùng được vào `<key>.corrupt` (danh sách `{at, reason, raw}`), giữ các lần trước. Trả true nếu đã
 * ghi được; khi đó người gọi mới được xoá bản gốc.
 */
function quarantine(
  storage: KeyValueStorage,
  key: string,
  raw: string,
  reason: string,
  onPersistError: (error: unknown) => void,
): boolean {
  const corruptKey = `${key}.corrupt`;
  try {
    let list: unknown[];
    try {
      const old = storage.getItem(corruptKey);
      const parsed: unknown = old ? JSON.parse(old) : [];
      list = Array.isArray(parsed) ? parsed : [{ at: 0, raw: old }];
    } catch {
      list = [{ at: 0, raw: storage.getItem(corruptKey) }];
    }
    // Lần trước đã sao lưu nhưng xoá khoá chính thất bại: không nhân bản dữ liệu sau mỗi lần mở app.
    const last = list.at(-1) as { raw?: unknown; reason?: unknown } | undefined;
    if (last?.raw === raw && last.reason === reason) return true;
    list.push({ at: Date.now(), reason, raw });
    storage.setItem(corruptKey, JSON.stringify(list));
    return true;
  } catch (e) {
    onPersistError(e);
    return false;
  }
}

function messageOf(e: unknown): string {
  return e instanceof Error ? e.message : String(e);
}

/**
 * Kho lệnh đang chờ của MỘT chủ (môi trường + tài khoản), lưu bền qua `KeyValueStorage`. Kho có thể liệt kê
 * khoá lưu mỗi lệnh riêng; kho cũ không liệt kê được dùng một khoá JSON. `add` ghi
 * xuống trước khi trả về: người gọi chỉ được gửi lệnh sau khi `add` thành công. `remove` chỉ gọi khi có trả lời dứt
 * khoát. Thứ tự chèn được giữ để gửi lại theo thứ tự tạo lệnh.
 */
export class PendingActionStore {
  private readonly actions = new Map<string, PendingAction>();
  private readonly individualKeys: boolean;
  /**
   * Lỗi đọc dữ liệu cũ. Dữ liệu không chứng minh được thuộc chủ này (định dạng cũ, ghi chủ khác) bị cách ly nguyên
   * khối; mục hỏng bị cách ly từng mục (các lệnh còn đọc được vẫn giữ và gửi lại). Phần cách ly được NỐI THÊM vào
   * khoá `<key>.corrupt`, không ghi đè lần trước, rồi mới bỏ khỏi khoá chính để lần mở sau không cách ly lại.
   */
  readonly loadError: unknown;
  private readonly writable: boolean;

  constructor(
    private readonly storage: KeyValueStorage,
    private readonly key: string,
    readonly owner: PendingOwner,
    /** Ghi xuống kho lỗi ở chỗ không ném được cho người gọi (xoá lệnh đã xong, cách ly dữ liệu). */
    private readonly onPersistError: (error: unknown) => void = () => {},
  ) {
    this.individualKeys = typeof storage.key === "function" && typeof storage.length === "number";
    let loadError: unknown;
    let moved = false;
    let movedAll = true;
    try {
      const raw = storage.getItem(key);
      if (raw) {
        let entries: unknown[] | undefined;
        try {
          entries = this.entriesOf(JSON.parse(raw));
        } catch (e) {
          loadError = e;
          moved = true;
          movedAll = quarantine(storage, key, raw, messageOf(e), onPersistError) && movedAll;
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
        if (bad.length > 0) {
          moved = true;
          movedAll = quarantine(storage, key, JSON.stringify(bad), "mục hỏng", onPersistError) && movedAll;
        }
      }
    } catch (e) {
      loadError ??= e;
      movedAll = false;
    }
    if (this.individualKeys && movedAll) {
      try {
        // Chuyển định dạng 2 sang từng khoá; chỉ xoá bản cũ sau khi đã ghi đủ mọi mục.
        for (const action of this.actions.values()) {
          const actionKey = this.actionKey(action.actionId);
          if (storage.getItem(actionKey) === null) storage.setItem(actionKey, JSON.stringify(this.stored(action)));
        }
        if (storage.getItem(key) !== null) storage.removeItem(key);
        this.actions.clear();
        this.reloadIndividual();
      } catch (e) {
        loadError ??= e;
        movedAll = false;
      }
    }
    this.loadError = loadError;
    // Đọc hoặc cách ly thất bại: cả lần thêm/xoá sau đó cũng không được ghi đè dữ liệu chưa sao lưu.
    this.writable = movedAll;
    // Chỉ viết lại khoá chính khi phần cách ly đã nằm an toàn ở `.corrupt`; ghi lỗi thì giữ nguyên để không mất gì.
    if (moved && movedAll && !this.individualKeys) {
      try {
        this.persist();
      } catch (e) {
        onPersistError(e);
      }
    }
  }

  /**
   * Cách ly khoá không ghi chủ (định dạng 1 của bản trước, mặc định `bzn.pending-actions`): không chứng minh được thuộc
   * môi trường và tài khoản nào nên không bao giờ gửi lại. Chuyển nguyên văn sang `<key>.corrupt` rồi xoá khoá cũ.
   * Trả lỗi mô tả để báo app; `undefined` nếu khoá không có dữ liệu.
   */
  static quarantineUnowned(
    storage: KeyValueStorage,
    key: string = LEGACY_PENDING_KEY,
    onPersistError: (error: unknown) => void = () => {},
  ): unknown {
    let raw: string | null;
    try {
      raw = storage.getItem(key);
    } catch (e) {
      return e;
    }
    if (!raw) return undefined;
    if (!quarantine(storage, key, raw, "không rõ môi trường và tài khoản", onPersistError)) {
      return new Error(`không thể cách ly lệnh chờ ở khoá ${key}; giữ nguyên, không gửi lại`);
    }
    try {
      storage.removeItem(key);
    } catch (e) {
      onPersistError(e);
      return new Error(`đã sao lưu nhưng chưa xoá được khoá ${key}; không gửi lại`);
    }
    return new Error(`lệnh chờ ở khoá ${key} không ghi môi trường và tài khoản; đã cách ly, không gửi lại`);
  }

  private entriesOf(parsed: unknown): unknown[] {
    const shape = parsed as { v?: unknown; env?: unknown; user?: unknown; actions?: unknown } | null;
    if (shape?.v === 1) throw new Error("lệnh chờ định dạng 1 không ghi môi trường và tài khoản");
    if (shape?.v !== 2 || !Array.isArray(shape.actions)) throw new Error("định dạng không hỗ trợ");
    if (shape.env !== this.owner.environment || shape.user !== this.owner.userId.toString()) {
      throw new Error("lệnh chờ ghi chủ khác môi trường hoặc tài khoản của khoá này");
    }
    return shape.actions;
  }

  get size(): number {
    if (this.individualKeys && this.writable) this.reloadIndividual();
    return this.actions.size;
  }

  has(actionId: string): boolean {
    return this.get(actionId) !== undefined;
  }

  get(actionId: string): PendingAction | undefined {
    if (this.individualKeys && this.writable) this.reloadIndividual();
    return this.actions.get(actionId);
  }

  /** Theo thứ tự tạo. */
  list(): PendingAction[] {
    if (this.individualKeys && this.writable) this.reloadIndividual();
    const actions = [...this.actions.values()];
    return this.individualKeys ? actions.sort((a, b) => a.createdAt - b.createdAt) : actions;
  }

  /**
   * Lưu lệnh mới. Cùng actionId và cùng nội dung: không làm gì (trả lệnh cũ). Khác nội dung: `ActionMismatchError`.
   * Ghi xuống kho lỗi thì ném `PersistError` và không giữ lệnh trong bộ nhớ.
   */
  add(action: PendingAction): PendingAction {
    if (!this.writable) throw new PersistError(new Error("chưa đọc hoặc cách ly được dữ liệu cũ"));
    const old = this.get(action.actionId);
    if (old) {
      if (old.op !== action.op || old.room !== action.room || !sameBytes(old.body, action.body)) {
        throw new ActionMismatchError(action.actionId);
      }
      return old;
    }
    this.actions.set(action.actionId, action);
    try {
      if (this.individualKeys)
        this.storage.setItem(this.actionKey(action.actionId), JSON.stringify(this.stored(action)));
      else this.persist();
    } catch (e) {
      this.actions.delete(action.actionId);
      throw new PersistError(e);
    }
    return action;
  }

  /** Xoá khi đã có trả lời dứt khoát. Trả true nếu có lệnh bị xoá. */
  remove(actionId: string): boolean {
    if (this.individualKeys && this.writable) this.reloadIndividual();
    if (!this.actions.delete(actionId)) return false;
    try {
      if (this.individualKeys) this.storage.removeItem(this.actionKey(actionId));
      else this.persist();
    } catch (e) {
      // Lần khởi động sau lệnh được gửi lại (server chống trùng theo actionId, trả lại cùng kết quả) và được báo
      // `actionSettled` thêm một lần: app phải xử lý kết quả theo actionId một cách idempotent. Báo lỗi để app biết.
      this.onPersistError(e);
    }
    return true;
  }

  private actionKey(id: string): string {
    return `${this.key}.action.${encodeURIComponent(id)}`;
  }

  private stored(a: PendingAction): StoredAction {
    return { id: a.actionId, op: a.op, room: a.room.toString(), body: toHex(a.body), at: a.createdAt };
  }

  private reloadIndividual(): void {
    const prefix = `${this.key}.action.`;
    const found = new Map<string, PendingAction>();
    const keys: string[] = [];
    for (let i = 0; i < (this.storage.length ?? 0); i++) {
      const key = this.storage.key?.(i);
      if (key?.startsWith(prefix)) keys.push(key);
    }
    for (const key of keys) {
      const raw = this.storage.getItem(key);
      if (raw === null) continue;
      try {
        const action = parseStored(JSON.parse(raw));
        if (this.actionKey(action.actionId) !== key) throw new Error("id không khớp khoá");
        found.set(action.actionId, action);
      } catch (e) {
        if (!quarantine(this.storage, key, raw, messageOf(e), this.onPersistError)) throw e;
        try {
          this.storage.removeItem(key);
        } catch (error) {
          this.onPersistError(error);
          throw error;
        }
        this.onPersistError(e);
      }
    }
    this.actions.clear();
    for (const [id, action] of found) this.actions.set(id, action);
  }

  private persist(): void {
    if (!this.writable) throw new Error("chưa đọc hoặc cách ly được dữ liệu cũ; cần nạp lại kho");
    if (this.actions.size === 0) {
      this.storage.removeItem(this.key);
      return;
    }
    const shape: StoredShape = {
      v: 2,
      env: this.owner.environment,
      user: this.owner.userId.toString(),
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
