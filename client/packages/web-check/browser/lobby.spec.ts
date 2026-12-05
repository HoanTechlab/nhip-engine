import { expect, test } from "@playwright/test";
import { Harness, openClient, serveDist, snap, waitSnap } from "./support.js";

// T-S4-1 trong trình duyệt thật, trên gateway Java thật (cổng điều khiển harness chỉ được gọi từ Node):
// ở sảnh gateway A chết, số dư đổi lúc mất kết nối (có và không có sự kiện), nối sang B: RESUME_FAILED -> AUTH ->
// đồng bộ lại, số dư đúng, cờ needsSync tắt.

const USER = 4201;
const ROOM = 11;

let h: Harness;
let web: Awaited<ReturnType<typeof serveDist>>;
test.beforeAll(async () => {
  test.setTimeout(300_000);
  web = await serveDist();
  h = await Harness.start();
});
test.afterAll(async () => {
  test.setTimeout(120_000);
  await h?.stop();
  web?.server.close();
});

test("T-S4-1: gateway A chết ở sảnh, nối B: RESUME_FAILED rồi đồng bộ lại cho số dư đúng", async ({ page }, info) => {
  await h.setBalance(USER, "VIN", 1000, false);
  await h.setBalance(USER, "XU", 50, false);
  const A = h.url("A");
  const B = h.url("B");
  await openClient(page, web.origin, h);
  await page.evaluate(([u, urls]) => window.bzn.create(u, urls, true), [USER, [A, B]] as [number, string[]]);
  await page.evaluate(() => window.bzn.startAndWait());
  await page.evaluate((r) => window.bzn.joinRoom(r), ROOM);
  await h.roomEvent(ROOM, "x"); // phòng v1
  await h.setBalance(USER, "VIN", 1100, true); // v2, có sự kiện
  const s0 = await waitSnap(page, "sự kiện tới", (s) => s.VIN?.amount === "1100" && s.roomVersions[ROOM] === "1");
  expect(s0.url).toBe(A);
  expect(s0.log).toEqual(["resynced:connect"]);
  info.annotations.push({ type: "engine", description: s0.engine });

  await page.evaluate((b) => window.bzn.block(b), B);
  await h.abortGateway("A");
  const lost = await waitSnap(page, "mất kết nối", (s) => s.balancesNeedSync);
  expect(lost.VIN?.amount).toBe("1100"); // vẫn hiện giá trị cũ, đánh dấu cần đồng bộ
  await h.setBalance(USER, "VIN", 1300, true); // v3: có sự kiện nhưng không ai nghe
  await h.setBalance(USER, "VIN", 1500, false); // v4: không có sự kiện
  await h.setBalance(USER, "XU", 9, false); // XU v2: không có sự kiện
  await h.roomEvent(ROOM, "lỡ-1");
  await h.roomEvent(ROOM, "lỡ-2");

  await page.evaluate(() => window.bzn.resetBalanceEvents());
  await page.evaluate((b) => window.bzn.unblock(b), B);
  const done = await waitSnap(page, "sẵn sàng ở B", (s) => s.state === "ready" && s.url === B && !s.balancesNeedSync);

  expect(done.log).toContain("resumeFailed:rejected");
  expect(done.log.at(-1)).toBe("resynced:resume-failed");
  expect(done.balanceEvents).toBe(0); // đúng thuần nhờ đồng bộ lại, không nhờ sự kiện
  expect(done.VIN).toMatchObject({ amount: "1500", version: "4", epoch: "1", needsSync: false });
  expect(done.XU).toMatchObject({ amount: "9", version: "2", needsSync: false });
  expect(done.roomVersions[ROOM]).toBe("3");
  expect(done.roomsNeedSync).toBe(false);
  expect(done.online).toBe(true);
  expect((await h.state()).B?.sessions).toBe(1);
  await page.evaluate(() => window.bzn.stop());
  expect((await snap(page)).state).not.toBe("ready");
});
