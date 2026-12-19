// Chạy từ thư mục web-check, với DEMO trỏ tới tiến trình thử vừa mở.
import { chromium, expect, firefox, webkit } from "@playwright/test";

const root = process.env.DEMO;
if (!root || !/^http:\/\/127\.0\.0\.1:\d+\/$/.test(root)) throw new Error("Cần địa chỉ sảnh nội bộ");
const display = process.env.BZN_CURRENCY_DISPLAY?.trim();
const labels = new Map();
for (const row of display ? display.split(";") : ["1|VIN|VIN|VIN|", "2|XU|XU|XU|"]) {
  const [id, name, , symbol, icon] = row.split("|").map((field) => field.trim().normalize("NFC"));
  labels.set(id, { symbol, text: (icon ? icon + " " : "") + name + (name === symbol ? "" : " (" + symbol + ")") });
}
const unit = labels.get("1").symbol;
const browser = await ({ chromium, firefox, webkit })[process.env.ENGINE || "chromium"].launch();
try {
  const page = await browser.newPage({ viewport: { width: 1440, height: 980 } });
  page.setDefaultTimeout(12000);
  page.on("pageerror", (e) => console.error(e.message));
  page.on("requestfailed", (r) => console.error(r.url(), r.failure()?.errorText));
  const verify = async (path, status) => {
    const r = await page.request.post(root + path, { headers: { Origin: "http://127.0.0.1:1" } });
    expect(r.status()).toBe(status);
  };
  await verify("demo-session/21", 403);
  expect((await page.request.get(root + "health")).ok()).toBe(true);
  expect((await page.request.get(root + "run.py")).status()).toBe(404);
  await page.goto(root);
  const both = [page.frameLocator(".left iframe"), page.frameLocator(".right iframe")];
  for (const [i, f] of both.entries()) {
    await expect(f.locator("#player")).toContainText(String(21 + i), { timeout: 10000 });
    await expect(f.locator("#VIN small")).toContainText(labels.get("1").text + " · ");
    await expect(f.locator("#XU small")).toContainText(labels.get("2").text + " · ");
    await expect(f.locator("#VIN strong")).toHaveText("1.000");
    await expect(f.locator("#XU strong")).toHaveText("80");
    await expect(f.locator("#catalog .room")).toHaveCount(4);
    await expect(f.locator("#online")).toContainText("2 người");
  }
  const mod = both[0].locator("#lobby-chat");
  const player = both[1].locator("#lobby-chat");
  await expect(player.locator("details")).toBeHidden();
  await player.locator("form input").fill("Chào sảnh");
  await player.locator("form button").click();
  await expect(mod.locator(".messages")).toContainText("Chào sảnh");
  await mod.locator("summary").click();
  await mod.getByPlaceholder("Lý do xử lý").fill("Thử kiểm duyệt");
  await mod.getByPlaceholder("Mã người chơi").fill("22");
  await mod.getByRole("button", {name:"Tắt tiếng 5 phút"}).click();
  await expect(mod.getByRole("status")).toContainText("Đã xử lý");
  await player.locator("form input").fill("Thử khi bị tắt tiếng");
  await player.locator("form button").click();
  await expect(player.getByRole("status")).toContainText("Không được phép");
  await mod.getByRole("button", {name:"Mở tiếng"}).click();
  await mod.getByRole("button", {name:"Thu hồi"}).click();
  await expect(player.locator(".messages")).toBeEmpty();
  await player.locator("form input").fill("");
  await mod.locator("summary").click();
  await Promise.all(both.map(f => f.locator("#player").scrollIntoViewIfNeeded()));
  const dir = process.env.DEMO_DIR;
  if (dir) await page.screenshot({ path: dir + "/paired.png" });
  for (const [i, f] of both.entries()) {
    await f.locator("#quick button").filter({ hasText: "Đấu trí" }).click();
    await expect(f.locator("#open .phase")).toContainText("Đang giữ ghế " + (i + 1));
    await expect(f.locator("#VIN strong")).toHaveText("1.000");
    await f.getByRole("button", { name: "Xác nhận 20 " + unit }).click();
    await expect(f.locator("#VIN strong")).toHaveText("980");
  }
  await both[0].getByRole("button", { name: "Giấy", exact: true }).click();
  await both[1].getByRole("button", { name: "Đá", exact: true }).click();
  await expect(both[0].locator("#VIN strong")).toHaveText("1.009", { timeout: 12000 });
  await expect(both[1].locator("#VIN strong")).toHaveText("990", { timeout: 12000 });
  await both[0].getByPlaceholder("Nhắn trong phòng").fill("Chào bàn");
  await both[0].locator("#open form button").click();
  await expect(both[1].locator("#open .messages")).toContainText("Chào bàn");
  await expect(player.locator(".messages")).toBeEmpty();
  await both[0].locator("#history summary").click();
  await expect(both[0].locator("#history ol")).toContainText("+29 " + unit);
  await both[0].locator("#history summary").click();
  await page.setViewportSize({ width: 390, height: 820 });
  await page.locator('label[for="b"]').click();
  await expect(both[1].locator("#player")).toBeVisible();
  await expect(both[1].locator("#VIN strong")).toHaveText("990");
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true);
  await page.locator('label[for="a"]').click();
  await expect(both[0].locator("#VIN strong")).toHaveText("1.009");
  if (dir) await page.screenshot({ path: dir + "/mobile.png" });
  console.log("OK sảnh 21/22, kiểm duyệt, chat phòng, ghép ghế, ván 1009/990, tra sổ và màn hình nhỏ");
} finally {
  await browser.close();
}
