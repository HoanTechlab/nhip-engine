import { expect, test } from "@playwright/test";
import { audioState, observeAudio } from "./audio-probe.js";
import { startAfterHandover } from "./host-start.js";
import { playWhiteRound } from "./white-round.js";

// Cần chỉ định đích rõ ràng. Không tạo tài khoản khách bên ngoài khi chạy bộ kiểm tra mặc định.
const origin = process.env.BZN_GAMES_QA_ORIGIN;
if (origin) {
  const base = new URL(origin);
  if (base.protocol !== "https:" || base.origin !== origin) throw new Error("Cần một origin HTTPS của cụm Game");
  test("giữ biệt danh khách nhập trong lúc chờ kết nối", async ({ page }) => {
    const nickname = page.locator("#nickname");
    await page.route("**/identity/guest", async (route) => {
      await nickname.fill("An");
      await route.continue();
    });
    await page.goto(new URL("/gian-diep/", base).href);
    await expect(page.locator("#online")).toHaveClass("ok");
    await expect(nickname).toHaveValue("An");
  });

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
      await expect(row.locator(".seat-count")).toHaveText("1/12");
      await mobile.goto(`${page.url()}#room=${code}`);
      await expect(mobile.locator("#code")).toHaveValue(code ?? "");
      await mobile.locator("#nickname").fill("QC người xem");
      await mobile.locator("#observer").check();
      await mobile.getByRole("button", { name: "Tham gia", exact: true }).click();
      await expect(mobile.locator("#chat-toggle")).toHaveText("Thảo luận");
      await expect(mobile.locator("#voice")).toBeHidden();
      await expect(mobile.locator("#mic-test")).toHaveCount(0);
      await expect(page.locator("#call")).toBeVisible();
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
  if (process.env.BZN_GAMES_QA_WHITE === "1") {
    test("phòng riêng, sáu người chơi đến lượt đoán của Mr. White", async ({ browser, page }) => {
      test.setTimeout(160_000);
      await playWhiteRound(browser, page, new URL("/gian-diep/", base).href);
    });
  }
  if (process.env.BZN_GAMES_QA_ROUND === "1") {
    test("phòng riêng, ba khách mô tả, trao đổi và bầu tới kết quả", async ({ browser, page }) => {
      test.setTimeout(155_000);
      const mobile = await browser.newPage({ viewport: { width: 390, height: 844 } });
      const third = await browser.newPage({ viewport: { width: 360, height: 740 } });
      const group = [page, mobile, third];
      const shot = async (name: string) => {
        if (process.env.BZN_GAMES_QA_SHOTS === "1")
          await mobile.screenshot({ path: test.info().outputPath(`${name}.png`), animations: "disabled" });
      };
      try {
        await page.goto(new URL("/gian-diep/", base).href);
        await page.locator("#nickname").fill("An");
        await page.locator("#create").click();
        await page.locator("#private").check();
        await page.locator("#confirm-create").click();
        await expect(page.locator(".privacy")).toHaveText("Riêng tư");
        for (const p of [mobile, third]) {
          await page.locator("#share").click();
          await page.locator("#invite-player").click();
          await expect(page.locator("#invite-url")).toBeVisible();
          const ticket = await page.locator("#invite-url").inputValue();
          await page.getByRole("button", { name: "Đóng lời mời" }).click();
          await p.goto(ticket);
          await expect(p.locator("#private-notice")).toBeVisible();
          await p.locator("#nickname").fill(p === mobile ? "Bình" : "Chi");
          await p.locator("#join-form button").click();
          await expect(p.locator(".privacy")).toHaveText("Riêng tư");
        }
        await mobile.locator("#turn-settings").click();
        await mobile.locator("#turn-buzz").check();
        await mobile.locator("#try-buzz").click();
        await shot("nhac-luot");
        await mobile.getByRole("button", { name: "Đóng nhắc lượt" }).click();
        if (process.env.BZN_GAMES_QA_HANDOVER === "1") {
          await startAfterHandover(page, mobile, third);
        } else {
          await expect(page.getByRole("button", { name: "Sẵn sàng", exact: true })).toHaveCount(0);
          for (const p of [mobile, third]) await p.getByRole("button", { name: "Sẵn sàng", exact: true }).click();
          await expect(page.locator("#start-left")).toBeVisible();
          await page.getByRole("button", { name: "Bắt đầu", exact: true }).click();
        }
        await expect(page.locator(".chat-notice").filter({ hasText: "Bình đã vào phòng" })).toHaveCount(1);
        await expect(
          page.locator(".chat-notice").filter({ hasText: "3 người chơi · 2 Dân · 1 Gián điệp · 0 Mr. White" }),
        ).toHaveCount(1);
        for (const p of group) {
          await expect(p.locator("#secret .role-summary")).toContainText("3 người chơi");
          await p.getByRole("button", { name: "Lật thẻ" }).click();
          await p.getByRole("button", { name: "Đã nhớ" }).click();
        }
        await mobile.locator("#chat-toggle").click();
        await mobile.locator("#chat-size").click();
        await mobile.locator("#chat-input").fill("Mọi người nghi ai nhất?");
        for (const clue of ["Thường gặp trong đời sống", "Có nhiều loại", "Nhìn là nhận ra"]) {
          await expect
            .poll(async () =>
              (await Promise.all(group.map((p) => p.locator("#clue").count()))).reduce((a, b) => a + b, 0),
            )
            .toBe(1);
          const current = group[(await Promise.all(group.map((p) => p.locator("#clue").count()))).indexOf(1)];
          if (!current) throw new Error("Thiếu người chơi đang tới lượt");
          if (current === mobile) {
            await expect(mobile.locator("#chat-phase")).toHaveText("Đến lượt bạn");
            await shot("dang-chat-den-luot");
            await mobile.locator("#chat-return").click();
          }
          await current.locator("#clue").fill(clue);
          await current.getByRole("button", { name: "Gửi mô tả" }).click();
          await expect(current.locator("#clue")).toHaveCount(0);
        }
        await expect(page.locator("#ready-to-vote")).toBeVisible();
        await mobile.locator("#chat-toggle").click();
        await mobile.locator("#chat-size").click();
        await expect(mobile.locator("#chat-input")).toHaveValue("Mọi người nghi ai nhất?");
        await mobile.locator("#chat-input").press("Enter");
        await expect(page.locator("#chat-log")).toContainText("Mọi người nghi ai nhất?");
        await page.locator("#chat-size").click();
        await page.locator("#chat-input").fill("Mình muốn nghe thêm về gợi ý thứ hai.");
        await page.locator("#chat-input").press("Enter");
        await expect(mobile.locator("#chat-log")).toContainText("Mình muốn nghe thêm");
        await page.locator("#ready-to-vote").click();
        await expect(mobile.locator("#chat-count")).toHaveText("1/3");
        await shot("thao-luan");
        await mobile.locator("#chat-ready").click();
        await third.locator("#ready-to-vote").click();
        await expect(mobile.locator("#chat-phase")).toHaveText("Bỏ phiếu");
        await shot("mo-phieu");
        await mobile.locator("#chat-return").click();
        for (const p of group) {
          const target = p === third ? "An" : "Chi";
          await p.getByRole("button", { name: `Bầu ${target}`, exact: true }).click();
          const cancel = p.getByRole("button", { name: `Hủy bầu ${target}` });
          await expect(cancel).toBeVisible();
          await cancel.hover();
          await expect(cancel).toHaveCSS("background-color", "rgb(255, 206, 103)");
          if (p === mobile) await shot("chon-phieu");
        }
        const result = page.locator(".result h2");
        await expect(page.locator(".submitted")).toContainText("3/3");
        await expect(result).toHaveText(/thắng/, { timeout: 34_000 });
        for (const p of [mobile, third])
          await expect(p.locator(".result h2")).toHaveText((await result.textContent()) ?? "");
      } finally {
        for (const p of group) {
          if (await p.locator("dialog[open]").isVisible()) await p.keyboard.press("Escape");
          if (await p.locator("#chat-close").isVisible()) await p.locator("#chat-close").click();
          if (await p.locator(".number").isVisible())
            await p.getByRole("button", { name: "Rời phòng", exact: true }).click();
        }
        await mobile.close();
        await third.close();
      }
    });
  }
  if (process.env.BZN_GAMES_QA_VOICE === "1") {
    test("phòng riêng, ba máy chỉ nghe nhau sau khi bật thoại", async ({ browserName, browser, page }) => {
      test.skip(browserName !== "chromium", "Chỉ dùng mic mô phỏng");
      const guest = await browser.newPage({ viewport: { width: 360, height: 780 } });
      const third = await browser.newPage({ viewport: { width: 390, height: 844 } });
      const peers = [page, guest, third];
      try {
        await Promise.all(peers.map(observeAudio));
        await page.goto(new URL("/gian-diep/", base).href);
        await page.locator("#nickname").fill("An");
        await page.locator("#create").click();
        await page.locator("#private").check();
        await page.locator("#confirm-create").click();
        await expect(page.locator(".privacy")).toHaveText("Riêng tư");
        for (const peer of [guest, third]) {
          await page.locator("#share").click();
          await page.locator("#invite-player").click();
          await expect(page.locator("#invite-url")).toBeVisible();
          const ticket = await page.locator("#invite-url").inputValue();
          await page.getByRole("button", { name: "Đóng lời mời" }).click();
          await peer.goto(ticket);
          await expect(peer.locator("#private-notice")).toBeVisible();
          await peer.locator("#nickname").fill(peer === guest ? "Bình" : "Chi");
          await peer.locator("#join-form button").click();
          await expect(peer.locator("#call")).toBeVisible();
          expect((await audioState(peer)).live).toBe(0);
        }
        await Promise.all([page, guest].map((p) => p.locator("#call").click()));
        for (const p of [page, guest]) {
          await expect(p.locator("#voice")).toHaveAttribute("data-connected", "1");
          await expect.poll(async () => (await audioState(p)).packets).toBeGreaterThan(4);
        }
        expect(await audioState(third)).toMatchObject({ live: 0, packets: 0 });
        if (process.env.BZN_GAMES_QA_SHOTS === "1")
          await third.screenshot({ path: test.info().outputPath("truoc-khi-goi.png"), animations: "disabled" });
        await third.locator("#call").click();
        for (const p of peers) {
          await expect(p.locator("#voice")).toHaveAttribute("data-connected", "2");
          await expect.poll(async () => (await audioState(p)).audible).toBe(2);
          expect((await audioState(p)).live).toBe(1);
        }
        if (process.env.BZN_GAMES_QA_SHOTS === "1") {
          await page.screenshot({ path: test.info().outputPath("goi-tren-may-tinh.png"), animations: "disabled" });
          await third.screenshot({ path: test.info().outputPath("goi-tren-dien-thoai.png"), animations: "disabled" });
        }
        await guest.locator("#sound").click();
        await expect(guest.locator("#sound")).toHaveAttribute("aria-label", "Bật loa");
        expect((await audioState(guest)).live).toBe(1);
        await page.locator("#mic").click();
        await expect.poll(async () => (await audioState(page)).live).toBe(0);
        const packets = (await audioState(page)).packets;
        await expect.poll(async () => (await audioState(page)).packets).toBeGreaterThan(packets + 2);
        if (process.env.BZN_GAMES_QA_SHOTS === "1") {
          await guest.screenshot({ path: test.info().outputPath("tat-loa.png"), animations: "disabled" });
          await page.screenshot({ path: test.info().outputPath("tat-mic.png"), animations: "disabled" });
        }
        await Promise.all(peers.map((p) => p.locator("#hangup").click()));
        for (const p of peers) await expect.poll(async () => (await audioState(p)).live).toBe(0);
      } finally {
        if (await page.locator("#invite").isVisible()) await page.keyboard.press("Escape");
        for (const p of [third, guest, page]) {
          if (await p.locator(".number").isVisible())
            await p.getByRole("button", { name: "Rời phòng", exact: true }).click();
          if (p !== page) await p.close();
        }
      }
    });
  }
}
