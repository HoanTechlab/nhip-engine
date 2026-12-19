export interface IdentityChallenge {
  challengeId: string;
  expiresIn: number;
}

export interface PlayerAccount {
  userId: string;
  username: string;
  nickname: string;
}

export type LoginProvider = "google" | "facebook";
export type OAuthResult =
  | { kind: "new" | "linked"; provider: LoginProvider }
  | { kind: "login"; account: PlayerAccount };
export interface AccountStatus {
  hasPassword: boolean;
  hasRecovery: boolean;
  canSetPassword: boolean;
  linked: LoginProvider[];
  sessions: number;
}
export interface NotificationOptions {
  sound: boolean;
  vibration: boolean;
  quiet: boolean;
}
export interface PlayerNotice {
  id: string;
  kind: string;
  at: number;
  room: string;
  read: boolean;
  expired: boolean;
}
export interface InboxPage {
  unread: number;
  more: boolean;
  items: PlayerNotice[];
  options: NotificationOptions;
}
export type InboxRequest =
  | { action: "list"; before?: string }
  | { action: "read" | "readAll"; id: string }
  | { action: "set"; name: keyof NotificationOptions; value: string };
export type AlertRequest = { action: "claim"; id: string } | { action: "turn"; key: string };
export interface AlertResult {
  claimed: boolean;
  options: NotificationOptions;
}
interface AccessResponse {
  accessToken?: unknown;
  accessExpiresAtMs?: unknown;
  account?: unknown;
}
function readProviders(data: unknown): LoginProvider[] {
  if (!Array.isArray(data) || !data.every((value) => value === "google" || value === "facebook"))
    throw new IdentityError(502, "INVALID_IDENTITY_RESPONSE");
  return data;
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

  pushSubscription(
    owner: string,
    request:
      | { action: "device" | "unsubscribe" }
      | { action: "subscribe"; endpoint: string; auth: string; p256dh: string },
  ) {
    return this.serialized(async () => {
      const response = await this.post("account/notifications", { ...request, platform: "web", owner });
      const data = (await response.json()) as { key: string; enabled: boolean };
      if (
        typeof data?.key !== "string" ||
        (data.key !== "" && !/^[a-zA-Z0-9_-]{87}$/.test(data.key)) ||
        typeof data.enabled !== "boolean"
      )
        throw new IdentityError(502, "INVALID_IDENTITY_RESPONSE");
      return data;
    });
  }

  notifications(owner: string, request: InboxRequest): Promise<InboxPage>;
  notifications(owner: string, request: AlertRequest): Promise<AlertResult>;
  notifications(owner: string, request: InboxRequest | AlertRequest): Promise<InboxPage | AlertResult> {
    return this.serialized(async () => {
      const response = await this.post("account/notifications", { ...request, owner });
      const data = (await response.json()) as InboxPage & AlertResult;
      const options = data?.options;
      const invalid = () => new IdentityError(502, "INVALID_IDENTITY_RESPONSE");
      if (
        typeof options?.quiet !== "boolean" ||
        typeof options.sound !== "boolean" ||
        typeof options.vibration !== "boolean"
      )
        throw invalid();
      if (request.action === "claim" || request.action === "turn") {
        if (typeof data.claimed !== "boolean") throw invalid();
      } else if (
        !Number.isSafeInteger(data.unread) ||
        data.unread < 0 ||
        typeof data.more !== "boolean" ||
        !Array.isArray(data.items) ||
        !data.items.every(
          (item) =>
            typeof item?.id === "string" &&
            /^[1-9][0-9]{0,18}$/.test(item.id) &&
            typeof item.kind === "string" &&
            typeof item.room === "string" &&
            Number.isSafeInteger(item.at) &&
            typeof item.read === "boolean" &&
            typeof item.expired === "boolean",
        )
      )
        throw invalid();
      return data;
    });
  }

  async providers(): Promise<LoginProvider[]> {
    const response = await this.post("account/providers", {});
    return readProviders(((await response.json()) as { providers?: unknown }).providers);
  }

  startOAuth(provider: LoginProvider, currentPassword?: string): Promise<string> {
    return this.serialized(async () => {
      const fields: Record<string, string> = { provider, action: currentPassword === undefined ? "login" : "link" };
      if (currentPassword !== undefined) fields.currentPassword = currentPassword;
      const response = await this.post("account/oauth/start", fields);
      const { url } = (await response.json()) as { url?: string };
      const target = typeof url === "string" ? new URL(url) : undefined;
      const expected = provider === "google" ? "https://accounts.google.com" : "https://www.facebook.com";
      if (!target || target.origin !== expected || target.username || target.password)
        throw new IdentityError(502, "INVALID_IDENTITY_RESPONSE");
      return target.href;
    });
  }

  finishOAuth(nickname?: string): Promise<OAuthResult> {
    return this.serialized(async () => {
      const response = await this.post(
        "account/oauth/finish",
        nickname === undefined ? {} : { action: "create", nickname },
      );
      const data = (await response.json()) as AccessResponse & { provider?: unknown; linked?: unknown };
      if (data.account !== undefined) {
        this.acceptGrant("oauth", response, data);
        if (!this.#account) throw new IdentityError(502, "INVALID_IDENTITY_RESPONSE");
        notifyAccountChange();
        return { kind: "login", account: this.#account };
      }
      if ((data.provider !== "google" && data.provider !== "facebook") || typeof data.linked !== "boolean")
        throw new IdentityError(502, "INVALID_IDENTITY_RESPONSE");
      return { kind: data.linked ? "linked" : "new", provider: data.provider };
    });
  }

  cancelOAuth(): Promise<void> {
    return this.serialized(async () => {
      await this.post("account/oauth/cancel", {});
    });
  }

  accountStatus(): Promise<AccountStatus> {
    return this.serialized(async () => {
      const response = await this.post("account/status", {});
      const data = (await response.json()) as AccountStatus;
      if (
        typeof data.hasPassword !== "boolean" ||
        typeof data.hasRecovery !== "boolean" ||
        typeof data.canSetPassword !== "boolean" ||
        !Number.isSafeInteger(data.sessions) ||
        data.sessions < 1
      )
        throw new IdentityError(502, "INVALID_IDENTITY_RESPONSE");
      return { ...data, linked: readProviders(data.linked) };
    });
  }

  rename(nickname: string): Promise<PlayerAccount> {
    return this.serialized(async () => {
      const response = await this.post("account/nickname", { nickname });
      const person = readAccount(((await response.json()) as { account?: unknown }).account);
      this.#account = person;
      notifyAccountChange();
      return person;
    });
  }

  changePassword(currentPassword: string, password: string): Promise<PlayerAccount> {
    return this.serialized(async () => {
      await this.saveAccess("account/password", { currentPassword, password });
      if (!this.#account) throw new IdentityError(502, "INVALID_IDENTITY_RESPONSE");
      notifyAccountChange();
      return this.#account;
    });
  }

  newRecoveryCode(currentPassword: string): Promise<string> {
    return this.serialized(async () => {
      const response = await this.post("account/recovery", { currentPassword });
      const data = (await response.json()) as { recoveryCode?: string };
      if (typeof data.recoveryCode !== "string" || !/^[A-F0-9]{4}(-[A-F0-9]{4}){7}$/.test(data.recoveryCode))
        throw new IdentityError(502, "INVALID_IDENTITY_RESPONSE");
      return data.recoveryCode;
    });
  }

  resetPassword(username: string, recoveryCode: string, password: string): Promise<void> {
    return this.serialized(async () => {
      await this.post("account/reset", { username, recoveryCode, password });
      notifyAccountChange();
    });
  }

  unlink(provider: LoginProvider, currentPassword: string): Promise<void> {
    return this.serialized(async () => {
      await this.post("account/unlink", { provider, currentPassword });
    });
  }

  logoutOthers(): Promise<void> {
    return this.serialized(async () => {
      await this.post("account/logout-others", {});
    });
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
    return this.acceptGrant(operation, response, (await response.json()) as AccessResponse);
  }

  private acceptGrant(operation: string, response: Response, result: AccessResponse): string {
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
