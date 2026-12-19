import { fromBinary } from "@bufbuild/protobuf";
import { EnvelopeSchema, LobbyListRequestSchema, SystemOp } from "@bzn/protocol";
import { expect, type Page, test } from "@playwright/test";
import { serve } from "../dev/server.js";
import { audioState, observeAudio, observeTone, type Probe } from "./audio-probe.js";
import { startAfterHandover } from "./host-start.js";
import { playWhiteRound } from "./white-round.js";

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
async function trackBuzz(p: Page) {
  await p.addInitScript(() => {
    if (sessionStorage.getItem("qa-no-vibration")) {
      Object.defineProperty(navigator, "vibrate", { value: undefined });
      return;
    }
    Object.defineProperty(navigator, "vibrate", {
      value: (pattern: number[]) => {
        sessionStorage.setItem("qa-buzz", String(Number(sessionStorage.getItem("qa-buzz")) + 1));
        sessionStorage.setItem("qa-pattern", String(pattern));
        return true;
      },
    });
  });
}
const buzzCount = (p: Page) => p.evaluate(() => Number(sessionStorage.getItem("qa-buzz")));

test("thử nhắc không tự bật rung, ghi nhớ trong thẻ và vẫn nhắc bằng hình nếu máy không rung", async ({ page }) => {
  await trackBuzz(page);
  await page.goto(url);
  await click(page, "Nhắc lượt");
  const option = page.locator("#turn-buzz");
  await expect(option).not.toBeChecked();
  await click(page, "Thử nhắc");
  await expect(page.locator("#buzz-preview .buzz")).toHaveText("Đến lượt bạn");
  expect(await buzzCount(page)).toBe(1);
  expect(await page.evaluate(() => sessionStorage.getItem("qa-pattern"))).toBe("80,65,100");
  await expect(option).not.toBeChecked();
  await option.check();
  await page.reload();
  await click(page, "Nhắc lượt");
  await expect(option).toBeChecked();
  expect(await buzzCount(page)).toBe(1);
  await option.uncheck();
  await page.evaluate(() => sessionStorage.setItem("qa-no-vibration", "1"));
  await page.reload();
  await click(page, "Nhắc lượt");
  await expect(option).not.toBeChecked();
  await expect(page.locator("#buzz-info")).toContainText("chỉ hỗ trợ nhắc trên màn hình");
  await click(page, "Thử nhắc");
  await expect(page.locator("#buzz-preview .buzz")).toBeVisible();
});
test("màn hẹp, xem từ riêng, nối lại, chơi với ba máy đến lật bài và chơi lại", async ({ page }) => {
  test.setTimeout(250_000);
  await page.setViewportSize({ width: 360, height: 780 });
  await page.goto(url);
  await expect(page.locator("#online")).toHaveClass("ok");
  expect(await fits(page)).toBe(true);
  await click(page, "Luật chơi");
  await click(page, "Đóng luật chơi");
  await click(page, "Chơi với máy");
  const secret = page.locator("#secret");
  await expect(secret).toBeVisible();
  expect(await fits(page)).toBe(true);
  await expect(secret.locator("strong")).toBeEmpty();
  await click(page, "Lật thẻ");
  const word = (await secret.locator("strong").textContent()) ?? "";
  expect(word.length).toBeGreaterThan(1);
  await page.reload();
  await expect(secret).toBeVisible();
  await expect(secret.locator("strong")).toBeEmpty();
  await click(page, "Lật thẻ");
  await expect(secret.locator("strong")).toHaveText(word);
  await click(page, "Đã nhớ");
  await expect(secret).toHaveCount(0);
  await click(page, "Xem từ");
  await expect(secret.locator("strong")).toBeEmpty();
  await click(page, "Xem sau");
  const input = page.locator("#clue");
  const ready = page.locator("#ready-to-vote");
  const poll = page.locator("button.pick").first();
  const result = page.locator(".words");
  let clues = 0,
    votes = 0;
  for (let i = 0; i < 25; i++) {
    await input.or(ready).or(poll).or(result).first().waitFor({ timeout: 110_000 });
    if (await result.isVisible()) break;
    const turn = await page.locator("#table").getAttribute("data-turn");
    if (await input.isVisible()) {
      await input.fill(`Gợi ý số ${++clues}`);
      await click(page, "Gửi mô tả");
    } else if (await ready.isVisible()) {
      expect(await fits(page)).toBe(true);
      await click(page, "Sẵn sàng bỏ phiếu");
    } else {
      await poll.click();
      await expect(page.locator('button.pick[aria-pressed="true"]')).toHaveCount(1);
      votes++;
    }
    await expect(page.locator("#table")).not.toHaveAttribute("data-turn", turn ?? "", { timeout: 32_000 });
  }
  await expect(result).toBeVisible();
  expect(clues).toBeGreaterThan(0);
  expect(votes).toBeGreaterThan(0);
  await expect(result).toContainText(word);
  await click(page, "Chơi lại");
  await expect(secret).toBeVisible();
  await click(page, "Xem sau");
  await click(page, "Xin dừng ván");
  await expect(secret).toHaveCount(0);
  await expect(result).toHaveCount(0);
  await click(page, "Rời phòng");
  await expect(page.locator("#home")).toBeVisible();
});
test("thảo luận hết giờ tự mở bỏ phiếu kể cả khi người chơi chưa bấm sẵn sàng", async ({ page, browserName }) => {
  test.skip(browserName !== "chromium", "Chạy đồng hồ thật một lần");
  await page.goto(url);
  await click(page, "Chơi với máy");
  await click(page, "Xem sau");
  await click(page, "Bỏ lượt");
  await expect(page.locator(".ready-count")).toHaveText("3/4 người đã sẵn sàng");
  await expect(page.locator("button.pick")).toHaveCount(0);
  await expect(page.locator("#time-left")).toHaveAttribute("max", "45000");
  await expect(page.locator("#ready-to-vote")).toBeEnabled();
  await expect(page.locator("#table")).toHaveAttribute("data-phase", "VOTE", { timeout: 51_000 });
  await expect(page.locator("#phase-alert")).toContainText("Bắt đầu bỏ phiếu");
  await expect(page.locator("#time-left")).toHaveAttribute("max", "25000");
  await expect(page.locator("button.pick")).toHaveCount(3);
  await expect(page.locator("#ready-to-vote")).toHaveCount(0);
  await click(page, "Xin dừng ván");
  await expect(page.locator(".welcome")).toBeVisible();
  await click(page, "Rời phòng");
});
test("sảnh và phòng tách kênh, lưu lịch sử, báo tin mới và giữ nháp trên điện thoại", async ({
  browser,
  browserName,
  page,
}) => {
  const phone = await browser.newPage({ viewport: { width: 360, height: 740 } });
  const lobbyText = `Tìm bạn chơi ${Date.now()}`;
  const send = async (p: Page, text: string) => {
    await p.locator("#chat-input").fill(text);
    await click(p, "Gửi tin nhắn");
    await expect(p.locator("#chat-input")).toHaveValue("");
  };
  try {
    await Promise.all([page.goto(url), phone.goto(url)]);
    await expect(page.locator("#chat-title")).toHaveText("Trò chuyện ở sảnh");
    const chat = page.locator("#chat");
    const before = await chat.evaluate((el) => el.clientWidth);
    await click(page, "Phóng to trò chuyện");
    expect(await chat.evaluate((el) => el.clientWidth)).toBeGreaterThan(before);
    expect(await fits(page)).toBe(true);
    await click(page, "Khôi phục kích thước trò chuyện");
    await expect(chat).toHaveJSProperty("clientWidth", before);
    await send(page, lobbyText);
    await phone.locator("#chat-toggle").click();
    await expect(phone.locator("#chat-log")).toContainText(lobbyText);
    await expect(phone.locator("#chat-input")).not.toBeFocused();
    await click(phone, "Phóng to trò chuyện");
    await expect(phone.locator("#chat")).toHaveJSProperty("offsetHeight", 740);
    await phone.keyboard.press("Escape");
    await expect(phone.locator("#chat")).toBeVisible();
    await expect(phone.locator("#chat")).not.toHaveClass("large");
    const drag = async (dy: number) => {
      const grip = await phone.locator("#chat-grip").boundingBox();
      if (!grip) throw new Error("Thiếu thanh kéo");
      const x = grip.x + grip.width / 2,
        y = grip.y + grip.height / 2;
      await phone.mouse.move(x, y);
      await phone.mouse.down();
      await phone.mouse.move(x, y + dy, { steps: 5 });
      await phone.mouse.up();
    };
    await drag(-100);
    await expect(phone.locator("#chat")).toHaveClass("large");
    await drag(120);
    await expect(phone.locator("#chat")).not.toHaveClass("large");
    await drag(120);
    await expect(phone.locator("#chat")).toBeHidden();
    await click(page, "Tạo phòng");
    await page.locator("#confirm-create").click();
    const code = ((await page.locator(".number").textContent()) ?? "").split(" ").at(-1);
    await phone.goto(`${url}#room=${code}`);
    await phone.locator("#nickname").fill("Bình");
    await expect(phone.locator("#code")).toHaveValue(code ?? "");
    await click(phone, "Tham gia");
    await expect(phone.locator("#chat-toggle")).toContainText("Thảo luận");
    await expect(page.locator("#chat-log")).not.toContainText(lobbyText);
    await expect(page.locator(".chat-notice").filter({ hasText: "Bình đã vào phòng" })).toHaveCount(1);
    const phrase = "<img src=x> Chào bạn";
    await send(page, phrase);
    await expect(phone.locator("#chat-toggle b")).toHaveText("1");
    await phone.locator("#chat-toggle").click();
    await expect(phone.locator("#chat-log")).toContainText(phrase);
    await expect(phone.locator("#chat-log img")).toHaveCount(0);
    expect(await fits(phone)).toBe(true);
    await page.locator("#chat-input").fill("Nháp");
    await click(page, "Phóng to trò chuyện");
    await click(page, "Đóng trò chuyện");
    await expect(chat).toBeHidden();
    await send(phone, "Đã vào phòng");
    await expect(page.locator("#chat-toggle b")).toHaveText("1");
    await page.locator("#chat-toggle").click();
    await expect(page.locator("#chat-toggle b")).toBeHidden();
    await expect(page.locator("#chat-log")).toContainText("Đã vào phòng");
    await expect(page.locator("#chat-input")).toHaveValue("Nháp");
    await phone.reload();
    await expect(phone.locator("#chat-toggle")).toContainText("Thảo luận");
    await phone.locator("#chat-toggle").click();
    await expect(phone.locator(".chat-line")).toHaveCount(2);
    await expect(phone.locator(".chat-notice").filter({ hasText: "Bình đã vào phòng" })).toHaveCount(1);
    // Mô phỏng phút cuối trên giao diện. Nút xác nhận vẫn gửi lệnh thật tới máy chủ thử nghiệm.
    await expect(phone.locator("#chat-stay")).toBeHidden();
    await phone.locator("#stay").evaluate((el) => {
      el.dataset.expires = String(Date.now() + 30000);
    });
    await click(phone, "Tôi vẫn ở đây trong chat");
    await expect(phone.locator("#chat-stay")).toBeHidden();
    await expect(phone.locator("#chat")).toBeVisible();
    if (browserName === "chromium") {
      await page.setViewportSize({ width: 1200, height: 510 });
      for (let i = 1; i <= 4; i++) await send(phone, `Gợi ý ${i}. ${"Mọi người nghĩ sao? ".repeat(10)}`);
      await expect(page.locator(".chat-line")).toHaveCount(6);
      const log = page.locator("#chat-log");
      const line = page.locator(".chat-line").nth(1);
      await line.evaluate((el) => {
        if (el instanceof HTMLElement && el.parentElement) el.parentElement.scrollTop = el.offsetTop + 3;
      });
      const offset = () => line.evaluate((el) => (el as HTMLElement).offsetTop - (el.parentElement?.scrollTop ?? 0));
      expect(await offset()).toBe(-3);
      await click(page, "Phóng to trò chuyện");
      expect(await offset()).toBe(-3);
      await click(page, "Đóng trò chuyện");
      await send(phone, "Tin mới khi đang đọc");
      await expect(page.locator("#chat-toggle b")).toHaveText("1");
      await page.locator("#chat-toggle").click();
      expect(await offset()).toBe(-3);
      await page.locator("#chat-latest").click();
      expect(await log.evaluate((el) => el.scrollHeight - el.scrollTop - el.clientHeight)).toBeLessThan(2);
    }
    await click(phone, "Đóng trò chuyện");
    await click(phone, "Rời phòng");
    await expect(page.locator(".chat-notice").filter({ hasText: "Bình đã rời phòng" })).toHaveCount(1);
    await expect(page.locator("#chat-input")).toHaveValue("Nháp");
    await click(page, "Rời phòng");
    await expect(page.locator(".chat-notice")).toHaveCount(0);
    await expect(page.locator("#chat-log")).toContainText(lobbyText);
    await expect(page.locator("#chat-log")).not.toContainText(phrase);
    await expect(page.locator("#chat-input")).toHaveValue("");
  } finally {
    if (await phone.locator("#chat-close").isVisible()) await click(phone, "Đóng trò chuyện");
    for (const p of [phone, page]) if (await p.locator(".number").isVisible()) await click(p, "Rời phòng");
    await phone.close();
  }
});
test("phòng có mã, nhắc riêng người đến lượt, khán giả, quản lý chủ phòng và bỏ phiếu", async ({
  browser,
  page,
  browserName,
}) => {
  await trackBuzz(page);
  await page.goto(url);
  await page.locator("#nickname").fill("An");
  await click(page, "Tạo phòng");
  await page.locator("#confirm-create").click();
  const code = ((await page.locator(".number").textContent()) ?? "").split(" ").at(-1);
  expect(code).toMatch(/^61\d\d$/);
  const others: Page[] = [];
  try {
    for (const n of ["Bình", "Chi", "Dũng", "Khán giả"]) {
      const p = await browser.newPage({ reducedMotion: "reduce" });
      others.push(p);
      await trackBuzz(p);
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
    // Ba người chơi và khán giả đều bật nhắc. Người chơi thứ tư giữ mặc định tắt.
    await expect(page.locator(".chat-notice").filter({ hasText: "Khán giả đã vào phòng" })).toHaveCount(1);
    const viewers = [...players, spectator];
    const counts = viewers.map(() => 0);
    await Promise.all(
      viewers.map(async (p, i) => {
        if (i === 3) return;
        await click(p, "Nhắc lượt");
        await p.locator("#turn-buzz").check();
        await click(p, "Đóng nhắc lượt");
      }),
    );
    await expect(page.getByRole("button", { name: "Sẵn sàng", exact: true })).toHaveCount(0);
    await expect(page.locator("#start-match")).toBeEnabled();
    await click(page, "Bắt đầu");
    await expect(spectator.getByRole("heading", { name: "Đang quan sát" })).toBeVisible();
    await expect(spectator.locator("#secret")).toHaveCount(0);
    await expect(spectator.locator("#voice")).toBeHidden();
    const hands = await Promise.all(
      players.map(async (p) => {
        await click(p, "Lật thẻ");
        await expect(p.locator("#secret .role-summary")).toHaveText("4 người chơi · 3 Dân · 1 Gián điệp · 0 Mr. White");
        const word = await p.locator("#secret strong").textContent();
        await click(p, "Đã nhớ");
        return word;
      }),
    );
    await expect(spectator.locator("#chat-input")).toBeDisabled();
    await page.locator("#chat-input").fill("Chú ý mô tả của mỗi người nhé");
    const turn = await page.locator("#table").getAttribute("data-turn");
    await page.locator("#chat-input").press("Enter");
    for (const p of [...players, spectator]) await expect(p.locator("#chat-log")).toContainText("Chú ý mô tả");
    await expect(page.locator("#table")).toHaveAttribute("data-turn", turn ?? "");
    await page.locator(".room-tools summary").click();
    await expect(page.getByRole("button", { name: "Hẹn mời ra" })).toHaveCount(3);
    const suspect = hands.findIndex((w) => hands.filter((x) => x === w).length === 1);
    expect(suspect).toBeGreaterThanOrEqual(0);
    const names = ["An", "Bình", "Chi", "Dũng"];
    const mobile = others[0];
    if (!mobile) throw new Error("Thiếu người chơi trên điện thoại");
    await mobile.setViewportSize({ width: 360, height: 760 });
    let reloaded = false;
    for (let i = 0; i < 4; i++) {
      await expect
        .poll(
          async () => (await Promise.all(players.map((p) => p.locator("#clue").isVisible()))).filter(Boolean).length,
        )
        .toBe(1);
      const active = (await Promise.all(players.map((p) => p.locator("#clue").isVisible()))).indexOf(true);
      const p = players[active];
      if (!p) throw new Error("Thiếu người mô tả");
      if (active !== 3) counts[active] = 1;
      expect(await Promise.all(viewers.map(buzzCount))).toEqual(counts);
      if (!reloaded && active !== 3 && browserName === "chromium") {
        reloaded = true;
        await p.reload();
        await click(p, "Xem sau");
        await expect(p.locator("#clue")).toBeVisible();
        expect(await buzzCount(p)).toBe(1);
      }
      if (p === mobile) {
        await p.locator("#chat-toggle").click();
        await click(p, "Phóng to trò chuyện");
        await expect(p.locator("#chat-phase")).toHaveText("Đến lượt bạn");
        await click(p, "Về bàn");
        await expect(p.locator("#clue")).toBeFocused();
      }
      await p.locator("#clue").fill(`Mô tả số ${i}`);
      await click(p, "Gửi mô tả");
      await expect(p.locator("#clue")).not.toBeVisible();
    }
    await expect(page.locator("#phase-alert")).toContainText("Cùng thảo luận");
    await expect(mobile.locator(".phase-cue")).toHaveCSS("animation-name", "none");
    await expect(spectator.locator(".ready-count")).toHaveText("0/4 người đã sẵn sàng");
    await expect(spectator.locator("#ready-to-vote")).toHaveCount(0);
    await expect(page.locator("button.pick")).toHaveCount(0);
    await expect(page.locator(".ready-flag")).toHaveCount(4);
    await click(page, "Sẵn sàng bỏ phiếu");
    await expect(page.locator("#ready-to-vote")).toBeDisabled();
    await expect(spectator.locator(".confirmed")).toHaveCount(1);
    await page.reload();
    await expect(page.locator("#secret")).toHaveCount(0);
    await expect(page.locator("#ready-to-vote")).toBeDisabled();
    expect(await fits(mobile)).toBe(true);
    await mobile.locator("#chat-toggle").click();
    await click(mobile, "Phóng to trò chuyện");
    await expect(mobile.locator("#chat-phase")).toHaveText("Thảo luận");
    await expect(mobile.locator("#chat-count")).toHaveText("1/4");
    await mobile.locator("#chat-input").fill("Gợi ý nào lạ nhất?");
    await mobile.locator("#chat-input").press("Enter");
    await expect(page.locator("#chat-log")).toContainText("Gợi ý nào lạ nhất?");
    await mobile.locator("#chat-input").fill("Nháp trong phòng");
    await click(mobile, "Sẵn sàng bỏ phiếu trong chat");
    await expect(mobile.locator("#chat-count")).toHaveText("2/4");
    await expect(mobile.locator("#chat-ready")).toBeHidden();
    await click(players[2] as Page, "Sẵn sàng bỏ phiếu");
    await expect(page.locator(".ready-count")).toHaveText("3/4 người đã sẵn sàng");
    await expect(page.locator("button.pick")).toHaveCount(0);
    await click(players[3] as Page, "Sẵn sàng bỏ phiếu");
    await expect(page.locator("#phase-alert")).toContainText("Bắt đầu bỏ phiếu");
    await expect(mobile.locator("#chat-phase")).toHaveText("Bỏ phiếu");
    await expect(mobile.locator("#chat-clock")).toHaveText(/^\d+s$/);
    await expect(mobile.locator("#chat-input")).toHaveValue("Nháp trong phòng");
    await mobile.getByRole("button", { name: "Đi bỏ phiếu" }).press("Enter");
    await expect(mobile.locator("#chat")).toBeHidden();
    await expect(mobile.locator("button.pick:enabled").first()).toBeFocused();
    await expect(spectator.locator("button.pick")).toHaveCount(0);
    await expect(page.locator(".ready-flag")).toHaveCount(0);
    await expect(page.getByRole("button", { name: "Chốt phiếu" })).toHaveCount(0);
    await expect(
      page.locator(".chat-notice").filter({ hasText: "4 người chơi · 3 Dân · 1 Gián điệp · 0 Mr. White" }),
    ).toHaveCount(1);
    await click(page, "Bầu Bình");
    await expect(page.locator(".submitted")).toContainText("1/4");
    await expect(mobile.locator("button.pick[aria-pressed=true]")).toHaveCount(0);
    await click(page, "Bầu Chi");
    await expect(page.locator(".choice-status")).toContainText("Đã bầu Chi");
    await expect(page.locator(".submitted")).toContainText("1/4");
    await click(page, "Hủy bầu Chi");
    await expect(page.locator(".submitted")).toContainText("0/4");
    await Promise.all(
      players.map(async (p, i) => {
        const candidate = names[i === suspect ? (i + 1) % 4 : suspect] ?? "";
        await click(p, `Bầu ${candidate}`);
      }),
    );
    await expect(page.locator(".submitted")).toContainText("4/4");
    for (const p of players) {
      await expect(p.getByText("Phe dân thắng")).toBeVisible({ timeout: 32_000 });
      await expect(p.locator(".agents")).toContainText(names[suspect] ?? "");
    }
    await expect(spectator.locator(".welcome")).toBeVisible();
    expect(await Promise.all(viewers.map(buzzCount))).toEqual([1, 1, 1, 0, 0]);
    await expect(spectator.locator(".words")).toHaveCount(0);
  } finally {
    for (const p of [...others, page]) {
      if (await p.locator("#secret").isVisible()) await p.keyboard.press("Escape");
      if (await p.locator("#chat-close").isVisible()) await click(p, "Đóng trò chuyện");
      if (await p.locator(".number").isVisible()) await click(p, "Rời phòng");
      if (p !== page) await p.close();
    }
  }
});

test("chuyển chủ sau 45 giây, chủ mới bắt đầu ngay và sẵn sàng lại sau ván", async ({ page, browser, browserName }) => {
  test.skip(browserName !== "chromium", "Dùng đồng hồ máy chủ thật một lần");
  test.setTimeout(125_000);
  const b = await browser.newPage({ viewport: { width: 390, height: 844 } });
  const c = await browser.newPage({ viewport: { width: 360, height: 740 } });
  const group = [page, b, c];
  try {
    await page.goto(url);
    await page.locator("#nickname").fill("An");
    await click(page, "Tạo phòng");
    await page.locator("#private").check();
    await page.locator("#confirm-create").click();
    await expect(page.locator(".privacy")).toHaveText("Riêng tư");
    for (const p of [b, c]) {
      await page.locator("#share").click();
      await page.locator("#invite-player").click();
      await expect(page.locator("#invite-url")).toBeVisible();
      const link = await page.locator("#invite-url").inputValue();
      await click(page, "Đóng lời mời");
      await p.goto(link);
      await expect(p.locator("#private-notice")).toBeVisible();
      await p.locator("#nickname").fill(p === b ? "Bình" : "Chi");
      await p.locator("#join-form button").click();
      await expect(p.locator(".number")).toBeVisible();
    }
    const next = await startAfterHandover(page, b, c);
    for (const p of group) await click(p, "Xem sau");
    await click(next, "Xin dừng ván");
    for (const p of group) if (p !== next) await click(p, "Đồng ý");
    await expect(next.locator("#start-match")).toBeDisabled();
    await expect(next.locator("#start-left")).toHaveCount(0);
    for (const p of group) if (p !== next) await click(p, "Sẵn sàng");
    await expect(next.locator("#start-match")).toBeEnabled();
    await expect(next.locator("#start-left")).toBeVisible();
    await click(page, "Rời phòng");
    await expect(next.locator("#start-match")).toBeDisabled();
    await expect(next.locator("#start-left")).toHaveCount(0);
  } finally {
    for (const p of group) {
      if (await p.locator("dialog[open]").isVisible()) await p.keyboard.press("Escape");
      if (await p.locator("#chat-close").isVisible()) await p.locator("#chat-close").click();
      if (await p.locator(".number").isVisible()) await click(p, "Rời phòng");
      if (p !== page) await p.close();
    }
  }
});

test("sáu người nhận đúng cơ cấu, Mr. White bị loại đoán từ và thắng riêng", async ({ page, browser, browserName }) => {
  test.skip(browserName !== "chromium", "Dùng sáu phiên khách độc lập");
  await playWhiteRound(browser, page, url);
});

test.describe("Thoại trong phòng", () => {
  test("rời lúc hỏi quyền và nối lại sau mất mạng không tự thu âm", async ({ page, browser, browserName }) => {
    test.skip(browserName !== "chromium", "Dùng thiết bị âm thanh mô phỏng của Chromium");
    const other = await browser.newPage({ viewport: { width: 360, height: 780 } });
    type Controls = Window & { release: () => void; drop: () => void };
    try {
      await Promise.all([page, other].map(observeAudio));
      await other.addInitScript(() => {
        const controls = window as unknown as Controls;
        const open = navigator.mediaDevices.getUserMedia.bind(navigator.mediaDevices);
        navigator.mediaDevices.getUserMedia = async (constraints) => {
          navigator.mediaDevices.getUserMedia = open;
          await new Promise<void>((resolve) => {
            controls.release = resolve;
          });
          return open(constraints);
        };
        window.WebSocket = class extends WebSocket {
          constructor(...args: ConstructorParameters<typeof WebSocket>) {
            super(...args);
            controls.drop = () => this.close(4000);
          }
        };
      });
      await page.goto(url);
      await page.locator("#nickname").fill("Lâm");
      await click(page, "Tạo phòng");
      await page.locator("#confirm-create").click();
      const code = (await page.locator(".number").textContent())?.slice(-4);
      await other.goto(`${url}#room=${code}`);
      await other.locator("#nickname").fill("Hồng");
      await click(other, "Tham gia");
      await click(page, "Bật thoại");
      await click(other, "Bật thoại");
      await expect(other.locator("#mic-hint")).toContainText("Cho phép");
      await click(other, "Rời thoại");
      await other.evaluate(() => (window as unknown as Controls).release());
      await expect.poll(() => other.evaluate(() => (window as unknown as Probe).tracks.length)).toBe(1);
      await expect.poll(() => audioState(other)).toMatchObject({ live: 0, open: 0 });
      await click(other, "Bật thoại");
      await expect.poll(async () => (await audioState(other)).packets).toBeGreaterThan(2);
      await expect.poll(async () => (await audioState(page)).packets).toBeGreaterThan(2);
      if (process.env.BZN_VOICE_SOCKET === "1") {
        await expect(page.locator("[data-silence]")).toHaveText("Đang nói");
        await page.locator("[data-silence]").click();
        await expect(page.locator("[data-silence]")).toHaveText("Đã ẩn tiếng");
        await page.locator("[data-silence]").click();
      }
      await other.evaluate(() => (window as unknown as Controls).drop());
      await expect.poll(() => audioState(other)).toMatchObject({ live: 0, open: 0 });
      await expect(other.locator("#online")).toHaveClass("ok");
      await expect(other.locator("#call")).toBeVisible();
      await expect(page.locator("#voice")).toHaveAttribute("data-connected", "0");
      expect((await audioState(other)).live).toBe(0);
      await click(other, "Bật thoại");
      await expect(page.locator("#voice")).toHaveAttribute("data-connected", "1");
      await expect.poll(async () => (await audioState(other)).live).toBe(1);
      await click(other, "Rời phòng");
      await expect.poll(() => audioState(other)).toMatchObject({ live: 0, open: 0 });
    } finally {
      await other.close();
      if (await page.locator(".number").isVisible()) await click(page, "Rời phòng");
    }
  });

  test("gọi hai chiều, từ chối quyền, bật tắt mic, rời và bị mời ra", async ({ browser, browserName, page }) => {
    test.skip(
      browserName !== "chromium" && process.env.BZN_VOICE_SOCKET !== "1",
      "Thiết bị WebRTC mô phỏng của Chromium",
    );
    const other = await browser.newPage();
    const pages = [page, other];
    try {
      await Promise.all(pages.map(browserName === "chromium" ? observeAudio : observeTone));
      await page.goto(url);
      await page.locator("#nickname").fill("Linh");
      await click(page, "Tạo phòng");
      await page.locator("#confirm-create").click();
      const code = ((await page.locator(".number").textContent()) ?? "").split(" ").at(-1);
      await other.goto(`${url}#room=${code}`);
      await other.locator("#nickname").fill("Sơn");
      await click(other, "Tham gia");
      for (const p of pages) {
        await expect(p.locator("#call")).toBeVisible();
        await expect(p.locator("#probe-mic")).toHaveCount(0);
        expect((await audioState(p)).live).toBe(0);
      }
      await click(page, "Bật thoại");
      await expect(page.locator("#mic")).toHaveAttribute("aria-label", "Tắt mic");
      await expect.poll(async () => (await audioState(page)).live).toBe(1);
      await expect(page.locator("#voice")).toHaveAttribute("data-connected", "0");
      await other.evaluate(() => {
        const devices = navigator.mediaDevices;
        const open = devices.getUserMedia;
        devices.getUserMedia = async () => {
          devices.getUserMedia = open;
          throw new DOMException("Quyền mic", "NotAllowedError");
        };
      });
      await click(other, "Bật thoại");
      await Promise.all(pages.map((p) => expect(p.locator("#voice")).toHaveAttribute("data-connected", "1")));
      await expect(other.locator("#mic-hint")).toContainText("Mic bị chặn");
      expect((await audioState(other)).live).toBe(0);
      await expect.poll(async () => (await audioState(other)).packets).toBeGreaterThan(1);
      await click(other, "Bật mic");
      for (const p of pages) {
        await expect.poll(async () => (await audioState(p)).packets).toBeGreaterThan(2);
        const received = await audioState(p);
        expect(received.packets).toBeGreaterThan(0);
        expect(received.live).toBe(1);
        if (process.env.BZN_TEST_VOICE_RELAY === "1") expect(received.route).toBe("relay");
        console.log("Âm thanh nhận được", received);
        if (process.env.BZN_VOICE_SOCKET === "1") expect(received.route).toBe("socket");
        if (received.route !== "socket")
          expect(
            await p.locator("audio").evaluate((a) => a instanceof HTMLAudioElement && !a.paused && a.currentTime > 0),
          ).toBe(true);
      }
      await page.setViewportSize({ width: 360, height: 780 });
      await page.locator("#chat-toggle").click();
      await click(page, "Phóng to trò chuyện");
      await expect(page.locator("#chat #mic")).toBeVisible();
      await click(page, "Tắt mic");
      expect((await audioState(page)).live).toBe(0);
      await click(page, "Đóng trò chuyện");
      await expect(page.locator("#voice #mic")).toHaveAttribute("aria-pressed", "false");
      await expect(page.locator("#voice")).toHaveAttribute("data-connected", "1");
      await page.setViewportSize({ width: 1280, height: 800 });
      await click(other, "Tắt loa");
      await expect(other.locator("#sound")).toHaveAttribute("aria-pressed", "false");
      expect((await audioState(other)).live).toBe(1);
      if ((await audioState(other)).route !== "socket")
        await expect(other.locator("audio")).toHaveJSProperty("muted", true);
      await click(page, "Bật mic");
      const before = (await audioState(other)).packets;
      await expect.poll(async () => (await audioState(page)).live).toBe(1);
      if ((await audioState(other)).route === "socket") {
        await page.waitForTimeout(500);
        expect((await audioState(other)).packets).toBe(before);
      }
      await click(other, "Bật loa");
      await expect.poll(async () => (await audioState(other)).packets).toBeGreaterThan(before + 1);
      await click(other, "Rời thoại");
      await expect.poll(() => audioState(other)).toMatchObject({ open: 0, live: 0 });
      await expect(page.locator("audio")).toHaveCount(0);
      await click(other, "Bật thoại");
      await expect(other.locator("#voice")).toHaveAttribute("data-connected", "1");
      await expect.poll(async () => (await audioState(other)).live).toBe(1);
      await click(page, "Mời ra");
      await expect(other.locator("#home")).toBeVisible();
      await expect.poll(() => audioState(other)).toMatchObject({ open: 0, live: 0 });
      await expect(page.locator("audio")).toHaveCount(0);
    } finally {
      await other.close();
      if (await page.locator(".number").isVisible()) await click(page, "Rời phòng");
    }
  });
});

if (process.env.BZN_TEST_VOICE_FULL === "1") {
  test("đủ mười hai ghế, nhận 132 luồng âm thanh và giữ thoại khi bắt đầu trận", async ({
    page,
    browser,
    browserName,
  }) => {
    test.setTimeout(180_000);
    test.skip(browserName !== "chromium", "Thiết bị mô phỏng của Chromium");
    const peers: Page[] = [page];
    try {
      let link = url;
      for (let i = 0; i < 12; i++) {
        const p = i === 0 ? page : await browser.newPage();
        if (i) peers.push(p);
        await observeAudio(p);
        await p.setViewportSize({ width: 360, height: 800 });
        await p.goto(link);
        await p.locator("#nickname").fill(`Thành viên ${i + 1}`);
        await click(p, i === 0 ? "Tạo phòng" : "Tham gia");
        if (i === 0) await p.locator("#confirm-create").click();
        const code = ((await p.locator(".number").textContent()) ?? "").split(" ").at(-1);
        link = `${url}#room=${code}`;
      }
      await Promise.all(peers.map((p) => click(p, "Bật thoại")));
      await Promise.all(
        peers.map((p) => expect(p.locator("#voice")).toHaveAttribute("data-connected", "11", { timeout: 45_000 })),
      );

      const stats = async (p: Page) =>
        p.evaluate(async () => {
          const speakers = (window as unknown as Probe).speakers;
          if (speakers.size) return { voices: [...speakers.values()].filter((n) => n >= 2).length, relay: 0 };
          const pcs = (window as unknown as Probe).links.filter((pc) => pc.connectionState === "connected");
          let voices = 0,
            relay = 0;
          await Promise.all(
            pcs.map(async (pc) => {
              const all = await pc.getStats();
              all.forEach((s) => {
                if (
                  s.type === "inbound-rtp" &&
                  s.kind === "audio" &&
                  s.totalAudioEnergy > 0.0001 &&
                  s.packetsReceived > 10
                )
                  voices++;
                if (s.type === "transport" && s.selectedCandidatePairId) {
                  const pair = all.get(s.selectedCandidatePairId);
                  const source = all.get(pair.localCandidateId);
                  if (source.candidateType === "relay" && pc.getConfiguration().iceTransportPolicy === "relay") relay++;
                  else
                    console.log(
                      "Tuyến được chọn",
                      source.candidateType,
                      all.get(pair.remoteCandidateId)?.candidateType,
                      pc.getConfiguration().iceTransportPolicy,
                    );
                }
              });
            }),
          );
          return { voices, relay };
        });
      const total = async () => Promise.all(peers.map(stats));
      await expect
        .poll(async () => (await total()).reduce((sum, p) => sum + p.voices, 0), { timeout: 30000 })
        .toBe(132);
      await Promise.all(peers.slice(1).map((p) => click(p, "Sẵn sàng")));
      await click(page, "Bắt đầu");
      await Promise.all(peers.map((p) => click(p, "Xem sau")));
      for (const p of peers) {
        expect(await fits(p)).toBe(true);
        await expect(p.locator("#voice")).toHaveAttribute("data-connected", "11");
      }
      const result = await total();
      console.log("Mười hai ghế trong trận", result);
      for (const endpoint of result) {
        expect(endpoint.voices).toBe(11);
        if (process.env.BZN_TEST_VOICE_RELAY === "1") expect(endpoint.relay).toBe(11);
      }
      await Promise.all(peers.map((p) => click(p, "Rời thoại")));
      for (const p of peers) expect(await audioState(p)).toMatchObject({ open: 0, live: 0 });
    } finally {
      await Promise.all(peers.slice(1).map((p) => p.close()));
    }
  });
}

test("sảnh công khai, chọn phòng, lọc, đếm ghế và vào xem", async ({ page, browser }) => {
  const guest = await browser.newPage({ viewport: { width: 360, height: 760 } });
  const viewer = await browser.newPage();
  try {
    await page.goto(url);
    await page.locator("#nickname").fill("Lan <img>");
    await page.locator("#create").click();
    await expect(page.locator('input[value="public"]')).toBeChecked();
    await page.locator("#confirm-create").click();
    const code = ((await page.locator(".number").textContent()) ?? "").slice(-4);
    const row = `[data-room="${code}"]`;
    await guest.goto(url);
    await expect(guest.locator(row)).toContainText("Lan <img>");
    await expect(guest.locator(`${row} img`)).toHaveCount(0);
    await expect(guest.locator(`${row} .seat-count`)).toHaveText("1/12");
    await click(guest, "Đang chơi");
    await expect(guest.locator(row)).toHaveCount(0);
    await click(guest, "Còn chỗ");
    expect(await fits(guest)).toBe(true);
    await guest.locator(`${row} .primary`).click();
    await expect(guest.locator(".number")).toContainText(code);
    await viewer.goto(url);
    await expect(viewer.locator(`${row} .seat-count`)).toHaveText("2/12");
    await viewer.locator(`${row} .bare`).click();
    await expect(viewer.locator(".welcome")).toContainText("Bạn là khán giả");
    await expect(viewer.locator("#chat-input")).toBeDisabled();
    await click(viewer, "Rời phòng");
    await click(guest, "Rời phòng");
    await click(page, "Rời phòng");
    await expect(viewer.locator(row)).toHaveCount(0);
  } finally {
    await guest.close();
    await viewer.close();
  }
});

test("sảnh tự đồng bộ sau hai chu kỳ mất thông báo khi vẫn trực tuyến", async ({ page, browser, browserName }) => {
  test.skip(browserName !== "chromium", "Dùng hai chu kỳ 30 giây thật một lần");
  test.setTimeout(120_000);
  const reader = await browser.newPage({ viewport: { width: 390, height: 844 } });
  const reads: number[] = [];
  let dropped = 0,
    delivered = 0,
    connections = 0,
    silent = true;
  // Giữ nguyên yêu cầu, phản hồi và nhịp kết nối. Chỉ bỏ tín hiệu danh mục đến máy đang xem sảnh.
  await reader.routeWebSocket("**/ws", (ws) => {
    connections++;
    const server = ws.connectToServer();
    ws.onMessage((bytes) => {
      if (typeof bytes !== "string") {
        const frame = fromBinary(EnvelopeSchema, bytes);
        if (
          frame.op === SystemOp.LOBBY_LIST &&
          fromBinary(LobbyListRequestSchema, frame.body).publicModuleId === "spy"
        ) {
          reads.push(performance.now());
        }
      }
      server.send(bytes);
    });
    server.onMessage((bytes) => {
      if (typeof bytes !== "string" && fromBinary(EnvelopeSchema, bytes).op === SystemOp.DIRECTORY_CHANGED) {
        if (silent) {
          dropped++;
          return;
        }
        delivered++;
      }
      ws.send(bytes);
    });
  });
  try {
    await page.goto(url);
    await expect(page.locator("#online")).toHaveClass("ok");
    await reader.goto(url);
    await expect(reader.locator("#room-count")).toBeVisible();
    expect(reads).toHaveLength(1);
    await page.locator("#create").click();
    await page.locator("#confirm-create").click();
    const code = ((await page.locator(".number").textContent()) ?? "").slice(-4);
    const row = reader.locator(`[data-room="${code}"]`);
    await expect.poll(() => dropped).toBeGreaterThan(0);
    await expect(row).toHaveCount(0);
    await expect(row.locator(".seat-count")).toHaveText("1/12", { timeout: 38_000 });
    expect(reads).toHaveLength(2);
    const prior = dropped;
    await click(page, "Rời phòng");
    await expect.poll(() => dropped).toBeGreaterThan(prior);
    await expect(row).toHaveCount(1);
    await expect(row).toHaveCount(0, { timeout: 38_000 });
    expect(reads).toHaveLength(3);
    const intervals = reads.slice(1).map((at, i) => Math.round(at - (reads[i] ?? 0)));
    for (const ms of intervals) expect(ms).toBeGreaterThanOrEqual(29_500);
    expect(delivered).toBe(0);
    silent = false;
    await page.locator("#create").click();
    await page.locator("#confirm-create").click();
    const next = ((await page.locator(".number").textContent()) ?? "").slice(-4);
    await expect(reader.locator(`[data-room="${next}"] .seat-count`)).toHaveText("1/12");
    expect(delivered).toBeGreaterThan(0);
    expect(reads).toHaveLength(4);
    expect(connections).toBe(1);
    await expect(reader.locator("#online")).toHaveClass("ok");
    console.log("NH05_SILENCE", { dropped, intervals, reads: reads.length, connections });
    await click(page, "Rời phòng");
  } finally {
    await reader.close();
  }
});

test("phòng riêng, mã không đủ, vé dùng một lần đúng vai trò và không lưu khóa", async ({ page, browser }) => {
  const player = await browser.newPage();
  const viewer = await browser.newPage({ viewport: { width: 360, height: 740 } });
  const invite = async (role: string) => {
    await page.locator("#share").click();
    await page.locator(`#invite-${role}`).click();
    await expect(page.locator("#invite-url")).toBeVisible();
    const link = await page.locator("#invite-url").inputValue();
    await click(page, "Đóng lời mời");
    return link;
  };
  try {
    await page.goto(url);
    await page.locator("#create").click();
    await page.locator("#private").check();
    await page.locator("#confirm-create").click();
    await expect(page.locator(".privacy")).toHaveText("Riêng tư");
    const code = ((await page.locator(".number").textContent()) ?? "").slice(-4);
    await viewer.goto(url);
    await expect(viewer.locator("#room-count")).toBeVisible();
    await expect(viewer.locator(`[data-room="${code}"]`)).toHaveCount(0);
    await viewer.locator("#show-code").click();
    await viewer.locator("#code").fill(code);
    await click(viewer, "Tham gia");
    await expect(viewer.locator("#entry [role=alert]")).toContainText("liên kết mời");
    await viewer.locator("#back").click();
    const watch = await invite("observer");
    await viewer.goto(watch);
    await expect(viewer.locator("#private-notice")).toBeVisible();
    expect(await fits(viewer)).toBe(true);
    expect(new URL(viewer.url()).hash).toBe("");
    await expect(viewer.locator("#observer")).toBeHidden();
    await click(viewer, "Tham gia");
    await expect(viewer.locator(".welcome")).toContainText("Bạn là khán giả");
    await expect(viewer.locator("#share")).toHaveCount(0);
    const inviteKey = new URLSearchParams(new URL(watch).hash.slice(1)).get("key");
    expect(inviteKey).toBeTruthy();
    expect(await viewer.evaluate((key) => JSON.stringify(sessionStorage).includes(key), String(inviteKey))).toBe(false);
    await player.goto(watch);
    await click(player, "Tham gia");
    await expect(player.locator("#entry [role=alert]")).toContainText("đã dùng");
    await player.locator("#back").click();
    const play = await invite("player");
    await player.goto(play);
    await click(player, "Tham gia");
    await expect(player.locator(".privacy")).toHaveText("Riêng tư");
    await click(player, "Sẵn sàng");
    await expect(page.locator(".welcome")).toContainText("Cần thêm 1 người");
    await expect(page.locator("#start-match")).toBeDisabled();
    await expect(page.locator("#start-left")).toHaveCount(0);
    await viewer.reload();
    await expect(viewer.locator(".welcome")).toContainText("Bạn là khán giả");
  } finally {
    for (const p of [viewer, player, page]) if (await p.locator(".number").isVisible()) await click(p, "Rời phòng");
    await player.close();
    await viewer.close();
  }
});
