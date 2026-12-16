import { expect, type Page, test } from "@playwright/test";
import { serve } from "../dev/server.js";

let trial: Awaited<ReturnType<typeof serve>> | undefined;
let url: string;
test.beforeAll(async () => {
  test.setTimeout(300000);
  const existing = process.env.BZN_SPY_TEST_URL;
  if (existing && /^http:\/\/127\.0\.0\.1:\d+$/.test(existing)) url = existing;
  else {
    trial = await serve();
    url = trial.origin;
  }
});
test.afterAll(async () => {
  await trial?.close();
});

const click = (p: Page, name: string) => p.getByRole("button", { name, exact: true }).click();
const fits = (p: Page) => p.evaluate(() => document.documentElement.scrollWidth <= innerWidth);
test("màn hẹp, xem từ riêng, nối lại, chơi với ba máy đến lật bài và chơi lại", async ({ page }) => {
  await page.setViewportSize({ width: 360, height: 780 });
  await page.goto(url);
  await expect(page.locator("#online")).toHaveClass("ok");
  expect(await fits(page)).toBe(true);
  await click(page, "Luật chơi");
  await click(page, "Đóng luật chơi");
  await click(page, "Chơi thử với máy");
  const secret = page.locator("#secret");
  await expect(secret).toBeVisible();
  expect(await fits(page)).toBe(true);
  await expect(secret.locator("strong")).not.toBeVisible();
  await secret.locator("summary").click();
  const word = (await secret.locator("strong").textContent()) ?? "";
  expect(word.length).toBeGreaterThan(1);
  await page.reload();
  await expect(secret).toBeVisible();
  await expect(secret.locator("strong")).toHaveText(word);
  await expect(secret.locator("strong")).not.toBeVisible();
  const input = page.locator("#clue");
  const poll = page.locator(".poll");
  const result = page.locator(".words");
  let clues = 0,
    votes = 0;
  for (let i = 0; i < 16; i++) {
    await input.or(poll).or(result).first().waitFor({ timeout: 25_000 });
    if (await result.isVisible()) break;
    const turn = await page.locator("#table").getAttribute("data-turn");
    if (await input.isVisible()) {
      await input.fill(`Gợi ý số ${++clues}`);
      await click(page, "Gửi mô tả");
    } else {
      await poll.getByRole("radio").first().check();
      await click(page, "Chốt phiếu");
      votes++;
    }
    await expect(page.locator("#table")).not.toHaveAttribute("data-turn", turn ?? "");
  }
  await expect(result).toBeVisible();
  expect(clues).toBeGreaterThan(0);
  expect(votes).toBeGreaterThan(0);
  await expect(result).toContainText(word);
  await click(page, "Chơi lại");
  await expect(secret).toBeVisible();
  await click(page, "Xin dừng ván");
  await expect(secret).toHaveCount(0);
  await expect(result).toHaveCount(0);
  await click(page, "Rời phòng");
  await expect(page.locator("#home")).toBeVisible();
});
test("phòng có mã, người chơi thật, khán giả, quản lý chủ phòng và bỏ phiếu", async ({ browser, page }) => {
  await page.goto(url);
  await page.locator("#nickname").fill("An");
  await click(page, "Tạo phòng");
  const code = ((await page.locator(".number").textContent()) ?? "").split(" ").at(-1);
  expect(code).toMatch(/^61\d\d$/);
  const others: Page[] = [];
  try {
    for (const n of ["Bình", "Chi", "Dũng", "Khán giả"]) {
      const p = await browser.newPage();
      others.push(p);
      await p.goto(`${url}#room=${code}`);
      await expect(p.locator("#code")).toHaveValue(code ?? "");
      await p.locator("#nickname").fill(n);
      if (n === "Khán giả") await p.locator("#observer").check();
      await click(p, "Tham gia");
      await expect(p.locator(".number")).toBeVisible();
      if (n !== "Khán giả") await click(p, "Sẵn sàng");
    }
    const players = [page, ...others.slice(0, 3)];
    const spectator = others[3];
    if (!spectator) throw new Error("Thiếu khán giả");
    await click(page, "Sẵn sàng");
    await click(page, "Bắt đầu");
    await expect(spectator.getByText("Đang quan sát")).toBeVisible();
    await expect(spectator.locator("#secret")).toHaveCount(0);
    await expect(page.getByRole("button", { name: "Hẹn mời ra" })).toHaveCount(3);
    const hands = await Promise.all(players.map((p) => p.locator("#secret strong").textContent()));
    const suspect = hands.findIndex((w) => hands.filter((x) => x === w).length === 1);
    expect(suspect).toBeGreaterThanOrEqual(0);
    const names = ["An", "Bình", "Chi", "Dũng"];
    for (let i = 0; i < 4; i++) {
      await expect
        .poll(
          async () => (await Promise.all(players.map((p) => p.locator("#clue").isVisible()))).filter(Boolean).length,
        )
        .toBe(1);
      const active = (await Promise.all(players.map((p) => p.locator("#clue").isVisible()))).indexOf(true);
      const p = players[active];
      if (!p) throw new Error("Thiếu người mô tả");
      await p.locator("#clue").fill(`Mô tả số ${i}`);
      await click(p, "Gửi mô tả");
      await expect(p.locator("#clue")).not.toBeVisible();
    }
    await Promise.all(
      players.map(async (p, i) => {
        const candidate = names[i === suspect ? (i + 1) % 4 : suspect] ?? "";
        await p.getByRole("radio", { name: candidate, exact: true }).check();
        await click(p, "Chốt phiếu");
      }),
    );
    for (const p of players) {
      await expect(p.getByText("Phe dân thắng")).toBeVisible();
      await expect(p.locator(".agents")).toContainText(names[suspect] ?? "");
    }
    await expect(spectator.locator(".welcome")).toBeVisible();
    await expect(spectator.locator(".words")).toHaveCount(0);
  } finally {
    for (const p of [...others, page]) {
      if (await p.getByRole("button", { name: "Rời phòng" }).isVisible()) await click(p, "Rời phòng");
      if (p !== page) await p.close();
    }
  }
});
