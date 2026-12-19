import { ChatClient, type Connection, createActionId, HostedRoom, type OpenRoomOptions } from "@bzn/net";
import type { RoomInvitation, RoomMatch } from "@bzn/protocol";
import {
  ballot,
  node,
  person,
  type RoomScreen,
  RoomSession,
  roomBar,
  roster,
  stageHeader,
  tickWaiting,
  waitingRoom,
  wrap,
} from "@bzn/social-room";

type Entry = Omit<OpenRoomOptions, "moduleId" | "rulesVersion">;
const words = (match: RoomMatch) => new TextDecoder().decode(match.publicState).split("\n").filter(Boolean);

/** Ứng dụng giữ mã yêu cầu khi thử lại và tự chọn kênh chia sẻ vé. */
export async function mountWordChain(
  conn: Connection,
  root: HTMLElement,
  entry: Entry,
  share: (ticket: RoomInvitation) => void,
) {
  const owner = conn.pendingOwner;
  if (!owner) throw new Error("Cần kết nối đã xác thực");
  const me = owner.userId;
  const { room, snapshot } = await HostedRoom.open(conn, { ...entry, moduleId: "word-chain", rulesVersion: 2 });
  if (conn.pendingOwner?.userId !== me || snapshot.wallet) throw new Error("Sai phiên hoặc chế độ");
  const feed = new RoomSession();
  const chat = new ChatClient(conn);
  const table = node("section"),
    alert = node("p"),
    log = node("ol"),
    message = node("input"),
    send = node("button", "Gửi tin");
  root.classList.add("word-chain");
  alert.setAttribute("role", "alert");
  log.setAttribute("aria-label", "Tin trong phòng");
  log.setAttribute("aria-live", "polite");
  message.setAttribute("aria-label", "Tin nhắn");
  message.maxLength = 150;
  const form = node("form");
  form.append(message, send);
  root.replaceChildren(node("h1", "Nối Từ"), alert, table, wrap("panel", node("h2", "Trò chuyện"), log, form));
  let closed = false,
    busy = false,
    serial = 0,
    view = snapshot;
  let result: RoomMatch | undefined;
  let pending: { key: string; id: string } | undefined;
  const names = new Map<bigint, string>();
  const cleanups: (() => void)[] = [];
  const close = () => {
    if (closed) return;
    closed = true;
    feed.clear();
    for (const release of cleanups) release();
    root.replaceChildren();
  };
  const leave = async () => {
    try {
      await room.leave();
    } finally {
      close();
    }
  };
  async function run(task: () => Promise<unknown>) {
    if (busy || closed) return;
    busy = true;
    alert.textContent = "";
    try {
      await task();
    } catch {
      if (!closed) alert.textContent = "Chưa thực hiện được. Kiểm tra kết nối, lượt và từ đã dùng.";
    } finally {
      busy = false;
      await refresh();
    }
  }
  function tick() {
    tickWaiting(view, conn.serverNow());
    const current = view.current;
    if (!current) return;
    const ms = room.remainingMs(current) ?? 0;
    const clock = table.querySelector("#clock"),
      progress = table.querySelector<HTMLProgressElement>("progress");
    if (clock) clock.textContent = `${Math.ceil(ms / 1000)} giây`;
    if (progress) progress.value = ms;
    const submit = table.querySelector<HTMLButtonElement>("#play");
    if (submit) submit.disabled = ms === 0 || current.turnPlayer !== me;
  }
  function render() {
    names.clear();
    for (const m of view.members) names.set(m.userId, m.nickname);
    const s: RoomScreen = {
      table,
      me,
      room,
      view,
      conn,
      names,
      result,
      run,
      bot: undefined,
      solo: false,
      leave,
      replay: () => room.start(view.lastMatch),
      inviteTo: () => void run(async () => share(await room.invite())),
    };
    const old = table.querySelector<HTMLInputElement>("#word");
    const focused = document.activeElement === old;
    table.replaceChildren(roomBar(s));
    const current = view.current;
    if (!current) {
      table.append(
        waitingRoom(s, {
          minimumPlayers: 2,
          startSeconds: 45,
          autoPlayers: 0,
          result: (_s, panel, last) =>
            panel.append(node("h2", "Ván đã kết thúc"), node("p", words(last).join(" → ") || "Hết giờ")),
        }),
      );
    } else {
      const mine = current.turnPlayer === me;
      const { header, progress } = stageHeader(
        `Lượt ${current.turn}`,
        mine ? "Đến lượt bạn" : `Đến lượt ${person(s, current.turnPlayer)}`,
        30000,
      );
      const list = node("ol");
      list.setAttribute("aria-label", "Các từ đã nối");
      for (const word of words(current)) list.append(node("li", word));
      const panel = wrap("panel", header, progress, list);
      if (mine) {
        const play = node("form"),
          input = node("input"),
          submit = node("button", "Nối từ");
        const step = `${current.match}/${current.turn}`;
        input.id = "word";
        input.dataset.step = step;
        input.maxLength = 40;
        input.required = true;
        input.setAttribute("aria-label", "Từ tiếp theo");
        if (old?.dataset.step === step) input.value = old.value;
        submit.id = "play";
        play.append(input, submit);
        play.onsubmit = (e) => {
          e.preventDefault();
          const word = input.value.trim();
          const key = `${step}/${word}`;
          if (pending?.key !== key) pending = { key, id: createActionId(conn.serverNow()) };
          const id = pending.id;
          void run(async () => {
            await room.playTurn(current, id, 1, new TextEncoder().encode(word));
            pending = undefined;
          });
        };
        panel.append(play);
      }
      table.append(panel, roster(s, current.players), ballot(s, current));
      if (focused) table.querySelector<HTMLInputElement>("#word")?.focus();
    }
    tick();
  }
  async function refresh() {
    if (closed) return;
    const seq = ++serial;
    try {
      const next = await feed.read();
      if (!next || closed || seq !== serial) return;
      if (next.membershipId !== snapshot.membershipId || conn.pendingOwner?.userId !== me) return close();
      const last =
        !next.current && next.lastMatch > 0n
          ? result?.match === next.lastMatch
            ? result
            : (await room.history()).history.find((m) => m.match === next.lastMatch)
          : undefined;
      if (closed || seq !== serial) return;
      result = last;
      view = next;
      render();
    } catch {
      if (!closed && seq === serial) alert.textContent = "Chờ kết nối lại…";
    }
  }
  let chatRead = 0;
  async function messages() {
    const seq = ++chatRead;
    try {
      const page = await chat.history(room.roomId);
      if (closed || seq !== chatRead) return;
      log.replaceChildren(...page.messages.filter((m) => !m.removed).map((m) => node("li", m.text)));
    } catch {
      if (!closed) alert.textContent = "Chưa tải được tin trong phòng.";
    }
  }
  form.onsubmit = (e) => {
    e.preventDefault();
    const text = message.value.trim();
    if (text)
      void run(async () => {
        await chat.chat(room.roomId, text);
        message.value = "";
        await messages();
      });
  };
  feed.bind(room, {
    refresh: () => void refresh(),
    clear: () => {
      pending = undefined;
    },
  });
  cleanups.push(
    chat.watchChat(room.roomId, () => void messages()),
    conn.on("roomRemoved", (e) => {
      if (e.room === room.roomId && e.membershipId === snapshot.membershipId) close();
    }),
    conn.on("authenticated", (e) => {
      if (e.userId !== me) close();
    }),
    conn.on("state", (e) => {
      if (e.state === "ready") {
        void refresh();
        void messages();
      }
    }),
  );
  const timer = window.setInterval(tick, 250);
  const sync = window.setInterval(() => {
    if (conn.state === "ready") void refresh();
  }, 5000);
  cleanups.push(
    () => window.clearInterval(timer),
    () => window.clearInterval(sync),
  );
  render();
  await Promise.all([refresh(), messages()]);
  return { room, close, leave };
}
