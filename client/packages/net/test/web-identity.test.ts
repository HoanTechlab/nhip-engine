import { describe, expect, it, vi } from "vitest";
import { IdentityError, WebIdentity } from "../src/index.js";

const NOW = 1_800_000_000_000;

function grant(accessToken: string, now: number): Response {
  return Response.json({ accessToken, accessExpiresAtMs: now + 300_000 });
}

describe("Web Identity", () => {
  it("không chuyển hướng sang trang lạ và không gửi mật khẩu khi bắt đầu đăng nhập OAuth", async () => {
    const http = vi
      .fn<typeof fetch>()
      .mockImplementationOnce(async () =>
        Response.json({ url: "https://accounts.google.com/o/oauth2/v2/auth?state=test" }),
      )
      .mockImplementationOnce(async () => Response.json({ url: "https://www.facebook.com.example.invalid/" }));
    const auth = new WebIdentity(http);
    expect(await auth.startOAuth("google")).toContain("https://accounts.google.com/");
    expect(http.mock.calls[0]?.[1]?.body).toBe(JSON.stringify({ provider: "google", action: "login" }));
    await expect(auth.startOAuth("facebook")).rejects.toMatchObject({ code: "INVALID_IDENTITY_RESPONSE" });
  });

  it("lần đầu chỉ xác nhận tạo hồ sơ, không yêu cầu tên đăng nhập và mật khẩu thủ công", async () => {
    const account = { userId: "7", nickname: "Lúa", username: "mh_7" };
    const http = vi
      .fn<typeof fetch>()
      .mockImplementationOnce(async () => Response.json({ provider: "facebook", linked: false }))
      .mockImplementationOnce(async () =>
        Response.json({ account, accessToken: "jwt", accessExpiresAtMs: NOW + 300000 }),
      );
    const auth = new WebIdentity(http, () => NOW);
    expect(await auth.finishOAuth()).toEqual({ kind: "new", provider: "facebook" });
    expect(auth.account).toBeUndefined();
    expect(await auth.finishOAuth("Lúa")).toEqual({ kind: "login", account });
    expect(http.mock.calls[1]?.[1]?.body).toBe(JSON.stringify({ action: "create", nickname: "Lúa" }));
    expect(await auth.getToken()).toBe("jwt");
  });

  it("dùng cùng mã tài khoản khi đăng nhập, kiểm tra phiên và làm mới", async () => {
    let now = NOW;
    const account = { userId: "137", username: "mai.tran", nickname: "Mai" };
    const http = vi
      .fn<typeof fetch>()
      .mockImplementationOnce(async () =>
        Response.json({ account, accessToken: "login", accessExpiresAtMs: now + 300_000 }),
      )
      .mockImplementationOnce(async () => Response.json({ signedIn: true, account }))
      .mockImplementationOnce(async () =>
        Response.json({ account, accessToken: "rotated", accessExpiresAtMs: now + 300_000 }),
      )
      .mockImplementationOnce(async () =>
        Response.json({
          account: { ...account, userId: "138" },
          accessToken: "other",
          accessExpiresAtMs: now + 300_000,
        }),
      );
    const auth = new WebIdentity(http, () => now);
    expect(await auth.signInWithPassword("register", "mai.tran", "password-for-test", "Mai")).toEqual(account);
    expect(await auth.sessionProfile()).toEqual(account);
    expect(await auth.getToken()).toBe("login");
    expect(auth.needsRefresh).toBe(false);
    now += 280_000;
    expect(auth.needsRefresh).toBe(true);
    expect(await auth.getToken()).toBe("rotated");
    now += 280_000;
    await expect(auth.getToken()).rejects.toMatchObject({ code: "IDENTITY_CHANGED" });
    expect(auth.account).toEqual(account);
    expect(http.mock.calls.map(([url]) => url)).toEqual([
      "/identity/account/register",
      "/identity/account/session",
      "/identity/refresh",
      "/identity/refresh",
    ]);
  });

  it("chỉ gửi thông tin đăng nhập cần thiết và xóa hồ sơ khi đăng xuất", async () => {
    const account = { userId: "12", username: "linh", nickname: "Linh" };
    const http = vi
      .fn<typeof fetch>()
      .mockImplementationOnce(async () =>
        Response.json({ account, accessToken: "login", accessExpiresAtMs: NOW + 300_000 }),
      )
      .mockImplementationOnce(async () => new Response(null, { status: 204 }))
      .mockImplementationOnce(async () => Response.json({ signedIn: false }));
    const auth = new WebIdentity(http, () => NOW);
    expect(await auth.signInWithPassword("login", "linh", "password-for-test", "Bỏ qua")).toEqual(account);
    expect(http.mock.calls[0]?.[1]?.body).toBe(JSON.stringify({ username: "linh", password: "password-for-test" }));
    await auth.logout();
    expect(auth.account).toBeUndefined();
    expect(await auth.sessionProfile()).toBeUndefined();
  });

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
