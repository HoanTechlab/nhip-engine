import { ChatClient, type Connection, GatewayError } from "@bzn/net";
import { ErrorCode, type RoomChatEvent, RoomRole, type RoomView } from "@bzn/protocol";
import { avatar } from "./art.js";
import { boardOf } from "./game.js";

const get = <T extends HTMLElement = HTMLElement>(id: string) => document.getElementById(id) as T;

export function discussion(conn: Connection, names: Map<bigint, string>) {
  const client = new ChatClient(conn);
  const panel = get("chat"),
    log = get("chat-log"),
    toggle = get("chat-toggle");
  const badge = toggle.querySelector("b") as HTMLElement;
  const ready = get<HTMLButtonElement>("chat-ready");
  const back = get<HTMLButtonElement>("chat-return");
  const form = get<HTMLFormElement>("chat-form"),
    input = get<HTMLInputElement>("chat-input");
  const submit = form.querySelector("button") as HTMLButtonElement;
  const status = get("chat-status"),
    latest = get("chat-latest");
  const narrow = matchMedia("(max-width: 979px)");
  let channel: bigint | undefined,
    me = 0n,
    view: RoomView | undefined;
  let subscription: (() => void) | undefined,
    version = 0,
    unread = 0;
  let sending = false,
    loading = false,
    error = "",
    cooldown = false;
  const messages = new Map<bigint, RoomChatEvent>();
  const label = (id: bigint) => (channel && names.get(id)) || `Khách ${id.toString().slice(-5)}`;

  function bottom() {
    log.scrollTop = log.scrollHeight;
    latest.hidden = badge.hidden = true;
    unread = 0;
  }
  function expand(open: boolean) {
    toggle.hidden = channel === undefined || !narrow.matches || open;
    toggle.setAttribute("aria-expanded", String(open));
    panel.hidden = channel === undefined || (narrow.matches && !open);
    if (open) {
      panel.setAttribute("role", "dialog");
      panel.setAttribute("aria-modal", "true");
    } else {
      panel.removeAttribute("role");
      panel.removeAttribute("aria-modal");
    }
    if (!panel.hidden) {
      bottom();
      if (open) (input.disabled ? log : input).focus();
    }
  }
  function close() {
    expand(false);
    toggle.focus();
  }
  narrow.addEventListener("change", () => expand(false));
  toggle.onclick = () => expand(true);
  panel.parentElement?.addEventListener("click", (event) => {
    if (narrow.matches && !panel.hidden && event.target === panel.parentElement) close();
  });
  get("chat-close").onclick = close;
  back.onclick = () => {
    close();
    const target = document.querySelector<HTMLElement>("#ready-to-vote:enabled, #clue, .pick input");
    if (target) target.focus();
    else document.querySelector(".phase")?.scrollIntoView({ block: "nearest" });
  };
  panel.onkeydown = (e) => {
    if (!narrow.matches) return;
    if (e.key === "Escape") close();
    if (e.key === "Tab") {
      const controls = Array.from(panel.querySelectorAll<HTMLElement>("button:enabled, input:enabled")).filter(
        (el) => el.getClientRects().length,
      );
      const first = controls[0],
        last = controls.at(-1);
      if (!first || !last) return;
      if ((e.shiftKey && e.target === first) || (!e.shiftKey && e.target === last)) {
        e.preventDefault();
        (e.shiftKey ? last : first).focus();
      }
    }
  };
  latest.onclick = bottom;
  const nearEnd = () => log.scrollHeight - log.scrollTop - log.clientHeight < 40;
  log.onscroll = () => {
    if (nearEnd()) latest.hidden = true;
  };

  function render() {
    const previous = log.scrollTop;
    const content = document.createDocumentFragment();
    if (!messages.size) {
      const empty = document.createElement("div");
      empty.className = "chat-empty";
      const heading = document.createElement("strong");
      heading.textContent = loading ? "Đang tải tin nhắn…" : channel ? "Cùng bàn manh mối" : "Tìm đồng đội";
      empty.append(
        avatar(channel ? 0 : 1),
        heading,
        channel
          ? "Chào mọi người và nhớ giữ kín từ của bạn nhé!"
          : "Rủ bạn cùng chơi bằng cách chia sẻ mã phòng tại đây.",
      );
      content.append(empty);
    }
    for (const msg of messages.values()) {
      const id = BigInt(msg.userId);
      const line = document.createElement("div");
      line.className = id === me ? "chat-line own" : "chat-line";
      const text = document.createElement("p"),
        who = document.createElement("strong");
      const member = view?.members.find((m) => m.userId === id);
      who.textContent = id === me ? "Bạn" : label(id);
      if (view?.host === id) {
        const host = document.createElement("small");
        host.textContent = "Chủ phòng";
        who.append(host);
      }
      text.append(who, msg.text);
      line.append(avatar(member?.seated ? member.seat : Number(id % 12n)), text);
      content.append(line);
    }
    log.replaceChildren(content);
    log.scrollTop = previous;
  }
  function update() {
    const member = view?.members.find((m) => m.userId === me);
    const blocked =
      conn.state !== "ready"
        ? "Đang nối lại…"
        : view && member?.role !== RoomRole.PLAYER
          ? "Khán giả chỉ được đọc tin nhắn"
          : view?.current && !boardOf(view.current).active.includes(me)
            ? "Bạn chỉ có thể đọc đến hết ván"
            : "";
    input.disabled = !!blocked;
    input.placeholder = channel ? "Nhắn trong phòng…" : "Nhắn ở sảnh…";
    const text = input.value.normalize("NFKC").trim();
    const size = Array.from(text).length;
    const invalid = size > 240 || /[\p{Cc}\p{Cf}\p{Zl}\p{Zp}]/u.test(text);
    submit.disabled = !!blocked || sending || cooldown || !text || invalid || (loading && channel === 0n);
    status.textContent =
      blocked ||
      error ||
      (invalid ? "Tối đa 240 ký tự, không dùng ký tự điều khiển." : size >= 200 ? `${size}/240` : "");
    status.hidden = !status.textContent;
  }
  function apply(msg: RoomChatEvent) {
    const id = BigInt(msg.messageId);
    if (BigInt(msg.roomId) !== channel || !id) return;
    if (msg.removed) messages.delete(id);
    else messages.set(id, msg);
  }
  function sort() {
    const ordered = [...messages].sort(([a], [b]) => (a < b ? -1 : a > b ? 1 : 0)).slice(-50);
    messages.clear();
    for (const [key, item] of ordered) messages.set(key, item);
  }
  async function reload() {
    if (channel === undefined || conn.state !== "ready" || loading) return;
    const room = channel,
      attempt = ++version;
    subscription?.();
    loading = true;
    const pending: RoomChatEvent[] = [];
    subscription = client.watchChat(room, (msg) => {
      if (attempt !== version) return;
      if (loading) pending.push(msg);
      const fresh = !msg.removed && !messages.has(BigInt(msg.messageId));
      const follow = nearEnd() || BigInt(msg.userId) === me;
      apply(msg);
      sort();
      render();
      if (fresh && panel.hidden) {
        badge.textContent = String(++unread);
        badge.hidden = false;
      } else if (!panel.hidden && follow) bottom();
      else if (fresh) latest.hidden = false;
    });
    update();
    if (!messages.size) render();
    try {
      if (!room) await client.openLobby();
      if (attempt !== version) return;
      const history = await client.history(room);
      if (attempt !== version) return;
      messages.clear();
      for (const msg of history.messages) apply(msg);
      for (const msg of pending) apply(msg);
      sort();
      error = history.muted ? "Bạn đang bị hạn chế gửi tin." : "";
    } catch {
      if (attempt === version) error = "Chưa tải được lịch sử. Mở lại kênh để thử lại.";
    } finally {
      if (attempt === version) {
        loading = false;
        render();
        if (!panel.hidden) bottom();
        update();
      }
    }
  }
  function clear() {
    version++;
    subscription?.();
    subscription = undefined;
    sending = loading = false;
    channel = view = undefined;
    input.value = error = "";
    messages.clear();
    log.replaceChildren();
    bottom();
    expand(false);
  }
  function sync(user: bigint, next?: RoomView) {
    const room = next ? BigInt(next.roomId) : 0n;
    // Trong ván, đặt nút chat cạnh đồng hồ để không đè lên nút xác nhận hoặc quản lý.
    const header = next?.current && document.querySelector("#table .phase");
    if (header) {
      if (toggle.parentElement !== header) header.append(toggle);
    } else if (toggle.nextElementSibling !== panel) panel.before(toggle);
    // Dùng cùng nút của lượt hiện tại để giữ nguyên kiểm tra quyền và hạn chót.
    const confirm = document.querySelector<HTMLButtonElement>("#ready-to-vote");
    ready.hidden = !confirm || confirm.disabled;
    ready.onclick = () => {
      if (confirm?.isConnected && !confirm.closest("[inert]")) confirm.click();
    };
    back.hidden = !ready.hidden;
    const count = get("chat-count");
    count.hidden = !confirm;
    if (confirm && next?.current) {
      const board = boardOf(next.current);
      count.textContent = `${board.readyToVote.length}/${board.active.length}`;
    }
    if (me === user && channel === room && next?.membershipId === view?.membershipId) {
      const changed =
        next?.host !== view?.host ||
        next?.members.some(
          (m) =>
            !view?.members.some((old) => old.userId === m.userId && old.seat === m.seat && old.nickname === m.nickname),
        );
      view = next;
      if (changed && messages.size) render();
      update();
      return;
    }
    clear();
    me = user;
    channel = room;
    view = next;
    get("chat-title").textContent = room ? "Thảo luận phòng" : "Trò chuyện ở sảnh";
    const title = toggle.querySelector("span");
    if (title) title.textContent = room ? "Thảo luận" : "Chat sảnh";
    expand(false);
    void reload();
  }
  conn.on("state", ({ state }) => {
    if (state === "ready") void reload();
    else {
      version++;
      subscription?.();
      loading = sending = false;
      update();
    }
  });
  input.oninput = () => {
    error = "";
    update();
  };
  form.onsubmit = async (event) => {
    event.preventDefault();
    if (submit.disabled || channel === undefined) return;
    const attempt = version,
      raw = input.value;
    sending = true;
    error = "";
    update();
    try {
      await client.chat(channel, raw.normalize("NFKC").trim());
      if (attempt !== version) return;
      if (input.value === raw) input.value = "";
      sending = false;
      cooldown = true;
      window.setTimeout(() => {
        cooldown = false;
        update();
      }, 1000);
    } catch (e) {
      if (attempt !== version) return;
      sending = false;
      const code = e instanceof GatewayError ? e.code : undefined;
      error =
        code === ErrorCode.RATE_LIMITED
          ? "Chờ một giây rồi gửi lại."
          : code === ErrorCode.PERMISSION_DENIED
            ? "Bạn chưa được phép gửi tin này."
            : "Gửi chưa thành công. Hãy thử lại.";
    } finally {
      if (attempt === version) update();
    }
  };
  return { sync, clear };
}
