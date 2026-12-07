import { generateKeyPairSync, sign } from "node:crypto";
import { describe, expect, it } from "vitest";
import { type ConfigPublicKey, loadAppConfig, verifyAppConfig } from "../src/index.js";

const { privateKey, publicKey } = generateKeyPairSync("ec", { namedCurve: "prime256v1" });
const keys = new Map([["config-1", publicKey.export({ format: "jwk" }) as ConfigPublicKey]]);
const now = 1_800_000_000_000;
const payload = {
  audience: "bzn-test",
  version: 7,
  expiresAtMs: now + 60_000,
  gatewayUrls: ["wss://cell-a.example.test/ws", "ws://127.0.0.1:18082/ws"],
  games: [{ id: "round-demo", name: "Phòng mẫu" }],
};

function segment(value: object): string {
  return Buffer.from(JSON.stringify(value)).toString("base64url");
}

function config(data = payload): string {
  const head = segment({ alg: "ES256", typ: "bzn-config+jws", kid: "config-1" });
  const input = `${head}.${segment(data)}`;
  return `${input}.${sign("sha256", Buffer.from(input), { key: privateKey, dsaEncoding: "ieee-p1363" }).toString(
    "base64url",
  )}`;
}

describe("cấu hình có chữ ký", () => {
  const trust = { keys, audience: payload.audience, now: () => now };

  it("đọc đúng phiên bản cấu hình, điểm vào và danh mục", async () => {
    const fetched = await loadAppConfig("/config.jws", trust, async () => new Response(config()));
    expect(fetched).toMatchObject({
      version: payload.version,
      gatewayUrls: payload.gatewayUrls,
      games: payload.games,
    });
  });

  it("từ chối payload bị sửa, khoá lạ và chữ ký sai", async () => {
    const [head, body, signature] = config().split(".");
    const fake = `${head}.${segment({ ...payload, version: 8 })}.${signature}`;
    await expect(verifyAppConfig(fake, trust)).rejects.toMatchObject({ code: "INVALID_SIGNATURE" });
    await expect(verifyAppConfig(config(), { ...trust, keys: new Map() })).rejects.toMatchObject({
      code: "INVALID_SIGNATURE",
    });
    await expect(
      verifyAppConfig(`${head}.${body}.${Buffer.alloc(64).toString("base64url")}`, trust),
    ).rejects.toMatchObject({ code: "INVALID_SIGNATURE" });
  });

  it("từ chối cấu hình hết hạn, sai môi trường và gateway HTTP ngoài loopback", async () => {
    for (const data of [
      { ...payload, expiresAtMs: now },
      { ...payload, audience: "other" },
      { ...payload, gatewayUrls: ["ws://cell-a.example.test/ws"] },
    ]) {
      await expect(verifyAppConfig(config(data), trust)).rejects.toMatchObject({ code: "INVALID_CONFIG" });
    }
  });

  it("trả lỗi rõ ràng khi cấu hình không tải được", async () => {
    await expect(
      loadAppConfig("/config.jws", trust, async () => {
        throw new Error("offline");
      }),
    ).rejects.toMatchObject({ code: "UNAVAILABLE" });
  });
});
