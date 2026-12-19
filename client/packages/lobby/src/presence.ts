import { Connection, IdentityError, WebIdentity } from "@bzn/net";
import { mountInbox, onlineCount } from "@bzn/notifications";
import "@bzn/notifications/style.css";

export function presence(owner: string | undefined, expired: () => void) {
  const indicator = document.getElementById("presence") as HTMLElement;
  const target = document.getElementById("mail") as HTMLElement;
  const identity = new WebIdentity();
  let closed = false,
    checking = false,
    rotating = false,
    guest = false;
  const conn = new Connection({
    urls: [`wss://${location.host}/ws`],
    environment: "lobby",
    clientVersion: "lobby-1",
    platform: "web",
    autoSyncBalances: false,
    getToken: async () => {
      if (!owner && !guest) {
        await identity.guest();
        guest = true;
      }
      const token = await identity.getToken();
      if (identity.account?.userId !== owner) throw new IdentityError(401, "IDENTITY_CHANGED");
      return token;
    },
  });
  function disconnected() {
    indicator.classList.remove("connected");
    indicator.textContent = navigator.onLine ? "Đang kết nối…" : "Ngoại tuyến";
  }
  function invalid() {
    if (closed) return;
    destroy();
    expired();
  }
  const mailbox = owner ? mountInbox(target, conn, identity, owner, invalid) : undefined;
  async function count() {
    if (closed || checking || document.hidden || conn.state !== "ready") return;
    checking = true;
    try {
      const total = await onlineCount(conn);
      if (closed || conn.state !== "ready") return;
      indicator.classList.add("connected");
      indicator.textContent = total > 0 ? `${total.toLocaleString("vi-VN")} trực tuyến` : "Trực tuyến";
    } catch {
      if (!closed) indicator.textContent = "Chưa rõ số người";
    } finally {
      checking = false;
    }
  }
  function authError(reason: unknown) {
    if (!closed && reason instanceof IdentityError && reason.status === 401) invalid();
  }
  conn.on("error", ({ error }) => authError(error));
  conn.on("state", ({ state }) => {
    if (closed) return;
    if (state === "ready") {
      indicator.classList.add("connected");
      indicator.textContent = "Trực tuyến";
      void count();
    } else disconnected();
  });
  const timer = window.setInterval(async () => {
    if (closed || rotating || conn.state !== "ready") return;
    if (identity.needsRefresh) {
      if (!owner) return invalid();
      rotating = true;
      try {
        await conn.reauthenticate();
      } catch (reason) {
        authError(reason);
      } finally {
        rotating = false;
      }
    }
    void count();
  }, 15000);
  window.addEventListener("offline", disconnected);
  document.addEventListener("visibilitychange", count);
  disconnected();
  conn.start();
  function destroy() {
    if (closed) return;
    closed = true;
    clearInterval(timer);
    mailbox?.destroy();
    document.removeEventListener("visibilitychange", count);
    window.removeEventListener("offline", disconnected);
    conn.signOut();
  }
  return destroy;
}
