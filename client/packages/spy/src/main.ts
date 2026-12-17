import { equals } from "@bufbuild/protobuf";
import { Connection, GatewayError, HostedRoom, IdentityError, WebIdentity } from "@bzn/net";
import { ErrorCode, type RoomMatch, RoomRole, type RoomView, RoomViewSchema } from "@bzn/protocol";
import { snow } from "./art.js";
import { discussion } from "./chat.js";
import { freeSeat, seats } from "./game.js";
import { endStage } from "./phase.js";
import { clearCard, hideCard } from "./secret.js";
import { display, tick } from "./table.js";
import { voiceControls } from "./voice.js";

snow();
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
const key = () => sessionStorage.getItem("spy-key") ?? "";
const demo = (url: string, headers: Record<string, string> = {}) =>
  fetch(url, { method: "POST", headers: { "x-trial-key": key(), ...headers } });
let timer: number | undefined;
function message(text: string) {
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
        return "Không vào được phòng. Kiểm tra mã phòng hoặc quyền tham gia.";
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
function joining(enable: boolean) {
  el("modes").hidden = enable;
  el("join-form").hidden = !enable;
  if (enable) code.focus();
}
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
el("show-code").onclick = () => joining(true);
el("back").onclick = () => joining(false);
nameInput.value = sessionStorage.getItem("spy-name") ?? nameInput.value;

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
    return { firstRoom, rooms, urls: [`wss://${location.host}/ws`], getToken: id.getToken };
  }
  const init = await session();
  let first: string | undefined = init.token;
  return {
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
  let me = 0n;
  const conn = new Connection({
    urls: init.urls,
    wallet: false,
    environment: trial ? "spy-trial" : "spy",
    clientVersion: "spy-3",
    platform: "web",
    getToken: init.getToken,
  });
  const voice = voiceControls(conn, message);
  let room: HostedRoom | undefined, view: RoomView | undefined, result: RoomMatch | undefined;
  let off: (() => void) | undefined;
  let busy = false,
    reading = false,
    waiting = false;
  let solo = false;
  const names = new Map<bigint, string>();
  const chat = discussion(conn, names);
  const redraw = () => {
    if (!room || !view) return;
    display({
      table,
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
      message,
    });
    if (!solo) {
      voice.sync(room, me, view);
      chat.sync(me, view);
    }
  };
  const reset = () => {
    clearCard();
    endStage();
    delete table.dataset.match;
    delete table.dataset.turn;
    delete table.dataset.phase;
    voice.clear();
    off?.();
    off = undefined;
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
    home.hidden = false;
    joining(false);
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
      const next = await current.view();
      if (current !== room) return;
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
    notice.hidden = true;
    try {
      await action();
    } catch (e) {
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
    const next = await current.ready();
    if (solo && next.host === me) {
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
  async function createRoom(name: string, privateRoom: boolean) {
    const first = Math.floor(Math.random() * init.rooms);
    for (let i = 0; i < init.rooms; i++) {
      const r = new HostedRoom(conn, BigInt(init.firstRoom + ((first + i) % init.rooms)));
      try {
        return { room: r, snapshot: await r.create(name, privateRoom) };
      } catch (e) {
        if (!(e instanceof GatewayError && e.code === ErrorCode.STALE_STATE)) throw e;
      }
    }
    throw new Feedback("Các phòng đều đang bận. Vui lòng vào một phòng đã có.");
  }
  async function open(mode: "solo" | "group" | "join" | "resume") {
    const name = nameInput.value.trim().normalize("NFC");
    if (!name || new TextEncoder().encode(name).length > 48) {
      nameInput.focus();
      throw new Feedback("Nhập biệt danh ngắn từ 1 đến 16 ký tự.");
    }
    sessionStorage.setItem("spy-name", name);
    solo = trial && (mode === "solo" || (mode === "resume" && sessionStorage.getItem("spy-mode") === "solo"));
    const observer =
      mode === "resume"
        ? sessionStorage.getItem("spy-mode") === "watch"
        : mode === "join" && el<HTMLInputElement>("observer").checked;
    let joined: RoomView;
    if (mode === "join" || mode === "resume") {
      const number = Number(code.value);
      if (!Number.isInteger(number) || number < init.firstRoom || number >= init.firstRoom + init.rooms)
        throw new Feedback("Mã phòng không đúng. Hãy nhập 4 số từ chủ phòng.");
      const r = new HostedRoom(conn, BigInt(number));
      joined = await r.enter(name, observer ? RoomRole.OBSERVER : RoomRole.PLAYER);
      room = r;
    } else {
      const created = await createRoom(name, solo);
      room = created.room;
      joined = created.snapshot;
    }
    sessionStorage.setItem("spy-room", String(room.roomId));
    sessionStorage.setItem("spy-mode", solo ? "solo" : observer ? "watch" : "group");
    off = room.onChange(() => void refresh());
    chat.clear();
    home.hidden = true;
    table.hidden = false;
    table.textContent = mode === "solo" ? "Đang mời ba người máy vào phòng…" : "Đang mở phòng…";
    if (!observer && !joined.current && !joined.members.find((m) => m.userId === me)?.seated) {
      for (let attempt = 0; attempt < 3; attempt++) {
        const seat = freeSeat(joined);
        if (seat === undefined) break;
        try {
          await room.takeSeat(seat);
          break;
        } catch (e) {
          if (!(e instanceof GatewayError && e.code === ErrorCode.STALE_STATE)) throw e;
          joined = await room.view();
          if (joined.current) break;
        }
      }
    }
    if (trial && mode === "solo") {
      for (let i = 0; i < 3; i++) await bot();
      await room.ready();
      await room.start(joined.lastMatch);
    }
  }

  conn.on("authenticated", ({ userId }) => {
    const different = me && me !== userId;
    me = userId;
    if (different) reset();
  });
  conn.on("state", ({ state }) => {
    const ready = state === "ready";
    online.textContent = ready ? "Đã kết nối" : state === "stopped" ? "Đã ngắt" : "Đang kết nối…";
    online.classList.toggle("ok", ready);
    lockHome(!ready || busy);
    if (!ready) hideCard();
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
  el("create").onclick = () => run(() => open("group"));
  el("join-form").onsubmit = (e) => {
    e.preventDefault();
    void run(() => open("join"));
  };
  const invitedRoom = () => new URLSearchParams(location.hash.slice(1)).get("room");
  window.addEventListener("hashchange", () => {
    if (room || busy) return;
    const invitation = invitedRoom();
    code.value = invitation ?? "";
    joining(!!invitation);
  });
  const shared = invitedRoom();
  const previous = sessionStorage.getItem("spy-room");
  if (previous && (!shared || shared === previous)) {
    code.value = previous;
    await run(async () => {
      try {
        await open("resume");
      } catch (e) {
        reset();
        throw e;
      }
    });
  } else if (shared) {
    code.value = shared;
    joining(true);
  }
  window.setInterval(() => {
    if (room) void refresh();
  }, 3000);
  window.setInterval(() => {
    if (room && view) tick(room, view, conn.serverNow());
  }, 250);
  document.addEventListener("visibilitychange", () => {
    if (document.hidden) hideCard();
    else void refresh();
  });
}
start().catch((e) => {
  online.textContent = "Chưa kết nối";
  message(explain(e));
});
