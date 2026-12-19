import { execFileSync } from "node:child_process";
import { mkdtempSync, readFileSync, rmSync } from "node:fs";
import { createServer } from "node:http";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { fileURLToPath } from "node:url";
import { create, toBinary } from "@bufbuild/protobuf";
import { createActionId } from "@bzn/net";
import { Currency, RoundBetRequestSchema, RoundOp } from "@bzn/protocol";
import { expect, type Page, test } from "@playwright/test";
import { Harness, makeClient } from "../../net/test-integration/support/harness.js";
import type { connect } from "./session.js";

type Session = Awaited<ReturnType<typeof connect>>;
type Ticket = ReturnType<Session["invitation"]>;
declare global {
  interface Window {
    Demo: { connect: typeof connect };
    sample: Session;
  }
}

const repo = fileURLToPath(new URL("../../../../", import.meta.url));
const css = readFileSync(new URL("../example/word-chain.css", import.meta.url), "utf8");
let h: Harness;
let origin = "";
const web = createServer((req, res) => {
  if (req.headers.host !== new URL(origin).host || req.method !== "GET") return res.writeHead(403).end();
  if (req.url === "/health") return res.writeHead(200).end("ok");
  if (req.url !== "/demo") return res.writeHead(404).end();
  res
    .writeHead(200, { "Content-Type": "text/html; charset=utf-8", "Cache-Control": "no-store" })
    .end('<!doctype html><html lang="vi"><meta charset="utf-8"><body></body></html>');
});
let script = "";
let scratch: string;
test.beforeAll(async () => {
  test.setTimeout(300000);
  execFileSync("ss", ["-ltnpH"]);
  const { build } = await import("vite");
  const built = await build({
    configFile: false,
    logLevel: "error",
    build: {
      write: false,
      lib: { entry: fileURLToPath(new URL("./session.ts", import.meta.url)), name: "Demo", formats: ["iife"] },
    },
  });
  const output = Array.isArray(built) ? built[0] : built;
  if (!output || !("output" in output)) throw new Error("Thiếu gói trình duyệt");
  const bundle = output.output.find((c) => c.type === "chunk");
  if (bundle?.type !== "chunk") throw new Error("Thiếu mã trình duyệt");
  script = bundle.code;
  scratch = mkdtempSync(join(tmpdir(), "nhip-words-"));
  execFileSync("./gradlew", ["--max-workers=2", ":server:engine:bzn-archetypes:jar"], { cwd: repo });
  execFileSync(
    "bash",
    ["tools/sdk/example/build.sh", "server/engine/bzn-archetypes/build/libs/bzn-archetypes.jar", scratch],
    { cwd: repo },
  );
  h = await Harness.start("round", 6, 0, 1, 1, 0, 1, {
    jar: join(scratch, "word-chain.jar"),
    moduleId: "word-chain",
    capacity: 4,
  });
  execFileSync("ss", ["-ltnpH"]);
  await new Promise<void>((resolve, reject) => {
    web.once("error", reject);
    web.listen(0, "127.0.0.1", resolve);
  });
  const address = web.address();
  if (!address || typeof address === "string" || address.address !== "127.0.0.1") throw new Error("Cổng thử sai");
  origin = `http://127.0.0.1:${address.port}`;
  await expect
    .poll(async () => {
      const ports = execFileSync("ss", ["-ltnpH"], { encoding: "utf8" });
      return (
        ports
          .split("\n")
          .some((line) => line.includes(`127.0.0.1:${address.port} `) && line.includes(`pid=${process.pid},`)) &&
        (await fetch(`${origin}/health`)).status === 200
      );
    })
    .toBe(true);
});
test.afterAll(async () => {
  try {
    if (web.listening) await new Promise<void>((resolve) => web.close(() => resolve()));
    await h?.stop();
  } finally {
    if (scratch) rmSync(scratch, { recursive: true, force: true });
  }
});

async function open(page: Page, id: number, room = 0n, ticket?: Ticket, reconnect = false) {
  page.setDefaultTimeout(10000);
  await page.setViewportSize({ width: id % 2 ? 360 : 390, height: 780 });
  await page.goto(`${origin}/demo`);
  await page.addStyleTag({ content: css });
  await page.addScriptTag({ content: script });
  const url = h.url((id % 2 === 1) !== reconnect ? "A" : "B");
  const token = await h.token(id);
  await page.evaluate(
    async ({ url, token, id, room, ticket }) => {
      window.sample = await window.Demo.connect(url, token, `Bạn ${id}`, room, ticket);
    },
    { url, token, id, room, ticket },
  );
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true);
  return page.evaluate(() => window.sample.room());
}
const button = (page: Page, name: string) => page.getByRole("button", { name, exact: true });
async function play(page: Page, text: string) {
  await page.getByLabel("Từ tiếp theo").fill(text);
  await button(page, "Nối từ").click();
}
const state = (page: Page) => page.evaluate(() => window.sample.state());

for (const count of [2, 4])
  test(`Nối Từ ${count} người, đổi cổng, giữ hạn và đối chiếu ví`, async ({ browser, page }) => {
    test.setTimeout(120000);
    const { conn } = makeClient(h, 21, [h.url("B")]);
    const guests: Page[] = [];
    try {
      conn.start();
      await expect.poll(() => conn.state, { timeout: 10000 }).toBe("ready");
      const before = await h.roundLedger();
      const balances = await conn.getBalances();
      const room = await open(page, 21);
      for (let i = 1; i < count; i++) {
        const guest = await browser.newPage();
        guests.push(guest);
        const old = await page.evaluate(() => window.sample.invitation()?.invitationId);
        await button(page, "Mời bạn").click();
        await expect
          .poll(async () => await page.evaluate(() => window.sample.invitation()?.invitationId))
          .not.toBe(old);
        const ticket = await page.evaluate(() => window.sample.invitation());
        await open(guest, 21 + i, room, ticket);
        await button(guest, "Sẵn sàng").click();
        await expect(button(guest, "Hủy sẵn sàng")).toBeVisible();
      }
      const two = guests[0];
      if (!two) throw new Error("Thiếu người thứ hai");
      await two.getByLabel("Tin nhắn").fill("Đủ người rồi");
      await button(two, "Gửi tin").click();
      await expect(page.getByLabel("Tin trong phòng")).toContainText("Đủ người rồi");
      await button(page, "Bắt đầu").click();
      await expect(page.getByLabel("Từ tiếp theo")).toBeVisible();
      const start = await state(page);
      expect(start).toMatchObject({ turn: 1n, secret: 0, seats: count, wallet: false });
      await play(page, "cay xanh");
      await expect(page.getByRole("alert")).toContainText("Chưa thực hiện");
      expect(await state(page)).toEqual(start);
      await play(page, "cây xanh");
      await expect(two.getByLabel("Các từ đã nối")).toContainText("cây xanh");
      const next = await state(two);
      expect(next.turn).toBe(2n);
      await two.evaluate(() => window.sample.stop());
      await open(two, 22, room, undefined, true);
      expect(await state(two)).toEqual(next);
      await expect(two.getByLabel("Tin trong phòng")).toContainText("Đủ người rồi");
      expect(await h.roundLedger()).toEqual(before);
      expect(await conn.getBalances()).toEqual(balances);
      if (count === 2) {
        await play(two, "xanh lá");
        await expect(page.getByLabel("Các từ đã nối")).toContainText("xanh lá");
        await expect(page.getByText("Ván đã kết thúc")).toBeVisible({ timeout: 42000 });
        await expect(two.getByText("Ván đã kết thúc")).toBeVisible();
        expect(await h.roundLedger()).toEqual(before);
        expect(await conn.getBalances()).toEqual(balances);
      } else {
        const money = await h.roundRoom();
        await conn.joinRoom(money);
        const actionId = createActionId(conn.serverNow());
        const payload = toBinary(
          RoundBetRequestSchema,
          create(RoundBetRequestSchema, { actionId, round: 1n, amount: 100n, currency: Currency.VIN }),
        );
        await Promise.all([play(two, "xanh lá"), conn.sendAction(RoundOp.BET, money, payload, actionId)]);
        const group = [page, ...guests];
        for (const [i, word] of ["lá cây", "cây bút", "bút chì", "chì màu", "màu xanh"].entries()) {
          const p = group[(i + 2) % 4];
          if (!p) throw new Error("Thiếu người chơi");
          await play(p, word);
        }
        await expect(page.getByText("Ván đã kết thúc")).toBeVisible();
        await expect(page.getByText(/cây xanh → xanh lá → lá cây/)).toBeVisible();
        expect(await h.roundLedger()).toMatchObject({ intents: 1, confirmed: 1, holds: 1, held: 100, errors: 0 });
        expect((await conn.getBalances()).find((b) => b.currency === Currency.VIN)).toMatchObject({
          amount: 900n,
          held: 100n,
        });
      }
      await button(page, "Rời phòng").click();
      await expect(page.locator("h1")).toHaveCount(0);
    } finally {
      conn.stop();
      await Promise.all(guests.map((p) => p.close()));
    }
  });
