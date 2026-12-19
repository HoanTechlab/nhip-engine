import type { Connection, HostedRoom } from "@bzn/net";
import { type RoomMatch, RoomOperation, RoomRole, type RoomView } from "@bzn/protocol";
import { avatar } from "./art.js";
import { freeSeat, seats } from "./session.js";

export interface WaitingOptions {
  minimumPlayers: number;
  startSeconds: number;
  autoPlayers: number;
  result: (screen: RoomScreen, waiting: HTMLElement, match: RoomMatch) => void;
}

type Action = () => Promise<unknown>;
export interface RoomScreen {
  table: HTMLElement;
  me: bigint;
  room: HostedRoom;
  view: RoomView;
  conn: Connection;
  names: Map<bigint, string>;
  result: RoomMatch | undefined;
  run: (action: Action) => Promise<void>;
  bot: Action | undefined;
  replay: Action;
  leave: Action;
  solo: boolean;
  inviteTo: (room: HostedRoom, privateRoom: boolean) => void;
}
export const node = <K extends keyof HTMLElementTagNameMap>(tag: K, text = "", css = "") => {
  const n = document.createElement(tag);
  n.className = css;
  n.textContent = text;
  return n;
};
export const wrap = (css: string, ...items: (HTMLElement | string)[]) => {
  const n = node("div", "", css);
  n.append(...items);
  return n;
};
export const label = (text: string) => node("div", text, "eyebrow");
export const note = (text: string) => node("p", text, "note");
export const title = (text: string) => node("h3", text);
export function portrait(s: RoomScreen, id: bigint) {
  return avatar(s.view.members.find((m) => m.userId === id && m.seated)?.seat ?? Number(id % 12n));
}
export function micBadge(s: RoomScreen, id: bigint) {
  const badge = id === s.me ? node("span", "", "voice-badge") : node("button", "", "voice-badge");
  badge.dataset.speaker = String(id);
  badge.hidden = true;
  return badge;
}
export function action(s: RoomScreen, text: string, task: Action, css = "") {
  const b = node("button", text, css);
  b.type = "button";
  b.onclick = () => s.run(task);
  return b;
}
export function person(s: RoomScreen, id: bigint) {
  const name = s.names.get(id) ?? `Ghế ${String(id)}`;
  const dup = Array.from(s.names.values()).filter((n) => n === name).length > 1;
  return name + (dup ? ` #${id}` : "") + (id === s.me ? " (bạn)" : "");
}

export function roster(s: RoomScreen, activeIds?: readonly bigint[], speakingText = "Đang chơi") {
  const { view, room, me } = s;
  const members = seats(view);
  const list = wrap("panel roster", label(`NGƯỜI CHƠI · ${members.length} / ${view.capacity}`));
  const playing = view.current;
  for (const m of members) {
    const id = m.userId;
    const active = activeIds?.includes(id) ?? playing?.players.includes(id);
    const speaker = playing?.turnPlayer === id;
    const state = !playing
      ? id === view.host
        ? view.startDeadlineMs
          ? "Có thể bắt đầu"
          : "Đợi người chơi"
        : m.ready
          ? "Sẵn sàng"
          : "Đang chờ"
      : !active
        ? "Đã bị loại"
        : speaker
          ? speakingText
          : "Đang chơi";
    const status = [id === view.host ? "Chủ phòng" : "", s.bot && id >= 10000n ? "Máy" : "", state]
      .filter(Boolean)
      .join(" · ");
    const row = wrap(
      `member${speaker ? " speaking" : ""}${active === false ? " out" : ""}`,
      portrait(s, id),
      wrap("who", node("strong", person(s, id)), node("small", status)),
    );
    if (!playing) row.querySelector(".who")?.append(micBadge(s, id));
    if (view.host === me && id !== me && !s.solo) {
      const b = playing
        ? action(
            s,
            m.removeAfter ? "Hủy hẹn" : "Hẹn mời ra",
            () => room.schedule(id, playing.match, !m.removeAfter),
            "small bare",
          )
        : action(s, "Mời ra", () => room.kick(id, view.lastMatch), "small bare");
      b.title = playing ? "Thực hiện sau khi hết ván" : "Mời người này rời phòng";
      row.append(b);
    } else if (!playing && m.ready && id !== view.host) row.append(node("strong", "✓", "check"));
    list.append(row);
  }
  for (const m of view.members.filter((m) => !m.seated)) {
    list.append(
      wrap(
        "member guest",
        portrait(s, m.userId),
        wrap(
          "who",
          node("strong", person(s, m.userId)),
          node(
            "small",
            (m.userId === view.host ? "Chủ phòng · " : "") + (m.role === RoomRole.OBSERVER ? "Khán giả" : "Đợi ghế"),
          ),
        ),
      ),
    );
  }
  return list;
}

export function waitingRoom(s: RoomScreen, options: WaitingOptions) {
  const { me, view, room } = s;
  const mine = view.members.find((m) => m.userId === me);
  const group = seats(view);
  const host = me === view.host;
  const guests = group.filter((m) => m.userId !== view.host);
  const ready = guests.filter((m) => m.ready).length;
  const canStart = view.startDeadlineMs > 0n;
  const waiting = wrap("panel welcome");
  const result = s.result;
  const { autoPlayers } = options;
  const minimumPlayers = view.profile?.minimumPlayers || options.minimumPlayers;
  const startSeconds = view.profile?.hostStartSeconds || options.startSeconds;
  if (result) options.result(s, waiting, result);
  else {
    waiting.append(
      label(host ? "BẠN LÀ CHỦ PHÒNG" : "PHÒNG CHỜ"),
      node("h2", canStart ? "Mọi người đã sẵn sàng" : "Tập hợp đồng đội"),
    );
    if (!canStart)
      waiting.append(
        node(
          "p",
          host
            ? `Khi có ít nhất ${minimumPlayers} người chơi và những người khác đã sẵn sàng, bạn có ${startSeconds} giây để bắt đầu.`
            : mine?.seated
              ? "Chọn Sẵn sàng khi bạn muốn chơi. Chủ phòng sẽ bắt đầu ván."
              : `Cần ít nhất ${minimumPlayers} người ngồi chơi để bắt đầu.`,
        ),
      );
  }
  const buttons = wrap("row buttons");
  if (mine?.seated) {
    if (!host)
      buttons.append(
        action(
          s,
          mine.ready ? "Hủy sẵn sàng" : result ? "Sẵn sàng chơi lại" : "Sẵn sàng",
          () => room.ready(!mine.ready),
          mine.ready ? "" : "primary",
        ),
      );
  } else if (mine?.role === RoomRole.PLAYER) {
    const seat = freeSeat(view);
    if (seat !== undefined) buttons.append(action(s, "Ngồi vào ghế", () => room.takeSeat(seat), "primary"));
  } else waiting.append(note("Bạn là khán giả. Chỉ người tham gia ván mới xem được kết quả."));
  if (host) {
    if (s.bot && group.length < view.capacity && (!s.solo || group.length < autoPlayers))
      buttons.append(action(s, "+ Thêm máy", s.bot));
    if (s.solo && group.length === autoPlayers) buttons.append(action(s, "Chơi lại", s.replay, "primary"));
    else {
      const begin = action(s, "Bắt đầu", () => room.start(view.lastMatch), "primary");
      begin.id = "start-match";
      begin.disabled = !canStart;
      buttons.append(begin);
    }
  }
  if (!s.solo && canStart) {
    const clock = node("span", "", "clock");
    clock.id = "start-left";
    clock.setAttribute("role", "timer");
    const prompt = node("strong", host ? "Đến lượt bạn bắt đầu" : `Chờ ${person(s, view.host)} bắt đầu`);
    prompt.setAttribute("role", "status");
    waiting.append(
      wrap("start-window", prompt, clock),
      node("p", "Hết giờ, quyền chủ phòng sẽ chuyển cho người chơi khác.", "start-hint"),
    );
  } else if (!s.solo) {
    const count = guests.length ? `${ready}/${guests.length} người đã sẵn sàng (trừ chủ phòng)` : "";
    const missing = group.length < minimumPlayers ? `Cần thêm ${minimumPlayers - group.length} người` : "";
    waiting.append(note([count, missing].filter(Boolean).join(" · ")));
  }
  waiting.append(buttons);
  return wrap("grid waiting", roster(s), waiting);
}

export function ballot(s: RoomScreen, match: RoomMatch) {
  const row = wrap("row manage");
  if (!match.players.includes(s.me)) return row;
  const vote = s.view.vote;
  // Người đã rời ván không còn phiếu; máy chủ chỉ chờ những người chơi còn trong phòng.
  const voters = match.players.filter((id) =>
    s.view.members.some((m) => m.userId === id && m.role === RoomRole.PLAYER),
  );
  if (!vote)
    row.append(
      note("Cần mọi người còn trong ván đồng ý để hủy kết quả."),
      action(s, "Xin chơi lại", () => s.room.propose(match.match, "RESTART"), "small bare"),
      action(s, "Xin dừng ván", () => s.room.propose(match.match, "STOP"), "small bare"),
    );
  else {
    row.append(
      note(
        (vote.proposal === RoomOperation.STOP ? "Dừng ván" : "Chơi lại từ đầu") +
          " và hủy kết quả · " +
          vote.approvals.filter((id) => voters.includes(id)).length +
          "/" +
          voters.length +
          " đồng ý",
      ),
    );
    if (!vote.approvals.includes(s.me))
      row.append(
        action(s, "Đồng ý", () => s.room.vote(match.match, vote.voteId, true), "small primary"),
        action(s, "Từ chối", () => s.room.vote(match.match, vote.voteId, false), "small"),
      );
  }
  return row;
}
export function roomBar(s: RoomScreen) {
  const { room, view, me } = s;
  const bar = wrap("strip");
  bar.append(node("strong", s.solo ? "Chơi với máy" : `Phòng ${room.roomId}`, "number"));
  if (!s.solo) {
    bar.append(node("span", view.inviteOnly ? "Riêng tư" : "Công khai", "privacy"));
    if (!view.inviteOnly || me === view.host) {
      const share = node("button", "Mời bạn", "small");
      share.id = "share";
      share.onclick = () => s.inviteTo(room, view.inviteOnly);
      bar.append(share);
    }
  }
  const stay = action(s, "Tôi vẫn ở đây", () => room.stay(), "small");
  stay.id = "stay";
  stay.dataset.expires = String(view.members.find((m) => m.userId === me)?.idleDeadlineMs ?? 0n);
  bar.append(stay, action(s, "Rời phòng", s.leave, "bare small"));
  return bar;
}

export function tickWaiting(view: RoomView, now: number) {
  const start = document.getElementById("start-left");
  if (start && !view.current) {
    const seconds = Math.max(0, Math.ceil((Number(view.startDeadlineMs) - now) / 1000));
    start.textContent = `${seconds}s`;
    start.classList.toggle("urgent", seconds <= 7);
    const begin = document.querySelector<HTMLButtonElement>("#start-match");
    if (begin) begin.disabled = seconds === 0;
    const chatClock = document.getElementById("chat-clock");
    if (chatClock) chatClock.textContent = start.textContent;
  }
  const reminder = document.getElementById("stay");
  if (reminder) reminder.hidden = Number(reminder.dataset.expires) - now > 60000;
}
