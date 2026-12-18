import { randomUUID } from "node:crypto";
import { expect, type Page, test } from "@playwright/test";

// Chặn các đường ra nhà cung cấp. Chỉ chạy OAuth với máy chủ mô phỏng tách biệt.
const origin = process.env.BZN_LOBBY_QA_ORIGIN;
const signOut = async (page: Page) => {
  await page.locator("#profile").click();
  await page.locator("#logout").click();
  await expect(page.locator("#login")).toBeVisible();
};
const settings = async (page: Page) => {
  await page.locator("#profile").click();
  await page.locator("#manage").click();
  await expect(page.locator("#settings-content")).toBeVisible();
};
const confirm = async (page: Page) => page.locator("#task-confirm").click();
const passwordForm = async (page: Page, password: string) => {
  await page.locator("#task-new").fill(password);
  await page.locator("#task-repeat").fill(password);
  await confirm(page);
};
if (origin) {
  const local = new URL(origin);
  if (local.protocol !== "https:" || local.hostname !== "127.0.0.1" || local.origin !== origin)
    throw new Error("Chỉ dùng cụm thử cục bộ");
  test.use({ ignoreHTTPSErrors: true });
  test.setTimeout(95_000);
  test("đổi biệt danh, tạo mã, khôi phục một lần và vô hiệu hóa mật khẩu cũ", async ({ page }) => {
    const name = `qa_${randomUUID().slice(0, 9)}`,
      pw = randomUUID(),
      newPassword = randomUUID();
    await page.goto(origin);
    await page.locator("#register").click();
    await page.locator("#username").fill(name);
    await page.locator("#password").fill(pw);
    await page.locator("#confirm").fill(pw);
    await page.locator("#submit").click();
    await settings(page);
    const owner = await page.locator("#identity-label").textContent();
    await page.locator("#rename").click();
    await page.locator("#task-name").fill("Sơn Ca");
    await confirm(page);
    await expect(page.locator("#current-name")).toHaveText("Sơn Ca");
    await page.locator("#recovery-action").click();
    await page.locator("#task-current").fill(pw);
    await confirm(page);
    await expect(page.locator("#code-value")).toBeVisible();
    const code = (await page.locator("#code-value").textContent()) ?? "";
    await confirm(page);
    await expect(page.locator("#code-value")).toBeEmpty();
    await page.locator("#settings .dismiss").click();
    await signOut(page);
    await page.locator("#login").click();
    await page.locator("#forgot").click();
    await page.locator("#task-user").fill(name);
    await page.locator("#task-code").fill(code);
    await passwordForm(page, newPassword);
    await expect(page.locator("#intro")).toContainText("Đã đặt lại");
    await page.locator("#password").fill(pw);
    await page.locator("#submit").click();
    await expect(page.locator("#error")).toContainText("chưa đúng");
    await page.locator("#password").fill(newPassword);
    await page.locator("#submit").click();
    await expect(page.locator("#display")).toHaveText("Sơn Ca");
    await settings(page);
    expect(await page.locator("#identity-label").textContent()).toEqual(owner);
    await expect(page.locator("#recovery-action")).toContainText("Tạo mã");
  });
  if (process.env.BZN_OAUTH_FIXTURE === "1") {
    for (const provider of ["google", "facebook"] as const) {
      test(`${provider} đăng ký trực tiếp, từ chối, đăng nhập lại và liên kết cùng chủ ví`, async ({
        page,
        context,
      }) => {
        const id = randomUUID(),
          password = randomUUID();
        const other = provider === "google" ? "facebook" : "google";
        let cancel = false;
        await context.route(/^https:\/\/(accounts\.google\.com|www\.facebook\.com)\//, async (route) => {
          const target = new URL(route.request().url());
          if (target.pathname !== "/qa-only") return route.abort();
          const callback = new URL(
            `/identity/oauth/${target.hostname === "accounts.google.com" ? "google" : "facebook"}/callback`,
            origin,
          );
          callback.searchParams.set("state", target.searchParams.get("state") ?? "");
          if (cancel) callback.searchParams.set("error", "access_denied");
          else callback.searchParams.set("code", `qa-${id}`);
          await route.fulfill({
            contentType: "text/html; charset=utf-8",
            body: `<a href="${callback.href}">Cho phép trong cụm thử</a>`,
          });
        });
        const consent = () => page.getByRole("link", { name: "Cho phép trong cụm thử" }).click({ timeout: 10000 });
        await page.goto(origin);
        await page.locator("#register").click();
        await page.locator(`#${provider}`).click();
        await consent();
        await expect(page.locator("#task-title")).toContainText("Tiếp tục");
        await expect(page.locator("#task-new")).toBeHidden();
        await page.locator("#task-name").fill("Ngọc Lam");
        await confirm(page);
        await expect(page.locator("#display")).toHaveText("Ngọc Lam");
        await settings(page);
        const owner = await page.locator("#identity-label").textContent();
        await expect(page.locator(`#${provider}-action`)).toBeDisabled();
        await page.locator("#password-action").click();
        await passwordForm(page, password);
        await expect(page.locator("#settings-status")).toContainText("Đã lưu mật khẩu");
        await page.locator(`#${other}-action`).click();
        await page.locator("#task-current").fill(password);
        await confirm(page);
        await consent();
        await expect(page.locator("#settings-status")).toContainText("Đã liên kết");
        expect(await page.locator("#identity-label").textContent()).toBe(owner);
        await page.locator("#settings .dismiss").click();
        await signOut(page);
        cancel = true;
        await page.locator("#login").click();
        await page.locator(`#${provider}`).click();
        await consent();
        await expect(page.locator("#notice")).toContainText("hủy");
        cancel = false;
        await page.locator("#login").click();
        await page.locator(`#${other}`).click();
        await consent();
        await expect(page.locator("#display")).toHaveText("Ngọc Lam");
        await settings(page);
        expect(await page.locator("#identity-label").textContent()).toBe(owner);
        await page.locator(`#${other}-action`).click();
        await page.locator("#task-current").fill(password);
        await confirm(page);
        await expect(page.locator("#settings-status")).toContainText("Đã gỡ");
        await page.locator("#settings .dismiss").click();
        await signOut(page);
        await page.locator("#login").click();
        await page.locator(`#${provider}`).click();
        await consent();
        await expect(page.locator("#display")).toHaveText("Ngọc Lam");
        expect(page.url()).toBe(local.href);
      });
    }
  }
}
