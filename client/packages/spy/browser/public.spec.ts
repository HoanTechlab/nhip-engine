import { expect, test } from "@playwright/test";

// Cần chỉ định đích rõ ràng. Không tạo tài khoản khách bên ngoài khi chạy bộ kiểm tra mặc định.
const origin = process.env.BZN_GAMES_QA_ORIGIN;
if (origin) {
  const base = new URL(origin);
  if (base.protocol !== "https:" || base.origin !== origin) throw new Error("Cần một origin HTTPS của cụm Game");
  test("trang Game, kết nối khách, phòng, chat và liên kết mời thật", async ({ page, browser }) => {
    const mobile = await browser.newPage({ viewport: { width: 390, height: 800 } });
    try {
      await page.goto(base.href);
      await expect(page.getByRole("heading", { name: "Gián Điệp" })).toBeVisible();
      await page.getByRole("link", { name: /Vào sảnh/ }).click();
      await expect(page).toHaveURL(new URL("/gian-diep/", base).href);
      await expect(page.locator("#online")).toHaveClass("ok");
      await expect(page.locator("#solo")).toHaveCount(0);
      await page.locator("#nickname").fill("QC chủ phòng");
      await page.locator("#create").click();
      await page.locator("#confirm-create").click();
      const code = ((await page.locator(".number").textContent()) ?? "").split(" ").at(-1);
      expect(code).toMatch(/^\d{4}$/);
      await mobile.goto(page.url());
      const row = mobile.locator(`[data-room="${code}"]`);
      await expect(row).toContainText("QC chủ phòng");
      await expect(row.locator(".seat-count")).toHaveText("1/8");
      await mobile.goto(`${page.url()}#room=${code}`);
      await expect(mobile.locator("#code")).toHaveValue(code ?? "");
      await mobile.locator("#nickname").fill("QC người xem");
      await mobile.locator("#observer").check();
      await mobile.getByRole("button", { name: "Tham gia", exact: true }).click();
      await expect(mobile.locator("#chat-toggle")).toHaveText("Thảo luận");
      await expect(mobile.locator("#voice")).toBeHidden();
      await expect(mobile.locator("#mic-test")).toBeHidden();
      await page.locator("#chat-input").fill("Kiểm tra kênh thảo luận");
      await page.locator("#chat-input").press("Enter");
      await expect(mobile.locator("#chat-toggle b")).toHaveText("1");
      await mobile.locator("#chat-toggle").click();
      await expect(mobile.locator("#chat-input")).toBeDisabled();
      await expect(mobile.locator("#chat-log")).toContainText("Kiểm tra kênh thảo luận");
    } finally {
      if (await mobile.locator("#chat-close").isVisible()) await mobile.locator("#chat-close").click();
      for (const p of [mobile, page]) {
        if (await p.locator(".number").isVisible())
          await p.getByRole("button", { name: "Rời phòng", exact: true }).click();
      }
      await mobile.close();
    }
  });
  test("phòng riêng ẩn trong sảnh, mời bằng vé người chơi", async ({ page, browser }) => {
    const guest = await browser.newPage({ viewport: { width: 360, height: 800 } });
    const url = new URL("/gian-diep/", base).href;
    try {
      await page.goto(url);
      await page.locator("#create").click();
      await page.locator("#private").check();
      await page.locator("#confirm-create").click();
      await expect(page.locator(".privacy")).toHaveText("Riêng tư");
      const code = ((await page.locator(".number").textContent()) ?? "").slice(-4);
      await guest.goto(url);
      await expect(guest.locator("#room-count")).toBeVisible();
      await expect(guest.locator(`[data-room="${code}"]`)).toHaveCount(0);
      await guest.locator("#show-code").click();
      await guest.locator("#code").fill(code);
      await guest.locator("#join-form button").click();
      await expect(guest.locator("#entry [role=alert]")).toContainText("liên kết mời");
      await guest.locator("#back").click();
      await page.locator("#share").click();
      await page.locator("#invite-player").click();
      await expect(page.locator("#invite-url")).toBeVisible();
      const link = await page.locator("#invite-url").inputValue();
      await page.getByRole("button", { name: "Đóng lời mời" }).click();
      await guest.goto(link);
      await expect(guest.locator("#private-notice")).toBeVisible();
      await guest.locator("#nickname").fill("QC người chơi");
      await guest.locator("#join-form button").click();
      await expect(guest.locator(".privacy")).toHaveText("Riêng tư");
      await expect(page.locator(".roster")).toContainText("QC người chơi");
    } finally {
      if (await page.locator("#invite").isVisible()) await page.keyboard.press("Escape");
      for (const p of [guest, page]) {
        if (await p.locator(".number").isVisible())
          await p.getByRole("button", { name: "Rời phòng", exact: true }).click();
      }
      await guest.close();
    }
  });
}
