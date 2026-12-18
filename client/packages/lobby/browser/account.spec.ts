import { randomUUID } from "node:crypto";
import { expect, test } from "@playwright/test";

const origin = process.env.BZN_LOBBY_QA_ORIGIN;
// Chỉ tạo tài khoản trên cụm cục bộ dùng một lần.
if (origin) {
  const base = new URL(origin);
  if (base.origin !== origin || base.hostname !== "127.0.0.1" || base.protocol !== "https:")
    throw new Error("Cần máy chủ HTTPS thử nghiệm tại 127.0.0.1");
  test.use({ ignoreHTTPSErrors: true });
  test("tài khoản chung từ sảnh đến phòng riêng, đăng xuất liên thẻ và trở lại bằng điện thoại", async ({
    page,
    context,
  }) => {
    test.setTimeout(90_000);
    const username = `qa_${randomUUID().slice(0, 8)}`;
    const secret = randomUUID();
    const headers = { Origin: origin };
    const session = async () => {
      const response = await context.request.post(`${origin}/identity/account/session`, { headers, data: {} });
      expect(response.status()).toBe(200);
      return response.json();
    };
    const errors: string[] = [];
    page.on("pageerror", (e) => errors.push(e.name));
    await page.goto(base.href);
    expect(await session()).toEqual({ signedIn: false });
    await page.locator("#register").click();
    await expect(page.locator("#username")).toBeFocused();
    await page.locator("#username").fill(username);
    await page.locator("#nickname").fill("Mây Sớm");
    await page.locator("#password").fill(secret);
    await page.locator("#confirm").fill("mật khẩu không khớp");
    await page.locator("#submit").click();
    await expect(page.locator("#error")).toContainText("chưa khớp");
    await page.locator("#confirm").fill(secret);
    await page.locator("#submit").click();
    await expect(page.locator("#profile")).toBeVisible();
    const profile = await session();
    expect(profile).toMatchObject({ signedIn: true, account: { username, nickname: "Mây Sớm" } });
    expect(profile.account.userId).toMatch(/^[1-9]\d*$/);
    const cookie = (await context.cookies()).find((c) => c.name === "bzn_refresh");
    expect(cookie).toMatchObject({ httpOnly: true, secure: true, sameSite: "Strict", path: "/identity" });
    await page.reload();
    await expect(page.locator("#display")).toHaveText("Mây Sớm");
    const game = await context.newPage();
    await game.clock.install();
    await game.addInitScript(() => {
      sessionStorage.setItem("spy-owner", "999999999");
      sessionStorage.setItem("spy-name", "Tài khoản cũ");
      sessionStorage.setItem("spy-room", "6100");
    });
    await game.goto(new URL("/gian-diep/", base).href);
    await expect(game.locator("#online")).toHaveClass("ok", { timeout: 15_000 });
    await expect(game.locator("#nickname")).toHaveValue("Mây Sớm");
    expect(await game.evaluate(() => sessionStorage.getItem("spy-owner"))).toBe(profile.account.userId);
    expect(await game.evaluate(() => sessionStorage.getItem("spy-room"))).toBeNull();
    await game.locator("#create").click();
    await game.locator("#private").check();
    await game.locator("#confirm-create").click();
    await expect(game.locator(".privacy")).toHaveText("Riêng tư");
    // Đưa đồng hồ trình duyệt đến hạn làm mới, không phải đợi hết 5 phút.
    const refresh = game.waitForResponse((r) => r.url() === `${origin}/identity/refresh`);
    await game.clock.fastForward(280_000);
    expect((await refresh).status()).toBe(200);
    expect(await session()).toEqual(profile);
    await expect(game.locator("#online")).toHaveClass("ok");
    await game.getByRole("button", { name: "Rời phòng", exact: true }).click();
    await expect(game.locator("#home")).toBeVisible();
    expect(await session()).toEqual(profile);
    await page.bringToFront();
    await page.locator("#profile").click();
    await page.locator("#manage").click();
    await page.locator("#rename").click();
    await page.locator("#task-name").fill("Mây Chiều");
    await page.locator("#task-confirm").click();
    await expect(game.locator("#nickname")).toHaveValue("Mây Chiều");
    await page.locator("#settings .dismiss").click();
    await page.locator("#profile").click();
    await page.locator("#logout").click();
    await expect(page.locator("#login")).toBeVisible();
    await expect(game).toHaveURL(base.href);
    await game.close();
    expect(await session()).toEqual({ signedIn: false });
    await page.setViewportSize({ width: 360, height: 740 });
    await page.locator("#register").click();
    await page.locator("#username").fill(username);
    await page.locator("#password").fill(secret);
    await page.locator("#confirm").fill(secret);
    await page.locator("#submit").click();
    await expect(page.locator("#error")).toContainText("đã có người dùng");
    await page.locator("#switch").click();
    await page.locator("#username").fill(username.toUpperCase());
    await page.locator("#password").fill(randomUUID());
    await page.locator("#submit").click();
    await expect(page.locator("#error")).toContainText("chưa đúng");
    await page.locator("#password").fill(secret);
    await page.locator("#submit").click();
    await expect(page.locator("#display")).toHaveText("Mây Chiều");
    expect(await session()).toEqual({ ...profile, account: { ...profile.account, nickname: "Mây Chiều" } });
    expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true);
    await page.locator("#profile").click();
    await page.locator("#logout").click();
    await expect(page.locator("#login")).toBeVisible();
    await page.getByRole("link", { name: /Vào sảnh/ }).click();
    await expect(page.locator("#online")).toHaveClass("ok", { timeout: 15_000 });
    await expect(page.locator("#nickname")).toHaveValue("Bí Ẩn");
    expect(await page.evaluate(() => sessionStorage.getItem("spy-owner"))).toBe("guest");
    await page.locator("#back-lobby").click();
    await expect(page).toHaveURL(base.href);
    expect(errors).toEqual([]);
  });
}
