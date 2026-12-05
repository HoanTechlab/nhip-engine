import { expect, test } from "@playwright/test";
import { Harness, openClient, serveDist, snap, waitSnap } from "./support.js";

// T-S4-2 và RESUME thành công trong trình duyệt thật, trên gateway Java thật.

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

test("T-S4-2: VIN và XU xen kẽ, version độc lập, sự kiện cũ bị bỏ", async ({ page }) => {
  const user = 4202;
  await openClient(page, web.origin, h);
  await page.evaluate(([u, urls]) => window.bzn.create(u, urls, false), [user, [h.url("A")]] as [number, string[]]);
  await page.evaluate(() => window.bzn.startAndWait());
  await h.setBalance(user, "VIN", 100, true); // VIN v1
  await h.setBalance(user, "VIN", 110, true); // v2
  await h.setBalance(user, "XU", 10, true); // XU v1
  await h.setBalance(user, "VIN", 120, true); // v3
  await h.setBalance(user, "VIN", 130, true); // v4
  await h.setBalance(user, "XU", 20, true); // XU v2
  await h.setBalance(user, "VIN", 140, true); // v5
  const a = await waitSnap(page, "sự kiện đủ", (s) => s.VIN?.version === "5" && s.XU?.version === "2");
  expect(a.VIN?.amount).toBe("140");
  expect(a.XU?.amount).toBe("20");

  // Sự kiện cũ (XU v1, VIN v3) tới sau sự kiện mới của loại kia: bị bỏ.
  await h.publishRawBalance(user, "XU", 10, 1, 1);
  await h.publishRawBalance(user, "VIN", 120, 1, 3);
  await h.setBalance(user, "XU", 30, true); // XU v3
  const b = await waitSnap(page, "XU v3", (s) => s.XU?.version === "3");
  expect(b.VIN).toMatchObject({ amount: "140", version: "5" });
  expect(b.XU).toMatchObject({ amount: "30", version: "3" });

  // Ảnh chụp khi trở lại tiền cảnh: VIN đổi không sự kiện, cả hai loại về đúng.
  await h.setBalance(user, "VIN", 150, false);
  await page.evaluate(() => window.bzn.onForeground());
  const c = await snap(page);
  expect(c.VIN).toMatchObject({ amount: "150", version: "6" });
  expect(c.XU).toMatchObject({ amount: "30", version: "3" });
  await page.evaluate(() => window.bzn.stop());
});

test("RESUME thành công: rớt socket ngắn, nhận đủ sự kiện lỡ, không đồng bộ lại", async ({ page }) => {
  const user = 4203;
  const A = h.url("A");
  await h.setBalance(user, "VIN", 1000, false);
  await openClient(page, web.origin, h);
  await page.evaluate(([u, urls]) => window.bzn.create(u, urls, false), [user, [A]] as [number, string[]]);
  await page.evaluate(() => window.bzn.startAndWait());
  await h.setBalance(user, "VIN", 1100, true);
  await waitSnap(page, "sự kiện đầu", (s) => s.VIN?.version === "2");

  await page.evaluate((a) => window.bzn.block(a), A);
  await page.evaluate(() => window.bzn.dropCurrent());
  await waitSnap(page, "mất kết nối", (s) => s.balancesNeedSync);
  await h.setBalance(user, "VIN", 1200, true);
  await h.setBalance(user, "XU", 7, true);
  await h.setBalance(user, "VIN", 1300, true);
  await page.evaluate((a) => window.bzn.unblock(a), A);
  const s = await waitSnap(
    page,
    "nối lại",
    (x) => x.state === "ready" && !x.balancesNeedSync && x.VIN?.version === "4",
  );
  expect(s.log.filter((l) => l.startsWith("resynced"))).toEqual(["resynced:connect"]); // không đồng bộ lại
  expect(s.log).toContain("resumed");
  expect(s.log.some((l) => l.startsWith("resumeFailed"))).toBe(false);
  expect(s.VIN).toMatchObject({ amount: "1300", version: "4", needsSync: false });
  expect(s.XU).toMatchObject({ amount: "7", version: "1", needsSync: false });
  await page.evaluate(() => window.bzn.stop());
});
