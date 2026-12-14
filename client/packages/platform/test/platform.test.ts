import { expect, it, vi } from "vitest";
import { bindForeground, browserLifecycle, SessionSecrets } from "../src/index.js";

it("tách bí mật theo môi trường và tài khoản, không tự lưu lâu dài", async () => {
  const store = new SessionSecrets();
  const user = { environment: "test", userId: BigInt("9007199254740993") };
  await store.write(user, "refresh");
  expect(await store.read(user)).toBe("refresh");
  expect(await store.read({ ...user, userId: BigInt("9007199254740992") })).toBeUndefined();
  expect(await store.read({ ...user, environment: "prod" })).toBeUndefined();
  expect(await new SessionSecrets().read(user)).toBeUndefined();
  await store.clear(user);
  expect(await store.read(user)).toBeUndefined();
});
it("đổi mạng trong nền chỉ khôi phục khi đã lên mạng và trở lại màn hình", async () => {
  const window = new EventTarget();
  const document = Object.assign(new EventTarget(), { hidden: false });
  const connection = new EventTarget();
  const network = { onLine: true, connection };
  const source = browserLifecycle(window, document, network);
  const resume = vi.fn(async () => {});
  const off = bindForeground(source, resume, () => {
    throw new Error("lỗi");
  });
  document.hidden = true;
  document.dispatchEvent(new Event("visibilitychange"));
  connection.dispatchEvent(new Event("change"));
  network.onLine = false;
  window.dispatchEvent(new Event("offline"));
  document.hidden = false;
  document.dispatchEvent(new Event("visibilitychange"));
  expect(resume).not.toHaveBeenCalled();
  network.onLine = true;
  window.dispatchEvent(new Event("online"));
  await new Promise((r) => setTimeout(r, 0));
  expect(resume).toHaveBeenCalledTimes(1);
  connection.dispatchEvent(new Event("change"));
  await new Promise((r) => setTimeout(r, 0));
  expect(resume).toHaveBeenCalledTimes(2);
  off();
  connection.dispatchEvent(new Event("change"));
  expect(resume).toHaveBeenCalledTimes(2);
});
