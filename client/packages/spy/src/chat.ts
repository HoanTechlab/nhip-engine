import { ChatClient, type Connection, GatewayError } from "@bzn/net";
import { ErrorCode, type RoomChatEvent, RoomRole, type RoomView } from "@bzn/protocol";
import { avatar } from "@bzn/social-room";
import { boardOf } from "./game.js";

const get = <T extends HTMLElement = HTMLElement>(id: string) => document.getElementById(id) as T;

export function discussion(conn: Connection, names: Map<bigint, string>) {
  const client = new ChatClient(conn);
  const panel = get("chat"),
    log = get("chat-log"),
    toggle = get("chat-toggle");
  const badge = toggle.querySelector("b") as HTMLElement;
  const size = get<HTMLButtonElement>("chat-size");
  const mic = get("mic");
  const micHint = get("mic-hint");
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
  let noticeCursor = 0n;
  let refreshing = false;
  const label = (id: bigint) => (channel && names.get(id)) || `Khách ${id.toString().slice(-5)}`;
  const nearEnd = () => log.scrollHeight - log.scrollTop - log.clientHeight < 40;
  let bookmark: { id: string; offset: number } | undefined;

  // Máy chủ giới hạn một tin mỗi giây cho cả sảnh và phòng, kể cả khi tải lại trang.
  function resumeCooldown() {
    const remaining = Number(sessionStorage.getItem("spy-chat-until")) - Date.now();
    if (!(remaining > 0)) return;
    cooldown = true;
    window.setTimeout(
      () => {
        cooldown = false;
        update();
      },
      Math.min(remaining, 1000),
    );
  }
  resumeCooldown();

  function bottom() {
    bookmark = undefined;
    log.scrollTop = log.scrollHeight;
    latest.hidden = badge.hidden = true;
    unread = 0;
  }
  // Giữ dòng đang đọc khi bề rộng và độ dài mỗi dòng thay đổi.
  function remember() {
    if (panel.hidden) return;
    const lines = log.querySelectorAll<HTMLElement>("[data-id]");
    const line = nearEnd() ? undefined : Array.from(lines).find((el) => el.offsetTop + el.clientHeight > log.scrollTop);
    bookmark = line?.dataset.id ? { id: line.dataset.id, offset: line.offsetTop - log.scrollTop } : undefined;
  }
  function restore() {
    if (panel.hidden) return;
    if (!bookmark) return bottom();
    const line = log.querySelector<HTMLElement>(`[data-id="${bookmark.id}"]`);
    log.scrollTop = line ? line.offsetTop - bookmark.offset : 0;
    if (unread) latest.hidden = false;
    badge.hidden = true;
    unread = 0;
    if (nearEnd()) bottom();
  }
  function layout(open: boolean, large = false) {
    remember();
    panel.hidden = channel === undefined || !open;
    toggle.hidden = channel === undefined || !panel.hidden;
    toggle.setAttribute("aria-expanded", String(!panel.hidden));
    panel.classList.toggle("large", large);
    const title = large ? "Khôi phục kích thước trò chuyện" : "Phóng to trò chuyện";
    size.title = title;
    size.setAttribute("aria-label", title);
    size.querySelector("use")?.setAttribute("href", large ? "#restore" : "#enlarge");
    if (!panel.hidden && narrow.matches) {
      panel.setAttribute("role", "dialog");
      panel.setAttribute("aria-modal", "true");
      // Dùng lại nút mic đang có, không di chuyển các nguồn phát của cuộc gọi.
      if (!panel.contains(mic)) {
        size.before(mic);
        log.before(micHint);
      }
    } else {
      panel.removeAttribute("role");
      panel.removeAttribute("aria-modal");
      if (panel.contains(mic)) {
        get("sound").before(mic);
        get("hangup").after(micHint);
      }
    }
    restore();
  }
  function close() {
    layout(false);
    toggle.focus();
  }
  narrow.addEventListener("change", () => layout(!narrow.matches));
  toggle.onclick = () => {
    layout(true);
    // Trên điện thoại, chỉ mở bàn phím khi người chơi chạm vào ô nhập.
    (narrow.matches || input.disabled ? size : input).focus({ preventScroll: true });
  };
  size.onclick = () => layout(true, !panel.classList.contains("large"));
  // Chỉ kéo ở thanh nắm, để cử chỉ trên tin nhắn luôn cuộn lịch sử.
  const grip = get("chat-grip");
  grip.onpointerdown = (start) => {
    if (!start.isPrimary || start.button !== 0 || !narrow.matches) return;
    // Không để thao tác kéo mặc định của trình duyệt lấy mất sự kiện thả trên thanh nắm.
    start.preventDefault();
    const height = panel.offsetHeight;
    const follow = nearEnd();
    const top = log.scrollTop;
    grip.setPointerCapture(start.pointerId);
    grip.onpointermove = (event) => {
      if (event.pointerId !== start.pointerId) return;
      panel.style.height = `clamp(120px, ${height + start.clientY - event.clientY}px, 100dvh)`;
      if (follow) log.scrollTop = log.scrollHeight;
    };
    grip.onpointerup = grip.onlostpointercapture = (event) => {
      if (event.pointerId !== start.pointerId) return;
      grip.onpointerup = grip.onpointermove = grip.onlostpointercapture = null;
      panel.style.removeProperty("height");
      if (panel.hidden || !narrow.matches) return;
      log.scrollTop = follow ? log.scrollHeight : top;
      if (event.type !== "pointerup") return;
      const delta = event.clientY - start.clientY;
      if (delta < -42) layout(true, true);
      if (delta > 42) {
        if (panel.classList.contains("large")) layout(true);
        else close();
      }
    };
  };
  panel.parentElement?.addEventListener("click", (event) => {
    if (narrow.matches && !panel.hidden && event.target === panel.parentElement) close();
  });
  get("chat-close").onclick = close;
  get("chat-stay").onclick = () => {
    document.querySelector<HTMLButtonElement>("#table:not([hidden], [inert]) #stay:not([hidden])")?.click();
  };
  back.onclick = () => {
    if (narrow.matches) close();
    else layout(true);
    const target = document.querySelector<HTMLElement>(
      "#start-match:enabled, #ready-to-vote:enabled, #clue, #guess, button.pick:enabled",
    );
    if (target) target.focus();
    else document.querySelector(".phase")?.scrollIntoView({ block: "nearest" });
  };
  panel.onkeydown = (e) => {
    if (e.key === "Escape" && !e.isComposing) {
      if (panel.classList.contains("large")) layout(true);
      else close();
      return;
    }
    if (!narrow.matches) return;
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
  log.onscroll = () => {
    if (!panel.hidden && nearEnd()) latest.hidden = true;
  };

  function render() {
    remember();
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
      line.dataset.id = String(msg.messageId);
      if (id === 0n && channel) {
        line.className = "chat-notice";
        line.textContent = msg.text;
        content.append(line);
        continue;
      }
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
    restore();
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
  // Phòng báo mốc đã ghi. Lấy đủ cả lượt vào rồi rời giữa hai lần cập nhật bàn,
  // không mở lại đăng ký chat, không gián đoạn tin đang gửi hoặc tăng số tin chưa đọc.
  async function syncNotices() {
    const target = view?.lastNoticeId ?? 0n;
    if (!channel || conn.state !== "ready" || loading || refreshing || target <= noticeCursor) return;
    const attempt = version;
    refreshing = true;
    try {
      const history = await client.history(channel);
      if (attempt !== version) return;
      for (const msg of history.messages) if (msg.userId === 0n) apply(msg);
      noticeCursor = target;
      sort();
      render();
    } catch {
      // Giữ mốc cũ để thử lại ở lần đồng bộ phòng kế tiếp.
      return;
    } finally {
      if (attempt === version) refreshing = false;
    }
    void syncNotices();
  }
  async function reload() {
    if (channel === undefined || conn.state !== "ready" || loading) return;
    const target = view?.lastNoticeId ?? 0n;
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
      noticeCursor = target;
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
        update();
        void syncNotices();
      }
    }
  }
  function clear() {
    version++;
    subscription?.();
    subscription = undefined;
    sending = loading = false;
    refreshing = false;
    noticeCursor = 0n;
    channel = view = undefined;
    input.value = error = "";
    messages.clear();
    log.replaceChildren();
    bottom();
    layout(false);
  }
  function sync(user: bigint, next?: RoomView) {
    const room = next ? BigInt(next.roomId) : 0n;
    // Trong ván, đặt nút chat cạnh đồng hồ để không đè lên nút xác nhận hoặc quản lý.
    const header = next?.current && document.querySelector("#table .phase");
    if (header) {
      if (toggle.parentElement !== header) header.append(toggle);
    } else if (toggle.nextElementSibling !== panel) panel.before(toggle);
    if (!next?.current) {
      const stage = get("chat-stage");
      stage.hidden = !next?.startDeadlineMs;
      if (!stage.hidden) {
        stage.dataset.phase = "START";
        get("chat-phase").textContent = next?.host === user ? "Đến lượt bạn bắt đầu" : "Chờ chủ phòng";
        back.textContent = "Về phòng";
      }
    }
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
        next?.members.length !== view?.members.length ||
        next?.members.some(
          (m) =>
            !view?.members.some((old) => old.userId === m.userId && old.seat === m.seat && old.nickname === m.nickname),
        );
      view = next;
      void syncNotices();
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
    layout(!narrow.matches);
    void reload();
  }
  conn.on("state", ({ state }) => {
    if (state === "ready") void reload();
    else {
      version++;
      subscription?.();
      refreshing = loading = sending = false;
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
      sessionStorage.setItem("spy-chat-until", String(Date.now() + 1000));
      resumeCooldown();
      if (attempt !== version) return;
      if (input.value === raw) input.value = "";
      sending = false;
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
