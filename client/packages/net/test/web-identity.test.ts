import { describe, expect, it, vi } from "vitest";
import { IdentityError, WebIdentity } from "../src/index.js";

const NOW = 1_800_000_000_000;

function grant(accessToken: string, now: number): Response {
  return Response.json({ accessToken, accessExpiresAtMs: now + 300_000 });
}

describe("Web Identity", () => {
  it("phiên khách không dùng cookie và không tự nhận tài khoản khác sau khi hết hạn", async () => {
    let now = NOW;
    const http = vi.fn<typeof fetch>().mockImplementationOnce(async () => grant("guest", now));
    const auth = new WebIdentity(http, () => now);
    await auth.guest();
    expect(await auth.getToken()).toBe("guest");
    expect(http).toHaveBeenCalledWith("/identity/guest", expect.objectContaining({ credentials: "omit" }));
    now += 300_000;
    await expect(auth.getToken()).rejects.toMatchObject({ code: "GUEST_EXPIRED" });
    await auth.logout();
    expect(http).toHaveBeenCalledTimes(1);
  });

  it("giữ JWT trong bộ nhớ và ghép lần làm mới song song thành một lần", async () => {
    let now = NOW;
    const http = vi
      .fn<typeof fetch>()
      .mockImplementationOnce(async () => Response.json({ challengeId: "c1", expiresIn: 300 }, { status: 202 }))
      .mockImplementationOnce(async () => grant("jwt-1", now))
      .mockImplementationOnce(async () => grant("jwt-2", now));
    const auth = new WebIdentity(http, () => now);
    const challenge = await auth.login("player", "password-for-test");
    expect(challenge).toEqual({ challengeId: "c1", expiresIn: 300 });
    await auth.verify(challenge.challengeId, "123456");
    expect(await auth.getToken()).toBe("jwt-1");
    now += 280_000;
    expect(await Promise.all([auth.getToken(), auth.getToken()])).toEqual(["jwt-2", "jwt-2"]);
    expect(http.mock.calls.map(([url]) => url)).toEqual(["/identity/login", "/identity/verify", "/identity/refresh"]);
    expect(http.mock.calls[2]?.[1]).toMatchObject({ body: "{}", credentials: "same-origin", cache: "no-store" });
  });

  it("xoá JWT sau đăng xuất và truyền lỗi phiên đã bị thu hồi", async () => {
    const http = vi
      .fn<typeof fetch>()
      .mockImplementationOnce(async () => grant("jwt-1", NOW))
      .mockImplementationOnce(async () => new Response(null, { status: 204 }))
      .mockImplementationOnce(async () => Response.json({ error: "INVALID_REFRESH" }, { status: 401 }));
    const auth = new WebIdentity(http, () => NOW);
    expect(await auth.getToken()).toBe("jwt-1");
    await auth.logout();
    await expect(auth.getToken()).rejects.toBeInstanceOf(IdentityError);
    expect(http.mock.calls.map(([url]) => url)).toEqual(["/identity/refresh", "/identity/logout", "/identity/refresh"]);
  });
});
