import {
  type Connection,
  IdentityError,
  type InboxPage,
  type InboxRequest,
  type NotificationOptions,
  type PlayerNotice,
  type WebIdentity,
} from "@bzn/net";
import { InboxChangedSchema, LobbyListRequestSchema, LobbyListResponseSchema, SystemOp } from "@bzn/protocol";
import { pushOption } from "./push.js";

export async function onlineCount(connection: Connection) {
  const snapshot = await connection.requestMessage(
    SystemOp.LOBBY_LIST,
    LobbyListRequestSchema,
    {},
    LobbyListResponseSchema,
  );
  return snapshot.onlinePlayers;
}

const titles: Record<string, string> = {
  LOGIN: "Đăng nhập mới",
  PASSWORD: "Mật khẩu đã thay đổi",
  RECOVERY: "Đã tạo mã khôi phục",
  LINK: "Đã liên kết tài khoản",
  UNLINK: "Đã gỡ liên kết",
  SIGN_OUT: "Đã đăng xuất thiết bị khác",
  INVITE: "Lời mời vào phòng",
  KICK: "Chủ phòng đã mời bạn ra",
  IDLE: "Đã rời phòng do không hoạt động",
};
const timestamp = new Intl.DateTimeFormat("vi-VN", {
  hour: "2-digit",
  minute: "2-digit",
  day: "2-digit",
  month: "2-digit",
});
function detail(item: PlayerNotice) {
  if (item.room !== "0")
    return `Phòng ${item.room}${item.kind === "INVITE" && item.expired ? " · Lời mời hết hạn" : ""}`;
  if (item.kind === "SIGN_OUT") return "Chỉ phiên hiện tại còn hoạt động.";
  if (item.kind === "RECOVERY") return "Hãy giữ mã mới ở nơi an toàn.";
  return "Nếu không phải bạn, hãy kiểm tra Hồ sơ và bảo mật.";
}
function node<K extends keyof HTMLElementTagNameMap>(tag: K, cls: string, text?: string) {
  const el = document.createElement(tag);
  el.className = cls;
  if (text) el.textContent = text;
  return el;
}
function button(cls: string, text: string, click: () => void) {
  const el = node("button", cls, text);
  el.type = "button";
  el.onclick = click;
  return el;
}
function symbol(path: string) {
  const svg = document.createElementNS("http://www.w3.org/2000/svg", "svg");
  const shape = document.createElementNS(svg.namespaceURI, "path");
  svg.setAttribute("viewBox", "0 0 24 24");
  svg.setAttribute("aria-hidden", "true");
  shape.setAttribute("d", path);
  svg.append(shape);
  return svg;
}
const icons = {
  bell: "M5 10a7 7 0 0 1 14 0v3l2 4H3l2-4zm5 10q2 3 4 0M12 2v1",
  room: "M9 4h11v16H9M3 12h12m-5-5 5 5-5 5",
  shield: "M12 2 4 5v6c0 5 4 9 8 11 4-2 8-6 8-11V5ZM9 12l2 2 4-5",
  sliders: "M3 7h4m4 0h10M3 17h10m4 0h4M7 7a2 2 0 1 0 4 0 2 2 0 1 0-4 0m6 10a2 2 0 1 0 4 0 2 2 0 1 0-4 0",
  close: "M6 6l12 12M6 18 18 6",
};
function iconButton(path: string, label: string, click: () => void) {
  const btn = button("nt-icon", "", click);
  btn.setAttribute("aria-label", label);
  btn.title = label;
  btn.append(symbol(path));
  return btn;
}

function play(context: AudioContext | undefined, options: NotificationOptions) {
  if (options.quiet) return;
  if (options.vibration) navigator.vibrate?.([70, 60, 90]);
  if (!options.sound || context?.state !== "running") return;
  for (const [offset, hz] of [
    [0, 659],
    [0.1, 880],
  ] as const) {
    const osc = context.createOscillator();
    const gain = context.createGain();
    const at = context.currentTime + offset;
    osc.frequency.value = hz;
    gain.gain.setValueAtTime(0.001, at);
    gain.gain.exponentialRampToValueAtTime(0.07, at + 0.01);
    gain.gain.exponentialRampToValueAtTime(0.001, at + 0.24);
    osc.connect(gain).connect(context.destination);
    osc.start(at);
    osc.stop(at + 0.25);
  }
}

export function mountInbox(
  host: HTMLElement,
  connection: Connection,
  identity: WebIdentity,
  owner: string,
  expired: () => void,
) {
  const controller = new AbortController();
  const signal = controller.signal;
  const modal = node("dialog", "nt-modal");
  modal.id = "notifications";
  modal.setAttribute("aria-labelledby", "nt-title");
  const bell = iconButton(icons.bell, "Thông báo", () => {
    preferences(false);
    modal.showModal();
    void refresh();
  });
  bell.id = "notification-bell";
  bell.setAttribute("aria-haspopup", "dialog");
  bell.setAttribute("aria-controls", modal.id);
  const badge = node("span", "nt-badge");
  badge.hidden = true;
  badge.setAttribute("aria-live", "polite");
  bell.append(badge);
  host.append(bell);
  const head = node("div", "nt-head");
  const title = node("h2", "", "Thông báo");
  title.id = "nt-title";
  const settings = iconButton(icons.sliders, "Cài đặt thông báo", () => preferences(!history.hidden));
  const close = iconButton(icons.close, "Đóng thông báo", () => modal.close());
  head.append(title, settings, close);
  const history = node("div", "nt-history");
  const status = node("span", "nt-status", "Đang tải…");
  const all = button("nt-action", "Đọc tất cả", () => {
    const newest = items[0];
    if (newest) void refresh({ action: "readAll", id: newest.id });
  });
  all.hidden = true;
  const tools = node("div", "nt-tools");
  tools.append(status, all);
  const list = node("div", "nt-list");
  const more = button("nt-action nt-more", "Xem thêm", () => {
    const oldest = items.at(-1);
    if (oldest) void refresh({ action: "list", before: oldest.id });
  });
  more.hidden = true;
  history.append(tools, list, more);
  const config = node("div", "nt-config");
  const back = button("nt-action", "‹  Quay lại hộp thư", () => preferences(false));
  const summary = node("p", "nt-copy", "Âm thanh, rung và chế độ không làm phiền áp dụng cho mọi thiết bị.");
  config.append(summary);
  const toggles = new Map<keyof NotificationOptions, HTMLInputElement>();
  for (const [key, label, hint] of [
    ["quiet", "Không làm phiền", "Vẫn lưu vào hộp thư, không phát âm thanh hay rung."],
    ["sound", "Âm thanh", "Phát chuông nhẹ khi bạn đang mở trang."],
    ["vibration", "Rung", "Rung ngắn trên thiết bị hỗ trợ."],
  ] as const) {
    const input = node("input", "nt-switch");
    input.type = "checkbox";
    input.disabled = true;
    input.setAttribute("role", "switch");
    input.setAttribute("aria-label", label);
    input.onchange = () => {
      input.disabled = true;
      void refresh({ action: "set", name: key, value: String(input.checked) });
    };
    const line = node("label", "nt-line");
    const text = node("span", "");
    text.append(node("strong", "", label), node("small", "", hint));
    line.append(text, input);
    config.append(line);
    toggles.set(key, input);
  }
  const push = pushOption(identity, owner, signal);
  config.append(push.line, back);
  const problem = node("p", "nt-failure");
  problem.setAttribute("role", "status");
  const retry = button("nt-action", "Thử lại", () => void refresh());
  retry.hidden = true;
  function preferences(show: boolean) {
    title.textContent = show ? "Cài đặt thông báo" : "Thông báo";
    history.hidden = show;
    config.hidden = !show;
    if (show) void push.load();
    settings.hidden = show;
    if (modal.open) (show ? back : settings).focus();
  }
  modal.append(head, history, config, problem, retry);
  document.body.append(modal);
  modal.addEventListener("click", (e) => {
    if (e.target !== modal) return;
    const rect = modal.getBoundingClientRect();
    if (e.clientX < rect.left || e.clientX > rect.right || e.clientY < rect.top || e.clientY > rect.bottom)
      modal.close();
  });

  let audio: AudioContext | undefined;
  let options: NotificationOptions | undefined;
  let items: PlayerNotice[] = [];
  let ready = false;
  function unlock() {
    try {
      if (typeof AudioContext !== "undefined") {
        audio ??= new AudioContext();
        if (audio.state === "suspended") void audio.resume().catch(() => {});
      }
    } catch {
      /* Trình duyệt vẫn có thể hiển thị dấu chưa đọc. */
    }
  }
  window.addEventListener("pointerdown", unlock, { signal, passive: true });
  window.addEventListener("keydown", unlock, { signal });
  function applyOptions() {
    for (const [key, input] of toggles) {
      input.checked = !!options?.[key];
      input.disabled = !options || (key !== "quiet" && options.quiet);
    }
    bell.classList.toggle("nt-quiet", !!options?.quiet);
    bell.title = options?.quiet ? "Thông báo · Không làm phiền" : "Thông báo";
  }
  function render(page: InboxPage, append: boolean) {
    ready = true;
    options = page.options;
    applyOptions();
    items = append ? [...items, ...page.items] : page.items;
    const count = page.unread;
    badge.hidden = !count;
    badge.textContent = count ? (count > 99 ? "99+" : String(count)) : "";
    bell.setAttribute("aria-label", count ? `Thông báo, ${count} chưa đọc` : "Thông báo");
    status.textContent = count ? `${count} chưa đọc` : items.length ? "Đã đọc tất cả" : "30 ngày gần đây";
    all.hidden = !count;
    more.hidden = !page.more;
    const previous = modal.querySelector<HTMLButtonElement>(":focus")?.dataset.notice;
    list.replaceChildren();
    if (!items.length) {
      const empty = node("div", "nt-empty");
      empty.append(
        symbol(icons.bell),
        node("strong", "", "Chưa có thông báo"),
        node("p", "", "Lời mời, hoạt động phòng và thay đổi bảo mật sẽ xuất hiện ở đây."),
      );
      list.append(empty);
    }
    for (const item of items) {
      const line = button("nt-item", "", () => {
        if (!item.read) void refresh({ action: "read", id: item.id });
      });
      line.dataset.notice = item.id;
      line.dataset.read = String(item.read);
      const icon = node("span", "nt-kind");
      icon.append(symbol(item.room === "0" ? icons.shield : icons.room));
      const copy = node("span", "nt-body");
      const date = node("time", "", timestamp.format(new Date(item.at)));
      date.dateTime = new Date(item.at).toISOString();
      copy.append(node("strong", "", titles[item.kind] ?? "Thông báo"), node("small", "", detail(item)), date);
      line.append(icon, copy);
      if (!item.read) {
        const dot = node("span", "nt-dot");
        dot.setAttribute("aria-label", "Chưa đọc");
        line.append(dot);
        line.title = "Đánh dấu đã đọc";
      } else line.setAttribute("aria-disabled", "true");
      list.append(line);
      if (previous === item.id) line.focus({ preventScroll: true });
    }
  }
  function error(reason: unknown) {
    if (signal.aborted) return;
    if (reason instanceof IdentityError && (reason.status === 401 || reason.status === 409)) {
      modal.close();
      badge.hidden = true;
      list.replaceChildren();
      expired();
      return;
    }
    problem.textContent = "Chưa đồng bộ được thông báo. Hãy kiểm tra kết nối.";
    retry.hidden = false;
    applyOptions();
  }
  let pending = Promise.resolve();
  function refresh(request: InboxRequest = { action: "list" }) {
    pending = pending
      .then(async () => {
        if (signal.aborted) return;
        const page = await identity.notifications(owner, request);
        // Giữ phần lịch sử đang xem khi đánh dấu một tin cũ hoặc có thay đổi từ thiết bị khác.
        const append = request.action === "list" && request.before !== undefined;
        const count = modal.open && !append ? items.length : 0;
        while (!signal.aborted && page.more && page.items.length < count) {
          const last = page.items.at(-1);
          if (!last) break;
          const next = await identity.notifications(owner, { action: "list", before: last.id });
          page.items.push(...next.items);
          page.more = next.more;
          if (!next.items.length) break;
        }
        if (signal.aborted) return;
        render(page, append);
        problem.textContent = "";
        retry.hidden = true;
      })
      .catch(error);
    return pending;
  }
  async function alertOnce(
    event: { action: "claim"; id: string } | { action: "turn"; key: string },
    cue?: HTMLElement,
  ) {
    if (signal.aborted || document.hidden || options?.quiet || !ready) return;
    if (!document.hasFocus() || (options?.sound && audio?.state !== "running")) {
      await new Promise((resolve) => window.setTimeout(resolve, 250));
      if (signal.aborted || document.hidden || (cue && !cue.isConnected)) return;
    }
    const result = await identity.notifications(owner, event);
    if (signal.aborted || !result.claimed || document.hidden || result.options.quiet || (cue && !cue.isConnected))
      return;
    if (cue) cue.classList.add("buzz");
    play(audio, result.options);
  }
  const off = connection.subscribeMessage(SystemOp.INBOX_CHANGED, InboxChangedSchema, (event) => {
    const alert = String(event.alertId);
    if (alert !== "0") void alertOnce({ action: "claim", id: alert }).catch(error);
    void refresh();
  });
  const state = connection.on("state", ({ state }) => {
    if (state === "ready") void refresh();
  });
  const sync = connection.on("resynced", () => void refresh());
  document.addEventListener(
    "visibilitychange",
    () => {
      if (!document.hidden) void refresh();
    },
    { signal },
  );
  void refresh();
  if (location.search === "?inbox") {
    window.history.replaceState(null, "", location.pathname);
    bell.click();
  }
  return {
    turn(key: string, cue: HTMLElement) {
      void alertOnce({ action: "turn", key }, cue).catch(error);
    },
    destroy() {
      controller.abort();
      off();
      state();
      sync();
      modal.close();
      modal.remove();
      bell.remove();
      void audio?.close().catch(() => {});
    },
  };
}
