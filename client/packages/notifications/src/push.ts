import type { WebIdentity } from "@bzn/net";

const description = "Nhận tin khi đóng trang. Chỉ hiện lời nhắc mở hộp thư.";
const denied = "Quyền đã bị chặn. Bạn có thể bật lại trong cài đặt trang web của trình duyệt.";

export function pushOption(identity: WebIdentity, owner: string, signal: AbortSignal) {
  const line = document.createElement("label");
  line.className = "nt-line";
  line.hidden = true;
  const text = document.createElement("span");
  const label = document.createElement("strong");
  label.textContent = "Thông báo nền trên máy này";
  const hint = document.createElement("small");
  text.append(label, hint);
  const input = document.createElement("input");
  input.type = "checkbox";
  input.className = "nt-switch";
  input.setAttribute("role", "switch");
  input.setAttribute("aria-label", "Thông báo nền");
  line.append(text, input);
  let key = "",
    busy = false;
  async function registration() {
    const worker = await navigator.serviceWorker.register("/notify-sw.js", { scope: "/" });
    if (!worker.active) await navigator.serviceWorker.ready;
    return worker;
  }
  async function load() {
    if (
      busy ||
      signal.aborted ||
      !("serviceWorker" in navigator) ||
      !("Notification" in window) ||
      !("PushManager" in window)
    )
      return;
    busy = true;
    input.disabled = true;
    try {
      const device = await identity.pushSubscription(owner, { action: "device" });
      if (signal.aborted || !device.key) return;
      key = device.key;
      line.hidden = false;
      const worker = await navigator.serviceWorker.getRegistration("/");
      const current = worker && (await worker.pushManager.getSubscription());
      input.checked = !!(device.enabled && current && Notification.permission === "granted");
      if (device.enabled && !input.checked && !signal.aborted)
        await identity.pushSubscription(owner, { action: "unsubscribe" });
      hint.textContent = Notification.permission === "denied" ? denied : description;
      input.disabled = Notification.permission === "denied";
    } catch {
      hint.textContent = "Chưa kiểm tra được đăng ký trên thiết bị này.";
    } finally {
      busy = false;
    }
  }
  input.onchange = async () => {
    if (signal.aborted || busy) return;
    const enable = input.checked;
    input.disabled = true;
    busy = true;
    try {
      if (enable) {
        // Chỉ gọi quyền thông báo từ thao tác trực tiếp của người chơi.
        const permission = await Notification.requestPermission();
        if (permission !== "granted" || signal.aborted) {
          input.checked = false;
          hint.textContent = permission === "denied" ? denied : "Bạn chưa cho phép. Hộp thư trong game vẫn hoạt động.";
          return;
        }
        const worker = await registration();
        if (signal.aborted) return;
        const current = await worker.pushManager.getSubscription();
        const sub =
          current ?? (await worker.pushManager.subscribe({ userVisibleOnly: true, applicationServerKey: key }));
        const keys = sub.toJSON().keys;
        if (!keys?.auth || !keys.p256dh) throw new Error();
        if (signal.aborted) return;
        const result = await identity.pushSubscription(owner, {
          action: "subscribe",
          endpoint: sub.endpoint,
          auth: keys.auth,
          p256dh: keys.p256dh,
        });
        input.checked = result.enabled;
      } else {
        await identity.pushSubscription(owner, { action: "unsubscribe" });
        const worker = await navigator.serviceWorker.getRegistration("/");
        if (worker && !signal.aborted) {
          const sub = await worker.pushManager.getSubscription();
          if (!signal.aborted) await sub?.unsubscribe().catch(() => false);
        }
      }
      hint.textContent = input.checked ? "Đã bật cho phiên đăng nhập trên thiết bị này." : description;
    } catch {
      input.checked = !enable;
      hint.textContent = "Chưa thay đổi được thông báo nền. Vui lòng thử lại.";
    } finally {
      busy = false;
      input.disabled = Notification.permission === "denied";
    }
  };
  return { line, load };
}
