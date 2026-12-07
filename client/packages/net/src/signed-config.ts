export interface CatalogGame {
  readonly id: string;
  readonly name: string;
}

export interface AppConfig {
  readonly version: number;
  readonly expiresAtMs: number;
  readonly gatewayUrls: readonly string[];
  readonly games: readonly CatalogGame[];
}

export interface ConfigPublicKey {
  readonly kty: "EC";
  readonly crv: "P-256";
  readonly x: string;
  readonly y: string;
}

export interface ConfigTrust {
  /** Khoá của ứng dụng, được đóng gói hoặc cấp qua cấu hình tin cậy riêng. */
  keys: ReadonlyMap<string, ConfigPublicKey>;
  audience: string;
  now?: () => number;
}

export class AppConfigError extends Error {
  constructor(readonly code: "UNAVAILABLE" | "INVALID_FORMAT" | "INVALID_SIGNATURE" | "INVALID_CONFIG") {
    super(code);
    this.name = "AppConfigError";
  }
}

const MAX_JWS_CHARS = 64 * 1024;
const SIGNATURE_TYPE = "bzn-config+jws";

function base64Bytes(text: string): Uint8Array<ArrayBuffer> {
  if (!/^[A-Za-z0-9_-]+$/.test(text)) throw new AppConfigError("INVALID_FORMAT");
  try {
    return Uint8Array.from(atob(text.replaceAll("-", "+").replaceAll("_", "/")), (ch) => ch.charCodeAt(0));
  } catch {
    throw new AppConfigError("INVALID_FORMAT");
  }
}

function readObject(encoded: string): Record<string, unknown> {
  try {
    const value: unknown = JSON.parse(new TextDecoder("utf-8", { fatal: true }).decode(base64Bytes(encoded)));
    if (value && typeof value === "object" && !Array.isArray(value)) return value as Record<string, unknown>;
  } catch {
    // Nội dung từ mạng phải có định dạng JSON hợp lệ.
  }
  throw new AppConfigError("INVALID_FORMAT");
}

function gatewayUrl(value: unknown): string {
  if (typeof value !== "string") throw new AppConfigError("INVALID_CONFIG");
  try {
    const url = new URL(value);
    const localHttp = url.protocol === "ws:" && ["127.0.0.1", "localhost", "[::1]"].includes(url.hostname);
    if (
      (url.protocol === "wss:" || localHttp) &&
      url.pathname === "/ws" &&
      !url.search &&
      !url.hash &&
      !url.username &&
      !url.password
    ) {
      return url.href;
    }
  } catch {
    // URL không hợp lệ.
  }
  throw new AppConfigError("INVALID_CONFIG");
}

function validatedConfig(data: Record<string, unknown>, trust: ConfigTrust): AppConfig {
  const { audience, version, expiresAtMs, gatewayUrls, games } = data;
  const now = (trust.now ?? Date.now)();
  if (
    audience !== trust.audience ||
    typeof version !== "number" ||
    !Number.isSafeInteger(version) ||
    version < 1 ||
    typeof expiresAtMs !== "number" ||
    !Number.isSafeInteger(expiresAtMs) ||
    expiresAtMs <= now ||
    !Array.isArray(gatewayUrls) ||
    gatewayUrls.length === 0 ||
    gatewayUrls.length > 16 ||
    !Array.isArray(games) ||
    games.length > 500
  ) {
    throw new AppConfigError("INVALID_CONFIG");
  }
  const seen = new Set<string>();
  const catalog = games.map((game: unknown): CatalogGame => {
    if (
      !game ||
      typeof game !== "object" ||
      !("id" in game) ||
      typeof game.id !== "string" ||
      !/^[a-z][a-z0-9-]{0,47}$/.test(game.id) ||
      seen.has(game.id) ||
      !("name" in game) ||
      typeof game.name !== "string" ||
      !game.name.trim() ||
      game.name.length > 120
    ) {
      throw new AppConfigError("INVALID_CONFIG");
    }
    seen.add(game.id);
    return { id: game.id, name: game.name };
  });
  return { version, expiresAtMs, gatewayUrls: [...new Set(gatewayUrls.map(gatewayUrl))], games: catalog };
}

/** Kiểm JWS ES256 trước khi dùng danh mục hoặc mở kết nối đến gateway trong cấu hình. */
export async function verifyAppConfig(jws: string, trust: ConfigTrust): Promise<AppConfig> {
  if (jws.length > MAX_JWS_CHARS) throw new AppConfigError("INVALID_FORMAT");
  const [head, payload, signature, ...extra] = jws.trim().split(".");
  if (!head || !payload || !signature || extra.length) throw new AppConfigError("INVALID_FORMAT");
  const header = readObject(head);
  if (
    header.alg !== "ES256" ||
    header.typ !== SIGNATURE_TYPE ||
    typeof header.kid !== "string" ||
    Object.keys(header).length !== 3
  ) {
    throw new AppConfigError("INVALID_FORMAT");
  }
  const key = trust.keys.get(header.kid);
  if (!key) throw new AppConfigError("INVALID_SIGNATURE");
  const proof = base64Bytes(signature);
  if (proof.length !== 64) throw new AppConfigError("INVALID_SIGNATURE");
  const publicKey = await crypto.subtle.importKey("jwk", key, { name: "ECDSA", namedCurve: "P-256" }, false, [
    "verify",
  ]);
  const valid = await crypto.subtle.verify(
    { name: "ECDSA", hash: "SHA-256" },
    publicKey,
    proof,
    new TextEncoder().encode(`${head}.${payload}`),
  );
  if (!valid) throw new AppConfigError("INVALID_SIGNATURE");
  return validatedConfig(readObject(payload), trust);
}

export async function loadAppConfig(
  location: string,
  trust: ConfigTrust,
  fetchConfig: typeof fetch = globalThis.fetch.bind(globalThis),
): Promise<AppConfig> {
  let jws: string;
  try {
    const response = await fetchConfig(location, {
      credentials: "omit",
      redirect: "error",
      signal: AbortSignal.timeout(5_000),
    });
    if (!response.ok) throw new AppConfigError("UNAVAILABLE");
    jws = await response.text();
  } catch {
    throw new AppConfigError("UNAVAILABLE");
  }
  return verifyAppConfig(jws, trust);
}
