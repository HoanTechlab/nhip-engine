import { expect, test } from "@playwright/test";
import { Harness, serveDist } from "./support.js";

test("sảnh mẫu dùng chung ví, giữ tiền, trò chuyện và chơi ba phòng và cập nhật hũ thật", async ({ page, context }) => {
  test.setTimeout(240_000);
  const h = await Harness.start("round");
  let web: Awaited<ReturnType<typeof serveDist>> | undefined;
  try {
    web = await serveDist(h);
    const url = `${web.origin}/lobby.html`;
    await page.goto(url);
    await expect(page).toHaveTitle("Sảnh thử · Nhip Engine");
    await expect(page.locator(".brand")).toHaveText("Nhip Engine");
    await expect(page.locator("#VIN strong")).toHaveText("1.000");
    await expect(page.locator("#XU strong")).toHaveText("80");
    const other = await context.newPage();
    await other.setViewportSize({ width: 375, height: 680 });
    await other.goto(url);
    await expect(other.locator("#VIN strong")).toHaveText("1.000");
    await expect(other.locator("#online")).toContainText("1 người");
    await page.locator("#catalog button").first().click();
    await page.locator("#catalog button").nth(1).click();
    await expect(page.locator("#open article")).toHaveCount(2);
    await page.getByRole("button", { name: "Giữ ghế 1" }).click();
    await page.getByRole("button", { name: "Xác nhận ghế 1" }).click();
    await expect(page.getByRole("button", { name: "Giữ ghế 2" })).toBeDisabled();
    await page.getByRole("button", { name: "Trả ghế 1" }).click();
    await expect(page.getByRole("button", { name: "Giữ ghế 2" })).toBeEnabled();
    await page.getByRole("button", { name: "Tăng 1" }).click();
    await expect(page.locator("#open article").last().locator(".action p")).toHaveText("1");
    await page.getByRole("button", { name: "Chơi 10 VIN" }).click();
    for (const tab of [page, other]) {
      await expect(tab.locator("#VIN strong")).toHaveText("990");
      await expect(tab.locator("#VIN p")).toContainText("10");
      await expect(tab.locator("#XU strong")).toHaveText("80");
    }
    await other.locator("#catalog button").first().click();
    await expect(other.locator("#open article")).toHaveCount(1);
    const box = page.locator("#open article").first();
    await box.getByPlaceholder("Nhắn trong phòng").fill("<em>Xin chào</em>");
    await box.getByRole("button", { name: "Gửi" }).click();
    await expect(other.locator("#open .messages")).toContainText("#21 · <em>Xin chào</em>");
    await expect(other.locator(".messages em")).toHaveCount(0);
    // Mở lại phòng từ đầu, chỉ lịch sử mới có thể mang tin này trở lại.
    await other.getByRole("button", { name: "Rời phòng" }).click();
    await expect(other.locator("#open article")).toHaveCount(0);
    await other.locator("#catalog button").first().click();
    await expect(other.locator("#open .messages p")).toHaveCount(1);
    await expect(other.locator("#open .messages p")).toContainText("#21 · <em>Xin chào</em>");
    await expect(page.locator("#open article").last().locator(".messages")).toBeEmpty();
    await box.locator("details summary").click();
    await box.getByPlaceholder("Lý do xử lý").fill("Thử thu hồi");
    await box.getByRole("button", { name: "Thu hồi" }).click();
    await expect(other.locator("#open .messages")).toBeEmpty();
    await box.getByRole("button", { name: "Rời phòng" }).click();
    await expect(page.locator("#open article")).toHaveCount(1);
    await expect(async () => {
      await page.getByPlaceholder("Nhắn ở sảnh").fill("Chào sảnh");
      await page.getByRole("button", { name: "Gửi ở sảnh" }).click();
      await expect(other.locator("#lobby-chat .messages")).toContainText("Chào sảnh", { timeout: 1000 });
    }).toPass({ timeout: 8000 });
    await expect(other.locator("#open .messages")).toBeEmpty();
    await other.reload();
    await expect(other.locator("#lobby-chat .messages")).toContainText("Chào sảnh");
    await other.locator("#catalog button").first().click();
    await expect(other.locator("#open details summary")).toBeVisible();
    await expect(other.locator("#open .messages")).toBeEmpty();
    await other.locator("#lang").click();
    await expect(other.locator("h1")).toHaveText("Game lobby");
    expect(await other.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true);
    expect(await h.roundLedger()).toMatchObject({ intents: 1, confirmed: 1, holds: 1, held: 10, errors: 0 });
    await expect(page.locator("#jackpots")).toContainText("Hũ Tức thời · 0 VIN");
    await page.locator("#catalog button").nth(2).click();
    await expect(page.locator("#open article")).toHaveCount(2);
    await page.getByRole("button", { name: "Chơi 10 VIN" }).click();
    await expect(page.locator("#open article").last().locator(".action p")).toHaveText("+2 VIN");
    await page.locator("#history summary").click();
    await expect(page.locator("#history code").first()).toHaveText(/^[0-9a-f-]{36}$/);
    const posted = await page.locator("#history code").first().textContent();
    if (!posted) throw new Error("Thiếu mã giao dịch");
    await page.locator("#history input").fill(posted);
    await page.locator("#history form button").click();
    await expect(page.locator("#history code")).toHaveCount(1);
    await page.locator("#history summary").click();
    for (const tab of [page, other]) {
      await expect(tab.locator("#VIN strong")).toHaveText("982");
      await expect(tab.locator("#XU strong")).toHaveText("80");
      await expect(tab.locator("#jackpots")).toContainText("1 VIN");
    }
    await other.close();
    await page.close();
  } finally {
    web?.server.close();
    await h.stop();
  }
});

test("hai người chơi một ván kín và nhận đúng số tiền trên hai trình duyệt", async ({ page, context }) => {
  test.setTimeout(180000);
  const h = await Harness.start("round");
  const servers: Awaited<ReturnType<typeof serveDist>>[] = [];
  try {
    const p = await context.newPage();
    await p.setViewportSize({ width: 375, height: 680 });
    for (const [index, tab] of [page, p].entries()) {
      const web = await serveDist(h, index === 0 ? 21 : 22);
      servers.push(web);
      await tab.goto(`${web.origin}/lobby.html`);
      await tab.locator("#quick button").filter({ hasText: "Đấu trí" }).click();
      await expect(tab.locator("#open .phase")).toContainText(`Đang giữ ghế ${index + 1}`);
      await expect(tab.locator("#VIN strong")).toHaveText("1.000");
      await tab.getByRole("button", { name: "Xác nhận 20 VIN" }).click();
      await expect(tab.locator("#VIN strong")).toHaveText("980");
    }
    await page.getByRole("button", { name: "Giấy", exact: true }).click();
    await expect(page.locator(".duel strong")).toHaveText("Bạn chọn Giấy");
    await expect(p.locator(".duel strong")).toBeEmpty();
    await p.getByRole("button", { name: "Đá", exact: true }).click();
    await expect(page.locator(".duel strong")).toHaveText("Đã hoàn về ví 29 VIN", { timeout: 15000 });
    await expect(p.locator(".duel strong")).toHaveText("Đã hoàn về ví 10 VIN", { timeout: 15000 });
    await expect(page.locator("#VIN strong")).toHaveText("1.009");
    await expect(p.locator("#VIN strong")).toHaveText("990");
    expect(await p.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true);
    await p.close();
  } finally {
    for (const web of servers) web.server.close();
    await h.stop();
  }
});

test("hai mã đổi nhãn từ máy chủ, giữ đúng ví qua đổi trò và đăng nhập lại", async ({ page }) => {
  test.setTimeout(240_000);
  const previous = process.env.BZN_CURRENCY_DISPLAY;
  let h: Harness;
  try {
    process.env.BZN_CURRENCY_DISPLAY = "2|Ngọc|Gems|N|💎;1|Vàng|Gold|G|🪙";
    h = await Harness.start("round");
  } finally {
    if (previous === undefined) delete process.env.BZN_CURRENCY_DISPLAY;
    else process.env.BZN_CURRENCY_DISPLAY = previous;
  }
  let web: Awaited<ReturnType<typeof serveDist>> | undefined;
  try {
    web = await serveDist(h);
    await page.setViewportSize({ width: 375, height: 740 });
    await page.goto(`${web.origin}/lobby.html`);
    await expect(page.locator("#VIN small")).toContainText("🪙 Vàng (G)");
    await expect(page.locator("#XU small")).toContainText("💎 Ngọc (N)");
    await expect(page.locator("#quick")).toContainText("10 G");
    await page.locator("#catalog button").first().click();
    await page.getByRole("button", { name: "Chơi 10 G" }).click();
    await expect(page.locator("#VIN strong")).toHaveText("990");
    await expect(page.locator("#VIN p")).toContainText("10");
    await page.reload();
    await expect(page.locator("#VIN small")).toContainText("Vàng");
    await expect(page.locator("#VIN p")).toContainText("10");
    await page.locator("#lang").click();
    await expect(page.locator("#VIN small")).toContainText("Gold (G)");
    await expect(page.locator("#XU small")).toContainText("Gems (N)");
    await page.locator("#catalog button").nth(2).click();
    await page.getByRole("button", { name: "Play 10 G" }).last().click();
    await expect(page.locator("#VIN strong")).toHaveText("982");
    await expect(page.locator("#XU strong")).toHaveText("80");
    await expect(page.locator("#jackpots")).toContainText("1 G");
    await page.locator("#history summary").click();
    await expect(page.locator("#history strong").first()).toContainText(" G");
    await page.locator("#history select").selectOption("2");
    await expect(page.locator("#history strong")).toHaveText("+80 N");
    await expect(page.locator("#history option").last()).toContainText("Gems (N)");
    expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true);
    expect(await h.roundLedger()).toMatchObject({ holds: 1, held: 10, errors: 0 });
  } finally {
    web?.server.close();
    await h.stop();
  }
});
