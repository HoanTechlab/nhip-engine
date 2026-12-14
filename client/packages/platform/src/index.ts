export interface Owner {
  environment: string;
  userId: bigint;
}

/** Ứng dụng gốc có thể cung cấp kho bí mật của hệ điều hành. */
export interface SecretProvider {
  read(key: string): Promise<string | undefined>;
  write(key: string, value: string): Promise<void>;
  clear(key: string): Promise<void>;
}

function keyFor(owner: Owner): string {
  if (!owner.environment.trim() || owner.userId <= BigInt(0)) throw new Error("Thiếu tài khoản hoặc môi trường");
  return `bzn.session.${encodeURIComponent(owner.environment)}.${owner.userId}`;
}

/** Mặc định chỉ dùng bộ nhớ. Trình duyệt đăng nhập qua WebIdentity dùng cookie HttpOnly. */
export class SessionSecrets {
  readonly #memory = new Map<string, string>();
  readonly #provider: SecretProvider | undefined;
  constructor(provider?: SecretProvider) {
    this.#provider = provider;
  }
  async read(owner: Owner) {
    const key = keyFor(owner);
    return this.#provider ? this.#provider.read(key) : this.#memory.get(key);
  }

  async write(owner: Owner, value: string) {
    if (!value) throw new Error("Dữ liệu phiên trống");
    const key = keyFor(owner);
    if (this.#provider) return this.#provider.write(key, value);
    this.#memory.set(key, value);
  }

  async clear(owner: Owner) {
    const key = keyFor(owner);
    if (this.#provider) return this.#provider.clear(key);
    this.#memory.delete(key);
  }
}

export interface Status {
  visible: boolean;
  online: boolean;
}
export interface Lifecycle {
  current(): Status;
  watch(event: (next: Status, networkChanged: boolean) => void): () => void;
}

interface Source {
  addEventListener(name: string, handler: () => void): void;
  removeEventListener(name: string, handler: () => void): void;
}

export function browserLifecycle(
  window: Source,
  document: Source & { readonly hidden: boolean },
  network: { readonly onLine: boolean; readonly connection?: Source },
): Lifecycle {
  const current = () => ({ visible: !document.hidden, online: network.onLine });
  return {
    current,
    watch(emit) {
      const status = () => emit(current(), false);
      const changed = () => emit(current(), true);
      const connection = network.connection;
      window.addEventListener("online", status);
      window.addEventListener("offline", status);
      document.addEventListener("visibilitychange", status);
      connection?.addEventListener("change", changed);
      return () => {
        window.removeEventListener("online", status);
        window.removeEventListener("offline", status);
        document.removeEventListener("visibilitychange", status);
        connection?.removeEventListener("change", changed);
      };
    },
  };
}

/** Gộp tín hiệu trong lúc đồng bộ. Chỉ chạy lại khi đang hiển thị và có mạng. */
export function bindForeground(
  source: Lifecycle,
  resume: () => Promise<void>,
  onError: (error: unknown) => void,
): () => void {
  let status = source.current();
  let busy = false;
  let pending = false;
  let closed = false;
  async function flush() {
    if (busy) return;
    busy = true;
    try {
      while (!closed && pending && status.visible && status.online) {
        pending = false;
        try {
          await resume();
        } catch (error) {
          if (!closed) onError(error);
        }
      }
    } finally {
      busy = false;
    }
  }
  const off = source.watch((next, changed) => {
    const wake = changed || !status.visible || !status.online;
    status = next;
    if (!closed && wake && next.visible && next.online) {
      pending = true;
      void flush();
    }
  });
  return () => {
    closed = true;
    off();
  };
}
