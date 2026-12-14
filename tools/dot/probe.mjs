// Chạy từ thư mục web-check, với DEMO trỏ tới tiến trình thử vừa mở.
import { chromium, expect, firefox, webkit } from "@playwright/test";

const root = process.env.DEMO;
if (!root || !/^http:\/\/127\.0\.0\.1:\d+\/$/.test(root)) throw new Error("Cần địa chỉ sảnh nội bộ");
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
    await expect(f.locator("#VIN strong")).toHaveText("1.000");
    await expect(f.locator("#XU strong")).toHaveText("80");
    await expect(f.locator("#catalog .room")).toHaveCount(4);
    await expect(f.locator("#online")).toContainText("2 người");
  }
  const dir = process.env.DEMO_DIR;
  if (dir) await page.screenshot({ path: dir + "/paired.png" });
  for (const [i, f] of both.entries()) {
    await f.locator("#catalog .room").filter({ hasText: "Đấu trí" }).getByRole("button").click();
    await f.getByRole("button", { name: "Chọn ghế " + (i + 1) }).click();
    await f.getByRole("button", { name: "Xác nhận 20 VIN" }).click();
    await expect(f.locator("#VIN strong")).toHaveText("980");
  }
  await both[0].getByRole("button", { name: "Giấy", exact: true }).click();
  await both[1].getByRole("button", { name: "Đá", exact: true }).click();
  await expect(both[0].locator("#VIN strong")).toHaveText("1.009", { timeout: 12000 });
  await expect(both[1].locator("#VIN strong")).toHaveText("990", { timeout: 12000 });
  await page.setViewportSize({ width: 390, height: 820 });
  await page.locator('label[for="b"]').click();
  await expect(both[1].locator("#player")).toBeVisible();
  await expect(both[1].locator("#VIN strong")).toHaveText("990");
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true);
  await page.locator('label[for="a"]').click();
  await expect(both[0].locator("#VIN strong")).toHaveText("1.009");
  if (dir) await page.screenshot({ path: dir + "/mobile.png" });
  console.log("OK giao diện 21/22, bốn phòng, ván 1009/990 và màn hình nhỏ");
} finally {
  await browser.close();
}
