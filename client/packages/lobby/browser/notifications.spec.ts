import { randomUUID } from "node:crypto";
import { type BrowserContext, expect, type Page, test } from "@playwright/test";

const origin = process.env.BZN_LOBBY_QA_ORIGIN;
if (origin) {
  const local = new URL(origin);
  if (local.hostname !== "127.0.0.1" || local.protocol !== "https:" || local.origin !== origin)
    throw new Error("Chỉ dùng cụm thử cục bộ");
  const certificate = process.env.BZN_QA_LOCAL_SPKI;
  test.use({
    ignoreHTTPSErrors: true,
    launchOptions: { args: certificate ? [`--ignore-certificate-errors-spki-list=${certificate}`] : [] },
  });
  if (process.env.BZN_QA_PUSH_SINK === "1")
    test("thông báo nền dùng quyền chủ động, có thể từ chối rồi bật và tắt", async ({ page, context }) => {
      const name = `qa_${randomUUID().slice(0, 8)}`,
        password = randomUUID();
      const response = await context.request.post(`${origin}/identity/account/register`, {
        headers: { Origin: local.origin },
        data: { username: name, password },
      });
      expect(response.status()).toBe(200);
      const owner = (await response.json()).account.userId;
      async function device() {
        const info = await context.request.post(`${origin}/identity/account/notifications`, {
          headers: { Origin: local.origin },
          data: { owner, action: "device", platform: "web" },
        });
        return (await info.json()).enabled;
      }
      await page.addInitScript(() => {
        let subscribed = false;
        const mock = {
          endpoint: `https://fcm.googleapis.com/fake/${crypto.randomUUID()}`,
          toJSON: () => ({ keys: { auth: "A".repeat(22), p256dh: "B".repeat(87) } }),
          unsubscribe: async () => {
            subscribed = false;
            return true;
          },
        };
        Object.defineProperty(Notification, "permission", { get: () => (subscribed ? "granted" : "default") });
        Object.defineProperty(Notification, "requestPermission", {
          value: async () => {
            const count = Number(document.body.dataset.prompts ?? 0) + 1;
            document.body.dataset.prompts = String(count);
            return count === 1 ? "default" : "granted";
          },
        });
        Object.defineProperty(PushManager.prototype, "getSubscription", {
          value: async () => (subscribed ? mock : null),
        });
        Object.defineProperty(PushManager.prototype, "subscribe", {
          value: async () => {
            subscribed = true;
            return mock;
          },
        });
      });
      await page.goto(local.href);
      await page.locator("#notification-bell").click();
      await page.getByRole("button", { name: "Cài đặt thông báo" }).click();
      const toggle = page.getByRole("switch", { name: "Thông báo nền" });
      await expect(toggle).toBeEnabled();
      expect(await page.getAttribute("body", "data-prompts")).toBeNull();
      await toggle.click();
      await expect(toggle).not.toBeChecked();
      await expect(page.locator(".nt-config")).toContainText("Bạn chưa cho phép");
      expect(await device()).toBe(false);
      await toggle.click();
      await expect.poll(device).toBe(true);
      expect(await page.evaluate(async () => !!(await navigator.serviceWorker.getRegistration("/"))?.active)).toBe(
        true,
      );
      await toggle.click();
      await expect.poll(device).toBe(false);
      expect(await page.getAttribute("body", "data-prompts")).toBe("2");
    });
  test("hộp thư đồng bộ hai thiết bị, nhận đúng một lần và khôi phục sau mất mạng", async ({ page, browser }) => {
    test.setTimeout(90_000);
    const username = `qa_${randomUUID().slice(0, 8)}`,
      password = randomUUID();
    const mobile = await browser.newContext({ ignoreHTTPSErrors: true, viewport: { width: 360, height: 760 } });
    const third = await browser.newContext({ ignoreHTTPSErrors: true });
    const phone = await mobile.newPage();
    const devices = [page, phone];
    const errors: string[] = [];
    async function grant(context: BrowserContext, action = "login") {
      const response = await context.request.post(`${origin}/identity/account/${action}`, {
        headers: { Origin: local.origin },
        data: { username, password, nickname: "Mây Sớm" },
      });
      expect(response.status()).toBe(200);
    }
    function count(target: Page) {
      return target.locator(".nt-badge");
    }
    async function signals() {
      return (
        await Promise.all(devices.map((device) => device.evaluate(() => Number(document.body.dataset.rings ?? 0))))
      ).reduce((a, b) => a + b, 0);
    }
    try {
      for (const device of devices) {
        device.on("pageerror", (e) => errors.push(e.name));
        await device.addInitScript(() =>
          Object.defineProperty(navigator, "vibrate", {
            value: () => {
              document.body.dataset.rings = String(Number(document.body.dataset.rings ?? 0) + 1);
              return true;
            },
          }),
        );
      }
      await grant(page.context(), "register");
      await page.goto(local.href);
      await expect(page.locator("#presence")).toHaveClass("connected", { timeout: 15000 });
      await page.locator("#notification-bell").click();
      await expect(page.locator(".nt-empty")).toContainText("Chưa có thông báo");
      await grant(mobile);
      await expect(count(page)).toHaveText("1");
      await expect.poll(signals).toBe(1);
      await phone.goto(new URL("/gian-diep/", origin).href);
      await expect(phone.locator("#online")).toHaveClass("ok", { timeout: 15000 });
      await expect(count(phone)).toHaveText("1");
      await phone.locator("#notification-bell").click();
      await phone.locator(".nt-item").first().click();
      for (const device of devices) await expect(count(device)).toBeHidden();
      await grant(third);
      for (const device of devices) await expect(count(device)).toHaveText("1");
      await expect.poll(signals).toBe(2);
      await phone.getByRole("button", { name: "Cài đặt thông báo" }).click();
      await phone.getByRole("switch", { name: "Không làm phiền" }).check();
      await expect(page.locator("#notification-bell")).toHaveClass(/nt-quiet/);
      expect(await signals()).toBe(2);
      await grant(third);
      for (const device of devices) await expect(count(device)).toHaveText("2");
      expect(await signals()).toBe(2);
      await page.getByRole("button", { name: "Đọc tất cả" }).click();
      await expect(count(phone)).toBeHidden();
      await mobile.setOffline(true);
      await grant(third);
      await expect(count(page)).toHaveText("1");
      await mobile.setOffline(false);
      await phone.reload();
      await expect(count(phone)).toHaveText("1");
      await phone.locator("#notification-bell").click();
      await expect(phone.locator(".nt-item")).toHaveCount(4);
      await expect(phone.locator("#notification-bell")).toHaveClass(/nt-quiet/);
      expect(await phone.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(360);
      expect(errors).toEqual([]);
    } finally {
      await mobile.close();
      await third.close();
    }
  });
}
