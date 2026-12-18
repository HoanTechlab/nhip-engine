import { expect, type Page, test } from "@playwright/test";

const button = (p: Page, name: string) => p.getByRole("button", { name, exact: true });

// Cả ba trang đã vào phòng, hai khách dùng màn hình hẹp. Để đồng hồ thật của máy chủ quyết định.
export async function startAfterHandover(owner: Page, b: Page, c: Page) {
  const all = [owner, b, c];
  const begin = owner.locator("#start-match");
  await expect(begin).toBeDisabled();
  await expect(button(owner, "Sẵn sàng")).toHaveCount(0);
  await expect(button(owner, "Hủy sẵn sàng")).toHaveCount(0);
  await button(b, "Sẵn sàng").click();
  await expect(begin).toBeDisabled();
  await button(c, "Sẵn sàng").click();
  await expect(begin).toBeEnabled();
  for (const p of all) await expect(p.locator("#start-left")).toHaveText(/^[1-9]\d?s$/);
  await b.locator("#chat-toggle").click();
  await expect(b.locator("#chat-phase")).toHaveText("Chờ chủ phòng");
  await expect(b.locator("#chat-clock")).toHaveText(/^[1-9]\d?s$/);
  await button(c, "Hủy sẵn sàng").click();
  await expect(begin).toBeDisabled();
  await expect(owner.locator("#start-left")).toHaveCount(0);
  await expect(b.locator("#chat-stage")).toBeHidden();
  await button(c, "Sẵn sàng").click();
  await expect(begin).toBeEnabled();
  const since = Date.now();
  const seconds = Number((await owner.locator("#start-left").textContent())?.replace("s", ""));
  expect(seconds).toBeGreaterThanOrEqual(40);
  expect(seconds).toBeLessThanOrEqual(45);
  await button(b, "Về phòng").click();
  if (process.env.BZN_GAMES_QA_SHOTS === "1") {
    await owner.screenshot({ path: test.info().outputPath("cho-bat-dau.png") });
    await b.screenshot({ path: test.info().outputPath("cho-chu-phong.png") });
  }
  await expect(begin).toHaveCount(0, { timeout: 53_000 });
  expect(Date.now() - since).toBeGreaterThanOrEqual((seconds - 1) * 1000 - 500);
  await expect(button(owner, "Hủy sẵn sàng")).toBeVisible();
  await expect(owner.locator(".chat-notice").filter({ hasText: "là chủ phòng mới" })).toHaveCount(1);
  const visible = async () => Promise.all([b, c].map((p) => p.locator("#start-match").isVisible()));
  await expect.poll(async () => (await visible()).filter(Boolean).length).toBe(1);
  const next = (await visible())[0] ? b : c;
  await expect(next.locator("#start-match")).toBeEnabled();
  await expect(next.locator(".start-window")).toContainText("Đến lượt bạn bắt đầu");
  await expect(button(next, "Hủy sẵn sàng")).toHaveCount(0);
  await expect(next.locator("#share")).toBeVisible();
  await expect(owner.locator("#share")).toHaveCount(0);
  if (process.env.BZN_GAMES_QA_SHOTS === "1")
    await next.screenshot({ path: test.info().outputPath("chu-phong-moi.png") });
  await button(next, "Bắt đầu").click();
  for (const p of all) {
    await expect(p.locator("#secret")).toBeVisible();
    await expect(p.locator("#start-left")).toHaveCount(0);
  }
  return next;
}
