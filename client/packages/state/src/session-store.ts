import { type Int64Like, toBigInt } from "./int64.js";
import { batch, computed, type ReadSignal, signal } from "./signal.js";

/** Trạng thái kết nối do `@bzn/net` báo; giữ dạng chuỗi để gói này không phụ thuộc `@bzn/net`. */
export type ConnectionStatus = string;

/** Phiên đăng nhập và trạng thái kết nối cho UI (chỉ báo "đang nối lại", "ngoại tuyến"...). */
export class SessionStore {
  private readonly statusSignal = signal<ConnectionStatus>("idle");
  private readonly userIdSignal = signal<bigint | undefined>(undefined);
  private readonly sessionIdSignal = signal<string | undefined>(undefined);
  private readonly errorSignal = signal<string | undefined>(undefined);

  readonly status: ReadSignal<ConnectionStatus> = this.statusSignal;
  readonly userId: ReadSignal<bigint | undefined> = this.userIdSignal;
  readonly sessionId: ReadSignal<string | undefined> = this.sessionIdSignal;
  readonly lastError: ReadSignal<string | undefined> = this.errorSignal;
  /** Đã xác thực và đồng bộ xong, sẵn sàng nhận lệnh. */
  readonly online: ReadSignal<boolean> = computed(() => this.statusSignal.get() === "ready");

  setStatus(status: ConnectionStatus): void {
    this.statusSignal.set(status);
  }

  setAuthenticated(userId: Int64Like, sessionId: string): void {
    batch(() => {
      this.userIdSignal.set(toBigInt(userId));
      this.sessionIdSignal.set(sessionId);
      this.errorSignal.set(undefined);
    });
  }

  setError(message: string | undefined): void {
    this.errorSignal.set(message);
  }

  clear(): void {
    batch(() => {
      this.userIdSignal.set(undefined);
      this.sessionIdSignal.set(undefined);
      this.errorSignal.set(undefined);
    });
  }
}
