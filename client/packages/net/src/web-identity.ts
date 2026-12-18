export interface IdentityChallenge {
  challengeId: string;
  expiresIn: number;
}

export interface PlayerAccount {
  userId: string;
  username: string;
  nickname: string;
}

function readAccount(input: unknown): PlayerAccount {
  const profile = input as Partial<PlayerAccount> | undefined;
  if (
    typeof profile?.userId !== "string" ||
    !/^[1-9]\d{0,18}$/.test(profile.userId) ||
    typeof profile.username !== "string" ||
    !profile.username ||
    typeof profile.nickname !== "string" ||
    !profile.nickname
  )
    throw new IdentityError(502, "INVALID_IDENTITY_RESPONSE");
  return { userId: profile.userId, username: profile.username, nickname: profile.nickname };
}

const CHANGE = "bzn-account-change";
let channel: BroadcastChannel | undefined;
function accountChannel() {
  if (!("document" in globalThis) || typeof BroadcastChannel === "undefined") return undefined;
  try {
    channel ??= new BroadcastChannel(CHANGE);
    return channel;
  } catch {
    return undefined;
  }
}

function notifyAccountChange() {
  // Chỉ báo có thay đổi. Mỗi thẻ tự xác thực lại bằng cookie, không trao đổi mã đăng nhập.
  const bus = accountChannel();
  if (bus) {
    try {
      bus.postMessage(null);
      return;
    } catch {
      // Trình duyệt có thể chặn kênh liên thẻ. Dùng thông báo storage khi có thể.
    }
  }
  if (!("document" in globalThis)) return;
  try {
    globalThis.localStorage?.setItem(CHANGE, crypto.randomUUID());
  } catch {
    // Khi trình duyệt chặn lưu cục bộ, vẫn xác nhận lại phiên qua máy chủ.
  }
}

export function onAccountChange(fn: () => void) {
  const bus = accountChannel();
  bus?.addEventListener("message", fn);
  type Subscriber = (event: { key: string | null }) => void;
  const target = globalThis as {
    addEventListener?(type: "storage", listener: Subscriber): void;
    removeEventListener?(type: "storage", listener: Subscriber): void;
  };
  const receive: Subscriber = (event) => {
    if (event.key === CHANGE) fn();
  };
  target.addEventListener?.("storage", receive);
  return () => {
    bus?.removeEventListener("message", fn);
    target.removeEventListener?.("storage", receive);
  };
}

export class IdentityError extends Error {
  constructor(
    readonly status: number,
    readonly code: string,
  ) {
    super(code);
    this.name = "IdentityError";
  }
}

interface Access {
  token: string;
  refreshAt: number;
}

interface SessionLocks {
  request<T>(name: string, fn: () => Promise<T>): Promise<T>;
}

const SESSION_LOCK = "bzn-identity-cookie";
const REFRESH_EARLY_MS = 30_000;
let sessionTail: Promise<unknown> = Promise.resolve();

/** Client web cùng origin. JWT nằm trong bộ nhớ, trình duyệt tự quản lý cookie làm mới. */
export class WebIdentity {
  #access: Access | undefined;
  #guest = false;
  #account: PlayerAccount | undefined;

  constructor(
    private readonly http: typeof fetch = globalThis.fetch.bind(globalThis),
    private readonly now: () => number = Date.now,
  ) {}

  register(username: string, password: string): Promise<IdentityChallenge> {
    return this.challenge("register", username, password);
  }

  login(username: string, password: string): Promise<IdentityChallenge> {
    return this.challenge("login", username, password);
  }

  get account() {
    return this.#account;
  }

  get needsRefresh() {
    return !this.#access || this.#access.refreshAt <= this.now();
  }

  sessionProfile(): Promise<PlayerAccount | undefined> {
    return this.serialized(async () => {
      const response = await this.post("account/session", {});
      const data = (await response.json()) as { signedIn: boolean; account?: unknown };
      if (data.signedIn === false) return undefined;
      return readAccount(data.account);
    });
  }

  signInWithPassword(action: "register" | "login", username: string, password: string, nickname = "") {
    return this.serialized(async () => {
      const credentials: Record<string, string> = { username, password };
      if (action === "register") credentials.nickname = nickname;
      await this.saveAccess(`account/${action}`, credentials);
      if (!this.#account) throw new IdentityError(502, "INVALID_IDENTITY_RESPONSE");
      notifyAccountChange();
      return this.#account;
    });
  }

  /** Phiên khách không dùng cookie và không tự đổi sang tài khoản đã đăng nhập khi hết hạn. */
  async guest(): Promise<void> {
    await this.serialized(() => this.saveAccess("guest", {}));
  }

  async verify(challengeId: string, code: string): Promise<void> {
    await this.serialized(() => this.saveAccess("verify", { challengeId, code }));
  }

  /** Truyền hàm này vào ConnectionOptions.getToken. */
  readonly getToken = (): Promise<string> =>
    this.serialized(async () => {
      if (this.#access && this.#access.refreshAt > this.now()) {
        return this.#access.token;
      }
      this.#access = undefined;
      if (this.#guest) throw new IdentityError(401, "GUEST_EXPIRED");
      return this.saveAccess("refresh", {});
    });

  async logout(): Promise<void> {
    await this.serialized(async () => {
      this.#access = undefined;
      this.#account = undefined;
      if (!this.#guest) {
        await this.post("logout", {});
        notifyAccountChange();
      }
    });
  }

  private async challenge(operation: string, username: string, password: string): Promise<IdentityChallenge> {
    const response = await this.post(operation, { username, password });
    const result = (await response.json()) as Partial<IdentityChallenge>;
    if (typeof result?.challengeId !== "string" || typeof result.expiresIn !== "number") {
      throw new IdentityError(502, "INVALID_IDENTITY_RESPONSE");
    }
    return { challengeId: result.challengeId, expiresIn: result.expiresIn };
  }

  private async saveAccess(operation: string, data: Record<string, string>): Promise<string> {
    const response = await this.post(operation, data);
    const result = (await response.json()) as { accessToken?: unknown; accessExpiresAtMs?: unknown; account?: unknown };
    if (
      typeof result?.accessToken !== "string" ||
      !result.accessToken ||
      typeof result.accessExpiresAtMs !== "number"
    ) {
      throw new IdentityError(502, "INVALID_IDENTITY_RESPONSE");
    }
    const now = this.now();
    const serverDate = Date.parse(response.headers.get("Date") ?? "");
    const ttl = result.accessExpiresAtMs - (Number.isFinite(serverDate) ? serverDate : now);
    const account = result.account === undefined ? undefined : readAccount(result.account);
    if (operation === "refresh" && this.#account && this.#account.userId !== account?.userId)
      throw new IdentityError(401, "IDENTITY_CHANGED");
    this.#account = account;
    this.#guest = operation === "guest";
    this.#access = { token: result.accessToken, refreshAt: now + ttl - REFRESH_EARLY_MS };
    return this.#access.token;
  }

  private async post(operation: string, data: Record<string, string>): Promise<Response> {
    const result = await this.http(`/identity/${operation}`, {
      method: "POST",
      credentials: operation === "guest" ? "omit" : "same-origin",
      cache: "no-store",
      redirect: "error",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify(data),
    });
    if (!result.ok) {
      const body = (await result.json().catch(() => null)) as { error?: unknown } | null;
      throw new IdentityError(result.status, typeof body?.error === "string" ? body.error : "IDENTITY_UNAVAILABLE");
    }
    return result;
  }

  private serialized<T>(fn: () => Promise<T>): Promise<T> {
    const locks = (globalThis.navigator as { locks?: SessionLocks } | undefined)?.locks;
    if (locks) {
      return locks.request(SESSION_LOCK, fn);
    }
    const result = sessionTail.then(fn);
    sessionTail = result.catch(() => undefined);
    return result;
  }
}
