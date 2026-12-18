import { type Browser, expect, type Page } from "@playwright/test";

export async function playWhiteRound(browser: Browser, page: Page, url: string) {
  const click = (p: Page, name: string) => p.getByRole("button", { name, exact: true }).click();
  const fits = (p: Page) => p.evaluate(() => document.documentElement.scrollWidth <= innerWidth);
  const players = [page];
  const names = ["An", "Bình", "Chi", "Dũng", "Hoa", "Minh"];
  const summary = "6 người chơi · 4 Dân · 1 Gián điệp · 1 Mr. White";
  try {
    await page.goto(url);
    await page.locator("#nickname").fill("An");
    await click(page, "Tạo phòng");
    await page.locator("#private").check();
    await page.locator("#confirm-create").click();
    await expect(page.locator(".privacy")).toHaveText("Riêng tư");
    for (const name of names.slice(1)) {
      const p = await browser.newPage({ viewport: { width: 390, height: 844 }, reducedMotion: "reduce" });
      players.push(p);
      await page.locator("#share").click();
      await page.locator("#invite-player").click();
      await expect(page.locator("#invite-url")).toBeVisible();
      const ticket = await page.locator("#invite-url").inputValue();
      await click(page, "Đóng lời mời");
      await p.goto(ticket);
      await expect(p.locator("#private-notice")).toBeVisible();
      await p.locator("#nickname").fill(name);
      await p.locator("#join-form button").click();
      await click(p, "Sẵn sàng");
    }
    await expect(page.getByRole("button", { name: "Sẵn sàng", exact: true })).toHaveCount(0);
    await expect(page.locator("#start-left")).toHaveText(/^[1-9]\d?s$/);
    await click(page, "Bắt đầu");
    const cards = await Promise.all(
      players.map(async (p) => {
        await expect(p.locator("#secret .role-summary")).toHaveText(summary);
        await expect(p.locator("#secret strong")).toBeEmpty();
        await click(p, "Lật thẻ");
        const word = await p.locator("#secret strong").textContent();
        await click(p, "Đã nhớ");
        expect(await fits(p)).toBe(true);
        return word;
      }),
    );
    const white = players[cards.indexOf("Mr. White")];
    const common = cards.find((w) => cards.filter((other) => other === w).length === 4);
    if (!white || !common) throw new Error("Thiếu vai");
    expect(cards.filter((w) => w === "Mr. White")).toHaveLength(1);
    await expect(page.locator(".chat-notice").filter({ hasText: summary })).toHaveCount(1);
    for (let i = 0; i < 6; i++) {
      const index = async () => (await Promise.all(players.map((p) => p.locator("#clue").isVisible()))).indexOf(true);
      await expect.poll(index).toBeGreaterThanOrEqual(0);
      const p = players[await index()];
      if (!p) throw new Error("Thiếu lượt");
      await click(p, "Bỏ lượt");
      await expect(p.locator("#clue")).toHaveCount(0);
    }
    await Promise.all(players.map((p) => click(p, "Sẵn sàng bỏ phiếu")));
    const whiteName = names[players.indexOf(white)];
    await Promise.all(
      players.map((p) => click(p, `Bầu ${p === white ? (white === page ? "Bình" : "An") : whiteName}`)),
    );
    await expect(page.locator(".submitted")).toContainText("6/6");
    await expect(white.locator("#guess")).toBeVisible({ timeout: 32_000 });
    for (const p of players) if (p !== white) await expect(p.locator("#guess")).toHaveCount(0);
    await white.locator("#guess").fill(common);
    await click(white, "Gửi đáp án");
    await expect(page.locator(".result h2")).toHaveText("Mr. White đoán đúng và thắng");
    await expect(white.locator(".result")).toContainText("Bạn nhận 1 điểm");
    await expect(page.locator(".result")).toContainText(`Mr. White là ${whiteName}`);
    for (const p of players) if (p !== white) await expect(p.locator(".result")).toContainText("Bạn nhận 0 điểm");
    const last = players.at(-1);
    if (!last) throw new Error("Thiếu khách");
    await click(last, "Rời phòng");
    await expect(page.locator(".chat-notice").filter({ hasText: "Minh đã rời phòng" })).toHaveCount(1);
  } finally {
    await Promise.all(
      players.map(async (p) => {
        if (await p.locator("dialog[open]").isVisible()) await p.keyboard.press("Escape");
        if (await p.locator(".number").isVisible()) await click(p, "Rời phòng");
        if (p !== page) await p.close();
      }),
    );
  }
}
