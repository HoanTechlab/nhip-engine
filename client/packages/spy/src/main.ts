import { equals } from "@bufbuild/protobuf";
import {
  Connection,
  createActionId,
  GatewayError,
  HostedRoom,
  IdentityError,
  onAccountChange,
  WebIdentity,
} from "@bzn/net";
import { mountInbox } from "@bzn/notifications";
import { ErrorCode, type RoomMatch, RoomRole, type RoomView, RoomViewSchema } from "@bzn/protocol";
import { discussion, voiceControls } from "@bzn/social-room";
import "@bzn/social-room/chat.css";
import "@bzn/notifications/style.css";
import { directory, invitations, RoomSession, seats } from "@bzn/social-room";
import { SPY_RULES_VERSION } from "./game.js";
import { endStage, useTurnReminder } from "./phase.js";
import { clearCard, hideCard } from "./secret.js";
import { chatControls, display, tick } from "./table.js";

window.addEventListener("pagehide", hideCard);
function el<T extends HTMLElement = HTMLElement>(id: string) {
  return document.getElementById(id) as T;
}
const home = el("home"),
  table = el("table"),
  online = el("online"),
  notice = el("notice");
const nameInput = el<HTMLInputElement>("nickname"),
  code = el<HTMLInputElement>("code");
const trial = import.meta.env.MODE === "trial";
const { closeInvitation, readLink, inviteTo } = invitations(trial);
const key = () => sessionStorage.getItem("spy-key") ?? "";
const demo = (url: string, headers: Record<string, string> = {}) =>
  fetch(url, { method: "POST", headers: { "x-trial-key": key(), ...headers } });
let timer: number | undefined;
const entry = el<HTMLDialogElement>("entry");
const entryAlert = entry.querySelector("[role=alert]") as HTMLElement;
const observerBox = el<HTMLInputElement>("observer");
let invitation: ReturnType<typeof readLink>["ticket"];
function message(text: string) {
  if (entry.open) {
    entryAlert.textContent = text;
    entryAlert.hidden = false;
    return;
  }
  window.clearTimeout(timer);
  notice.textContent = text;
  notice.hidden = false;
  timer = window.setTimeout(() => {
    notice.hidden = true;
  }, 4500);
}
class Feedback extends Error {}
function explain(e: unknown) {
  if (e instanceof Feedback) return e.message;
  if (e instanceof GatewayError) {
    switch (e.code) {
      case ErrorCode.INVALID_ARGUMENT:
        return "Kiểm tra mô tả. Dùng 2–60 ký tự, tránh từ bí mật và gợi ý đã có.";
      case ErrorCode.STALE_STATE:
      case ErrorCode.PHASE_CLOSED:
        return "Phòng vừa chuyển trạng thái. Hãy xem lượt mới.";
      case ErrorCode.RATE_LIMITED:
        return "Bạn thao tác hơi nhanh. Thử lại sau giây lát.";
      case ErrorCode.PERMISSION_DENIED:
      case ErrorCode.NOT_FOUND:
        return invitation
          ? "Liên kết mời không hợp lệ, đã dùng hoặc đã hết hạn. Hãy xin chủ phòng liên kết mới."
          : "Không vào được phòng. Kiểm tra mã phòng. Phòng riêng tư cần liên kết mời.";
    }
  }
  return "Chưa thực hiện được. Hãy kiểm tra kết nối và thử lại.";
}
type Session = { id: number; key: string; token: string; urls: string[]; rooms: number };
async function session(): Promise<Session> {
  const r = await demo("/session");
  if (!r.ok) throw new Feedback("Không lấy được phiên chơi thử.");
  const s: Session = await r.json();
  sessionStorage.setItem("spy-key", s.key);
  return s;
}
function showEntry(create: boolean, shared?: ReturnType<typeof readLink>) {
  invitation = shared?.ticket;
  code.value = shared?.code ?? "";
  code.readOnly = !!invitation;
  observerBox.checked = false;
  el<HTMLInputElement>("private").checked = false;
  (document.querySelector('input[value="public"]') as HTMLInputElement).checked = true;
  el("entry-title").textContent = create ? "Tạo phòng" : invitation ? "Lời mời vào phòng" : "Vào bằng mã";
  el("create-form").hidden = !create;
  el("join-form").hidden = create;
  el("private-notice").hidden = !invitation;
  (observerBox.parentElement as HTMLElement).hidden = !!invitation;
  entryAlert.hidden = true;
  el("entry-name").append(el("player-name"));
  if (!entry.open) entry.showModal();
  (create || code.value ? nameInput : code).select();
}
entry.onclose = () => {
  if (entry.open) return;
  invitation = undefined;
  el("profile").append(el("player-name"));
  if (location.hash) history.replaceState(null, "", location.pathname);
};
function lockHome(locked: boolean) {
  for (const b of document.querySelectorAll<HTMLButtonElement>("[data-needs-server]")) b.disabled = locked;
}
if (trial) {
  const solo = document.createElement("button");
  solo.id = "solo";
  solo.type = "button";
  solo.setAttribute("data-needs-server", "");
  solo.textContent = "Chơi với máy";
  el("modes").append(solo);
}
lockHome(true);
el("guide").onclick = () => el<HTMLDialogElement>("manual").showModal();
el("show-code").onclick = () => showEntry(false);
el("create").onclick = () => showEntry(true);
el("back").onclick = () => entry.close();
const lobbyLink = el<HTMLAnchorElement>("back-lobby");
function allowLobbyLink(enable: boolean) {
  if (enable && !trial) {
    lobbyLink.href = "/";
    lobbyLink.setAttribute("aria-label", "Mật Hội · Về sảnh chung");
  } else {
    lobbyLink.removeAttribute("href");
    lobbyLink.removeAttribute("aria-label");
  }
}
allowLobbyLink(true);

function clearRoomMemory() {
  for (const key of ["spy-owner", "spy-name", "spy-room", "spy-mode", "spy-open"]) sessionStorage.removeItem(key);
}

async function connect() {
  if (!trial) {
    const id = new WebIdentity();
    const firstRoom = Number(import.meta.env.VITE_SPY_FIRST_ROOM ?? 6100);
    const rooms = Number(import.meta.env.VITE_SPY_ROOMS ?? 16);
    if (
      !Number.isInteger(firstRoom) ||
      firstRoom < 1000 ||
      !Number.isInteger(rooms) ||
      rooms < 1 ||
      firstRoom + rooms > 10000
    )
      throw new Feedback("Dải mã phòng chưa hợp lệ.");
    if (location.protocol !== "https:") throw new Feedback("Cần HTTPS để chơi trực tuyến.");
    try {
      await id.getToken();
    } catch (e) {
      if (!(e instanceof IdentityError) || e.status !== 401) throw e;
      await id.guest();
    }
    return { firstRoom, rooms, urls: [`wss://${location.host}/ws`], getToken: id.getToken, identity: id };
  }
  const init = await session();
  let first: string | undefined = init.token;
  return {
    identity: undefined,
    firstRoom: 6100,
    rooms: init.rooms,
    urls: init.urls,
    getToken: async () => {
      if (first) {
        const token = first;
        first = undefined;
        return token;
      }
      const s = await session();
      if (s.id !== init.id) throw new Feedback("Phiên đã thay đổi. Mở lại trang để chơi.");
      return s.token;
    },
  };
}

async function start() {
  const init = await connect();
  const identity = init.identity,
    account = identity?.account;
  const owner = account?.userId ?? (trial ? "trial" : "guest");
  if ((sessionStorage.getItem("spy-owner") ?? "guest") !== owner) clearRoomMemory();
  sessionStorage.setItem("spy-owner", owner);
  let defaultName = account?.nickname;
  // Người chơi có thể đã nhập tên trong lúc chờ xác thực.
  if (nameInput.value === nameInput.defaultValue) {
    nameInput.value =
      (sessionStorage.getItem("spy-room") ? sessionStorage.getItem("spy-name") : defaultName) ??
      sessionStorage.getItem("spy-name") ??
      nameInput.defaultValue;
  }
  function useNickname(nickname: string) {
    const portrait = el("portrait");
    portrait.classList.add("account");
    portrait.textContent = Array.from(nickname)[0]?.toUpperCase() ?? "";
    el("profile").title = `Đã đăng nhập · ${nickname}`;
  }
  if (defaultName) useNickname(defaultName);
  let me = 0n;
  const conn = new Connection({
    urls: init.urls,
    autoSyncBalances: false,
    environment: trial ? "spy-trial" : "spy",
    clientVersion: `spy-${SPY_RULES_VERSION}`,
    platform: "web",
    getToken: init.getToken,
  });
  const voice = voiceControls(conn, message, trial);
  let room: HostedRoom | undefined, view: RoomView | undefined, result: RoomMatch | undefined;
  const feed = new RoomSession();
  const adapter = {
    refresh: () => void refresh(),
    clear: () => {
      voice.clear();
      chat.clear();
      clearCard();
    },
  };
  let busy = false,
    reading = false,
    waiting = false;
  let solo = false;
  const names = new Map<bigint, string>();
  const chat = discussion(conn, names, "spy");
  let switching = false;
  const mail = identity && account ? mountInbox(el("mail"), conn, identity, account.userId, endSession) : undefined;
  if (mail) useTurnReminder(mail.turn);
  function endSession() {
    if (switching) return;
    switching = true;
    feed.clear();
    rooms.destroy();
    mail?.destroy();
    clearCard();
    voice.clear();
    chat.clear();
    conn.signOut();
    clearRoomMemory();
    table.replaceChildren();
    location.replace("/");
  }
  if (identity) {
    const verifySession = async () => {
      if (switching || (!account && room)) return;
      try {
        const profile = await identity.sessionProfile();
        if (profile?.userId !== account?.userId && (account || !room)) return endSession();
        if (profile && account && profile.nickname !== defaultName) {
          defaultName = profile.nickname;
          useNickname(defaultName);
          if (!room && !busy && !entry.open) nameInput.value = defaultName;
        }
      } catch {
        // Khi mạng trở lại, chính kết nối cũng xác thực lại cùng người chơi.
      }
    };
    onAccountChange(verifySession);
    window.addEventListener("pageshow", (event) => {
      if (event.persisted) void verifySession();
    });
    document.addEventListener("visibilitychange", () => {
      if (!document.hidden) void verifySession();
    });
    if (account) {
      const checkError = (error: unknown) => {
        if (error instanceof IdentityError && error.status === 401) endSession();
      };
      conn.on("error", ({ error }) => checkError(error));
      let refreshing = false;
      window.setInterval(async () => {
        if (refreshing || switching || !identity.needsRefresh || conn.state !== "ready") return;
        refreshing = true;
        try {
          await conn.reauthenticate();
        } catch (error) {
          checkError(error);
        } finally {
          refreshing = false;
        }
      }, 10_000);
    }
  }
  const rooms = directory(conn, "spy", init.firstRoom, init.rooms, (number, watch) => {
    if (busy || room || conn.state !== "ready") return;
    code.value = number;
    observerBox.checked = watch;
    void run(() => open("join"));
  });
  const redraw = () => {
    if (!room || !view) return;
    const screen = {
      table,
      inviteTo,
      me,
      room,
      view,
      conn,
      names,
      result,
      run,
      bot: trial ? bot : undefined,
      replay,
      leave,
      solo,
    };
    display(screen);
    if (!solo) {
      voice.sync(room, me, view);
      chat.sync(me, view, chatControls(screen));
    }
  };
  const reset = () => {
    clearCard();
    endStage();
    delete table.dataset.match;
    delete table.dataset.turn;
    delete table.dataset.phase;
    feed.clear();
    room = undefined;
    view = undefined;
    result = undefined;
    names.clear();
    if (me) chat.sync(me);
    sessionStorage.removeItem("spy-room");
    sessionStorage.removeItem("spy-mode");
    if (location.hash) history.replaceState(null, "", location.pathname);
    table.replaceChildren();
    table.hidden = true;
    allowLobbyLink(true);
    home.hidden = false;
    closeInvitation();
    entry.close();
    nameInput.readOnly = false;
    if (defaultName) nameInput.value = defaultName;
    void rooms.refresh();
  };
  async function leave() {
    voice.hangup();
    const current = room;
    if (current) await current.leave();
    reset();
  }
  async function refresh() {
    const current = room;
    if (!current || conn.state !== "ready") return;
    if (reading || busy) {
      waiting = true;
      return;
    }
    reading = true;
    try {
      const next = await feed.read();
      if (!next || current !== room) return;
      if (next.current) result = undefined;
      if (
        !next.current &&
        next.lastMatch &&
        result?.match !== next.lastMatch &&
        (view?.current || !view || next.lastMatch !== view.lastMatch)
      ) {
        const recent = (await current.history()).history.find((m) => m.match === next.lastMatch);
        if (current !== room) return;
        result = recent?.stage === "FINISHED" ? recent : undefined;
      }
      if (!view || !equals(RoomViewSchema, view, next)) {
        if (view && view.host !== next.host) closeInvitation();
        view = next;
        for (const m of next.members) names.set(m.userId, m.nickname);
        redraw();
      }
    } catch (e) {
      if (room !== current) return;
      if (e instanceof GatewayError && e.code === ErrorCode.PERMISSION_DENIED) reset();
      message(explain(e));
    } finally {
      reading = false;
      if (waiting && !busy) {
        waiting = false;
        void refresh();
      }
    }
  }
  async function run(action: () => Promise<unknown>) {
    if (busy) return;
    busy = true;
    table.inert = true;
    lockHome(true);
    notice.hidden = entryAlert.hidden = true;
    try {
      await action();
    } catch (e) {
      if (e instanceof GatewayError && view?.startDeadlineMs && view.host === me) {
        if (e.code === ErrorCode.PERMISSION_DENIED) return message("Quyền chủ phòng vừa chuyển cho người khác.");
        if (e.code === ErrorCode.STALE_STATE) return message("Danh sách sẵn sàng vừa thay đổi. Hãy kiểm tra lại.");
      }
      message(explain(e));
    } finally {
      busy = false;
      table.inert = false;
      lockHome(conn.state !== "ready");
      waiting = false;
      await refresh();
    }
  }
  async function bot() {
    if (!room) return;
    const ticket = await room.invite();
    const r = await demo("/bot", {
      "x-room": String(room.roomId),
      "x-invitation": ticket.invitationId,
      "x-invite-key": ticket.key,
    });
    if (!r.ok) {
      await room.revoke(ticket.invitationId).catch(() => {});
      throw new Feedback("Chưa thêm được máy. Kiểm tra ghế trống.");
    }
  }
  async function replay() {
    const current = room;
    if (!current) return;
    if (solo && view?.host === me) {
      for (let i = 0; i < 15; i++) {
        const fresh = await current.view();
        const roster = seats(fresh);
        if (roster.length >= 4 && roster.every((m) => m.ready)) {
          await current.start(fresh.lastMatch);
          return;
        }
        await new Promise((resolve) => setTimeout(resolve, 250));
      }
    }
  }
  async function open(mode: "solo" | "group" | "join" | "resume") {
    const name = nameInput.value.trim().normalize("NFC");
    if (!name || new TextEncoder().encode(name).length > 48) {
      nameInput.focus();
      throw new Feedback("Nhập biệt danh ngắn từ 1 đến 16 ký tự.");
    }
    sessionStorage.setItem("spy-name", name);
    solo = trial && (mode === "solo" || (mode === "resume" && sessionStorage.getItem("spy-mode") === "solo"));
    let observer =
      mode === "resume" ? sessionStorage.getItem("spy-mode") === "watch" : mode === "join" && observerBox.checked;
    const entering = mode === "join" || mode === "resume";
    const number = entering ? Number(code.value) : 0;
    if (entering && (!Number.isInteger(number) || number < init.firstRoom || number >= init.firstRoom + init.rooms))
      throw new Feedback("Mã phòng không đúng. Hãy nhập 4 số từ chủ phòng.");
    const ticket = mode === "join" ? invitation : undefined;
    const inviteOnly = !entering && (solo || el<HTMLInputElement>("private").checked);
    // Chỉ lưu mã mời. Khóa mời vẫn ở trong phần sau dấu # của liên kết.
    const intent = JSON.stringify([
      String(me),
      mode,
      name,
      number,
      observer,
      inviteOnly,
      ticket?.invitationId,
      SPY_RULES_VERSION,
    ]);
    const pending = sessionStorage.getItem("spy-open");
    const requestId = pending?.slice(36) === intent ? pending.slice(0, 36) : createActionId(conn.serverNow());
    sessionStorage.setItem("spy-open", requestId + intent);
    const opened = await HostedRoom.open(conn, {
      requestId,
      moduleId: "spy",
      rulesVersion: SPY_RULES_VERSION,
      firstRoom: BigInt(init.firstRoom),
      roomCount: init.rooms,
      nickname: name,
      roomId: BigInt(number),
      role: observer ? RoomRole.OBSERVER : RoomRole.PLAYER,
      inviteOnly,
      ...(ticket ? { ticket } : {}),
    }).catch((e: unknown) => {
      if (
        e instanceof GatewayError &&
        [ErrorCode.STALE_STATE, ErrorCode.ACTION_EXPIRED, ErrorCode.DUPLICATE_ACTION_MISMATCH].includes(e.code)
      ) {
        sessionStorage.removeItem("spy-open");
        if (e.code === ErrorCode.STALE_STATE)
          throw new Feedback(
            entering
              ? "Phòng đã hết ghế hoặc vừa đổi nhóm. Hãy kiểm tra lại."
              : "Các phòng đều đang bận. Vui lòng vào một phòng đã có.",
          );
      }
      throw e;
    });
    const joined = opened.snapshot;
    observer = joined.members.find((m) => m.userId === me)?.role === RoomRole.OBSERVER;
    room = opened.room;
    sessionStorage.removeItem("spy-open");
    sessionStorage.setItem("spy-room", String(room.roomId));
    allowLobbyLink(false);
    sessionStorage.setItem("spy-mode", solo ? "solo" : observer ? "watch" : "group");
    feed.bind(room, adapter);
    chat.clear();
    rooms.reset();
    entry.close();
    nameInput.value = name;
    nameInput.readOnly = true;
    home.hidden = true;
    table.hidden = false;
    table.textContent = mode === "solo" ? "Đang mời ba người máy vào phòng…" : "Đang mở phòng…";
    if (trial && mode === "solo") {
      for (let i = 0; i < 3; i++) await bot();
      await room.start(joined.lastMatch);
    }
  }

  conn.on("authenticated", ({ userId }) => {
    if (account && account.userId !== String(userId)) return endSession();
    const different = me && me !== userId;
    me = userId;
    if (different) reset();
  });
  conn.on("state", ({ state }) => {
    const ready = state === "ready";
    online.textContent = ready ? "Đã kết nối" : state === "stopped" ? "Đã ngắt" : "Đang kết nối…";
    online.classList.toggle("ok", ready);
    lockHome(!ready || busy);
    if (!ready) {
      hideCard();
      rooms.reset();
    } else void rooms.refresh();
    if (ready) {
      if (!room && me) chat.sync(me);
      if (room && view && !solo) voice.sync(room, me, view);
      void refresh();
    }
  });
  conn.on("roomRemoved", (e) => {
    if (room?.roomId === e.room && (!view || view.membershipId === e.membershipId)) {
      reset();
      if (e.reason !== "EXIT")
        message(e.reason === "IDLE" ? "Bạn đã rời phòng vì quá lâu không thao tác." : "Bạn đã rời phòng.");
    }
  });
  conn.start();
  await conn.whenReady();
  if (trial) el("solo").onclick = () => run(() => open("solo"));
  el("create-form").onsubmit = (e) => {
    e.preventDefault();
    void run(() => open("group"));
  };
  el("join-form").onsubmit = (e) => {
    e.preventDefault();
    void run(() => open("join"));
  };
  const link = () => {
    try {
      return readLink();
    } catch {
      message("Liên kết mời không hợp lệ. Hãy xin chủ phòng liên kết mới.");
      return undefined;
    }
  };
  window.addEventListener("hashchange", () => {
    const shared = link();
    if (room || busy) return;
    if (shared?.code) showEntry(false, shared);
    else entry.close();
  });
  const shared = link();
  const previous = sessionStorage.getItem("spy-room");
  if (previous && (!shared?.code || shared.code === previous)) {
    code.value = previous;
    await run(async () => {
      try {
        await open("resume");
      } catch (e) {
        reset();
        throw e;
      }
    });
  } else if (shared?.code) showEntry(false, shared);
  window.setInterval(() => {
    if (room) void refresh();
  }, 3000);
  window.setInterval(() => {
    if (room && view) tick(room, view, conn.serverNow());
  }, 250);
  document.addEventListener("visibilitychange", () => {
    if (document.hidden) hideCard();
    else if (room) void refresh();
    else void rooms.refresh();
  });
}
start().catch((e) => {
  online.textContent = "Chưa kết nối";
  message(explain(e));
});
