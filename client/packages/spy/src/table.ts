import type { Connection, HostedRoom } from "@bzn/net";
import { type RoomMatch, RoomOperation, RoomRole, type RoomView } from "@bzn/protocol";
import { avatar } from "./art.js";
import { type Board, boardOf, choices, freeSeat, handOf, move, Outcome, Phase, roleSummary, seats } from "./game.js";
import { inviteTo } from "./invitations.js";
import { endStage, enterStage, stageOf } from "./phase.js";
import { newCard, showCard } from "./secret.js";

type Action = () => Promise<unknown>;
interface Screen {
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
}
const node = <K extends keyof HTMLElementTagNameMap>(tag: K, text = "", css = "") => {
  const n = document.createElement(tag);
  n.className = css;
  n.textContent = text;
  return n;
};
const wrap = (css: string, ...items: (HTMLElement | string)[]) => {
  const n = node("div", "", css);
  n.append(...items);
  return n;
};
const label = (text: string) => node("div", text, "eyebrow");
const note = (text: string) => node("p", text, "note");
const title = (text: string) => node("h3", text);
function portrait(s: Screen, id: bigint) {
  return avatar(s.view.members.find((m) => m.userId === id && m.seated)?.seat ?? Number(id % 12n));
}
function micBadge(s: Screen, id: bigint) {
  const badge = id === s.me ? node("span", "", "voice-badge") : node("button", "", "voice-badge");
  badge.dataset.speaker = String(id);
  badge.hidden = true;
  return badge;
}
function action(s: Screen, text: string, task: Action, css = "") {
  const b = node("button", text, css);
  b.type = "button";
  b.onclick = () => s.run(task);
  return b;
}
function person(s: Screen, id: bigint) {
  const name = s.names.get(id) ?? `Ghế ${String(id)}`;
  const dup = Array.from(s.names.values()).filter((n) => n === name).length > 1;
  return name + (dup ? ` #${id}` : "") + (id === s.me ? " (bạn)" : "");
}

function roster(s: Screen, board?: Board) {
  const { view, room, me } = s;
  const members = seats(view);
  const list = wrap("panel roster", label(`NGƯỜI CHƠI · ${members.length} / ${view.capacity}`));
  const playing = view.current;
  for (const m of members) {
    const id = m.userId;
    const active = board?.active.includes(id);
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
          ? "Đang mô tả"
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

function lobby(s: Screen) {
  const { me, view, room } = s;
  const mine = view.members.find((m) => m.userId === me);
  const group = seats(view);
  const host = me === view.host;
  const guests = group.filter((m) => m.userId !== view.host);
  const ready = guests.filter((m) => m.ready).length;
  const canStart = view.startDeadlineMs > 0n;
  const waiting = wrap("panel welcome");
  const result = s.result;
  if (result) {
    const board = boardOf(result);
    const end = board.reveal;
    if (end) {
      waiting.classList.add("result");
      const winner =
        end.outcome === Outcome.CITIZENS
          ? "Phe dân thắng"
          : end.outcome === Outcome.SPIES
            ? "Gián điệp thắng"
            : end.outcome === Outcome.MR_WHITE
              ? "Mr. White đoán đúng và thắng"
              : "Hai phe hòa";
      waiting.append(
        label(`KẾT QUẢ · VÁN ${result.match}`),
        node("h2", winner),
        wrap(
          "words",
          wrap("word", label("TỪ CỦA DÂN"), title(end.commonWord)),
          wrap("word spy", label("TỪ GIÁN ĐIỆP"), title(end.spyWord)),
        ),
        node("strong", `Gián điệp là ${end.spies.map((id) => person(s, id)).join(", ")}`, "agents"),
      );
      if (end.mrWhite) waiting.append(node("strong", `Mr. White là ${person(s, end.mrWhite)}`, "agents"));
      const points = result.scores.find((p) => p.userId === me)?.points;
      waiting.append(note(`Bạn nhận ${String(points ?? 0n)} điểm · ${board.round} vòng`));
      const recap = node("details");
      recap.append(node("summary", "Xem lại diễn biến"), evidence(s, board));
      waiting.append(recap);
    }
  } else {
    waiting.append(
      label(host ? "BẠN LÀ CHỦ PHÒNG" : "PHÒNG CHỜ"),
      node("h2", canStart ? "Mọi người đã sẵn sàng" : "Tập hợp đồng đội"),
    );
    if (!canStart)
      waiting.append(
        node(
          "p",
          host
            ? "Khi có ít nhất 3 người chơi và những người khác đã sẵn sàng, bạn có 45 giây để bắt đầu."
            : mine?.seated
              ? "Chọn Sẵn sàng khi bạn muốn chơi. Chủ phòng sẽ bắt đầu ván."
              : "Cần ít nhất 3 người ngồi chơi để bắt đầu.",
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
    if (s.bot && group.length < view.capacity && (!s.solo || group.length < 4))
      buttons.append(action(s, "+ Thêm máy", s.bot));
    if (s.solo && group.length === 4) buttons.append(action(s, "Chơi lại", s.replay, "primary"));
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
    const missing = group.length < 3 ? `Cần thêm ${3 - group.length} người` : "";
    waiting.append(note([count, missing].filter(Boolean).join(" · ")));
  }
  waiting.append(buttons);
  return wrap("grid waiting", roster(s), waiting);
}

function evidence(s: Screen, board: Board) {
  const log = wrap("log");
  for (let i = board.round; i >= 1; i--) {
    const group = wrap("round");
    group.append(label(`VÒNG ${i}`));
    const clues = board.clues.filter((c) => c.round === i);
    if (!clues.length) group.append(note("Đang chờ mô tả đầu tiên…"));
    for (const clue of clues)
      group.append(
        wrap(
          "clue",
          portrait(s, clue.player),
          wrap(
            "who",
            node("small", person(s, clue.player)),
            node("span", clue.text || "Đã bỏ lượt", clue.text ? "" : "muted"),
          ),
        ),
      );
    for (const tally of board.tallies.filter((t) => t.round === i)) {
      const totals = tally.counts.map((c) => `${person(s, c.candidate)} · ${c.votes}`).join("   /   ");
      const top = Math.max(...tally.counts.map((c) => c.votes));
      const summary = tally.eliminated
        ? `${person(s, tally.eliminated)} bị loại`
        : !tally.runoff && top > 0
          ? "Hòa phiếu, mở lượt bầu phụ"
          : "Không ai bị loại";
      group.append(wrap("tally", node("strong", summary), note(totals)));
    }
    log.append(group);
  }
  return log;
}

const voteCount = (board: Board) => `${board.submitted}/${board.active.length} người đã bỏ phiếu`;

function updateReady(table: HTMLElement, board: Board, me: bigint) {
  const total = `${board.readyToVote.length}/${board.active.length}`;
  const count = table.querySelector(".ready-count");
  if (count) count.textContent = `${total} người đã sẵn sàng`;
  for (const tile of table.querySelectorAll<HTMLElement>("[data-discussant]")) {
    const ready = board.readyToVote.includes(BigInt(tile.dataset.discussant ?? "0"));
    tile.classList.toggle("confirmed", ready);
    const flag = tile.querySelector(".ready-flag");
    if (flag) flag.textContent = ready ? "✓ Sẵn sàng" : "Đang trao đổi";
  }
  const button = table.querySelector<HTMLButtonElement>("#ready-to-vote");
  if (button && board.readyToVote.includes(me)) {
    button.textContent = "✓ Đã sẵn sàng";
    button.disabled = true;
  }
}

function input(s: Screen, board: Board, match: RoomMatch) {
  const { view, me, room, conn } = s;
  const hand = handOf(view);
  const box = wrap("panel control");
  const count = node("strong", "", "ready-count");
  count.setAttribute("role", "status");
  if (board.phase === Phase.GUESS) {
    if (match.turnPlayer !== me || !hand?.mrWhite) {
      box.append(
        title(`${person(s, match.turnPlayer)} là Mr. White`),
        note("Mr. White đang đoán từ của Dân. Đoán đúng sẽ thắng một mình."),
      );
      return box;
    }
    box.append(title("Bạn có một lần đoán"), note("Đoán đúng từ của Dân để thắng một mình. Có thể gõ không dấu."));
    const form = node("form");
    const field = node("input");
    field.id = "guess";
    field.placeholder = "Từ của Dân…";
    field.setAttribute("aria-label", "Đoán từ của Dân");
    field.maxLength = 60;
    field.required = true;
    field.autocomplete = "off";
    const submit = node("button", "Gửi đáp án", "primary");
    submit.type = "submit";
    form.append(field, submit);
    form.onsubmit = (e) => {
      e.preventDefault();
      const guess = field.value.trim();
      if (guess) void s.run(() => move(room, conn, match, { guess }));
    };
    box.append(form);
    return box;
  }
  if (!hand) {
    box.append(
      label("KHÁN GIẢ"),
      title("Đang quan sát"),
      note("Bạn có thể xem các gợi ý. Chỉ người trong ván nhận thẻ và được bỏ phiếu."),
    );
    if (board.phase === Phase.DISCUSSION) box.append(count);
    return box;
  }
  const open = node("button", hand.mrWhite ? "Xem thẻ" : "Xem từ", "small see-word");
  open.type = "button";
  open.onclick = showCard;
  box.append(open);
  if (!board.active.includes(me)) {
    box.append(title("Bạn đã bị loại"), note("Tiếp tục quan sát. Bạn vẫn nhận điểm nếu phe mình thắng."));
    if (board.phase === Phase.DISCUSSION) box.append(count);
    return box;
  }
  if (board.phase === Phase.CLUE) {
    if (match.turnPlayer !== me) {
      box.append(
        title("Đợi đến lượt"),
        note(`${person(s, match.turnPlayer)} đang mô tả. Chuẩn bị một gợi ý thật khéo nhé.`),
      );
      return box;
    }
    box.append(
      title("Đến lượt bạn"),
      note(
        hand.mrWhite
          ? "Bạn không có từ. Hãy dựa vào gợi ý của cả phòng."
          : "Mô tả mà không nhắc từ của bạn hoặc lặp gợi ý cũ.",
      ),
    );
    const form = node("form");
    const field = node("input");
    field.placeholder = "Nhập mô tả…";
    field.id = "clue";
    field.minLength = 2;
    field.maxLength = 60;
    field.required = true;
    field.autocomplete = "off";
    field.setAttribute("aria-label", "Mô tả của bạn");
    const submit = node("button", "Gửi mô tả", "primary");
    submit.type = "submit";
    form.append(
      field,
      wrap(
        "row",
        submit,
        action(s, "Bỏ lượt", () => move(room, conn, match, { pass: true }), "bare"),
      ),
    );
    form.onsubmit = (e) => {
      e.preventDefault();
      void s.run(() => move(room, conn, match, { clue: field.value.trim() }));
    };
    box.append(form);
  } else if (board.phase === Phase.DISCUSSION) {
    const confirm = action(s, "Sẵn sàng bỏ phiếu", () => move(room, conn, match, { readyToVote: true }), "primary");
    confirm.id = "ready-to-vote";
    box.append(
      title(s.solo ? "Xem lại các gợi ý" : "Cùng bàn xem ai đáng ngờ"),
      note("Bỏ phiếu bắt đầu khi tất cả sẵn sàng hoặc hết giờ."),
      wrap("discussion-actions", count, confirm),
    );
  } else {
    box.append(
      title(board.phase === Phase.VOTE ? "Ai đáng ngờ nhất?" : "Bầu lại giữa các ghế hòa"),
      node("p", voteCount(board), "note submitted"),
    );
    const summary = node(
      "p",
      hand.votedFor
        ? `Đã bầu ${person(s, hand.votedFor)}. Chọn người khác để đổi hoặc bấm Hủy bầu.`
        : "Bấm Bầu trên thẻ người bạn nghi ngờ.",
      "choice-status",
    );
    summary.setAttribute("role", "status");
    box.append(summary, note("Phiếu được giữ kín và tự chốt khi hết giờ."));
  }
  return box;
}

function tiles(s: Screen, board: Board, match: RoomMatch, animate: boolean) {
  const grid = wrap(`tiles size-${match.players.length}`);
  const hand = handOf(s.view);
  const targets = hand ? choices(board, s.me) : [];
  const newest = board.clues.at(-1);
  for (const id of match.players) {
    const live = board.active.includes(id);
    const turn = id === match.turnPlayer;
    const name = person(s, id);
    const card = wrap("tile");
    card.classList.toggle("own", id === s.me);
    card.classList.toggle("speaking", turn);
    card.classList.toggle("out", !live && !turn);
    const info = wrap("identity", portrait(s, id), node("strong", name), micBadge(s, id));
    card.append(info);
    const clues = board.clues.filter((c) => c.player === id);
    for (const c of clues) {
      const latest = c === newest && animate;
      card.append(
        wrap(
          `hint${latest ? " fresh" : ""}`,
          node("b", `V${c.round}`),
          node("span", c.text || "Bỏ lượt", c.text ? "" : "muted"),
        ),
      );
    }
    if (turn && board.phase === Phase.GUESS) {
      card.append(node("span", "Mr. White đang đoán", "ready-flag"));
    } else if (!live) {
      card.append(node("span", "BỊ LOẠI", "stamp"));
    } else if (board.phase === Phase.DISCUSSION) {
      card.dataset.discussant = String(id);
      card.append(node("span", "", "ready-flag"));
    } else if (turn) {
      card.append(wrap("typing", node("i"), node("i"), node("i")));
    } else if (!clues.length && board.phase === Phase.CLUE) card.append(node("small", "Chưa có gợi ý", "empty"));
    if (targets.includes(id)) {
      const selected = hand?.votedFor === id;
      const caption = selected ? "Hủy bầu" : "Bầu";
      const button = action(
        s,
        caption,
        () => move(s.room, s.conn, match, selected ? { cancelVote: true } : { vote: id }),
        "pick",
      );
      button.setAttribute("aria-label", `${caption} ${name}`);
      button.setAttribute("aria-pressed", String(selected));
      card.append(button);
    }
    grid.append(card);
  }
  return grid;
}

function ballot(s: Screen, match: RoomMatch) {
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
export function tick(room: HostedRoom, view: RoomView, now: number) {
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
  const clock = document.getElementById("clock");
  if (view.current && clock) {
    const ms = Math.max(0, room.remainingMs(view.current) ?? 0);
    const seconds = Math.ceil(ms / 1000);
    const line = document.querySelector<HTMLProgressElement>("#time-left");
    if (line) line.value = ms;
    const secret = document.querySelector(".card-timer");
    if (secret)
      secret.textContent = `${document.getElementById("table")?.dataset.myTurn ? "Đến lượt bạn" : "Lượt hiện tại"} còn ${seconds} giây`;
    clock.textContent = `${seconds}s`;
    clock.classList.toggle("urgent", seconds <= 7);
    const chatClock = document.getElementById("chat-clock");
    if (chatClock) chatClock.textContent = clock.textContent;
    for (const ready of document.querySelectorAll<HTMLElement>("#ready-to-vote, #chat-ready"))
      ready.inert = seconds === 0;
    for (const pick of document.querySelectorAll<HTMLButtonElement>("button.pick")) pick.disabled = seconds === 0;
    const form = document.querySelector<HTMLFormElement>(".control form");
    if (form) form.inert = seconds === 0;
  }
  const reminder = document.getElementById("stay");
  if (reminder) reminder.hidden = Number(reminder.dataset.expires) - now > 60000;
}

export function display(s: Screen) {
  const { view, room, table, me } = s;
  const match = view.current;
  const marker = `${String(view.roomId)}-${match?.match ?? 0n}`;
  const turn = `${marker}-${match?.turn}`;
  const changed = table.dataset.turn !== turn;
  // Giữ nguyên biểu mẫu khi các phiếu đến đồng thời, kể cả giữa lúc nhấn và thả chuột.
  // Chỉ dựng lại các nút bầu khi chính mình đổi phiếu hoặc khi chuyển lượt.
  const voted = String(handOf(view)?.votedFor ?? 0n);
  if (
    match &&
    !changed &&
    table.dataset.host === String(view.host) &&
    table.dataset.voted === voted &&
    table.querySelector(".control")
  ) {
    const board = boardOf(match);
    if (board.phase === Phase.DISCUSSION) updateReady(table, board, me);
    const submitted = table.querySelector(".submitted");
    if (submitted) submitted.textContent = voteCount(board);
    table.querySelector(".roster")?.replaceWith(roster(s, board));
    table.querySelector(".manage")?.replaceWith(ballot(s, match));
    const stay = table.querySelector<HTMLElement>("#stay");
    if (stay) stay.dataset.expires = String(view.members.find((m) => m.userId === me)?.idleDeadlineMs ?? 0n);
    tick(room, view, s.conn.serverNow());
    return;
  }
  table.dataset.host = String(view.host);
  table.dataset.voted = voted;
  const prev = table.dataset.match === marker;
  const rosterOpen = table.querySelector<HTMLDetailsElement>(".room-tools")?.open;
  const prevRound = table.dataset.round;
  const prevClues = Number(table.dataset.clues);
  table.dataset.turn = turn;
  table.dataset.match = marker;
  const bar = wrap("strip");
  bar.append(node("strong", s.solo ? "Chơi với máy" : `Phòng ${room.roomId}`, "number"));
  if (!s.solo) {
    bar.append(node("span", view.inviteOnly ? "Riêng tư" : "Công khai", "privacy"));
    if (!view.inviteOnly || me === view.host) {
      const share = node("button", "Mời bạn", "small");
      share.id = "share";
      share.onclick = () => inviteTo(room, view.inviteOnly);
      bar.append(share);
    }
  }
  const stay = action(s, "Tôi vẫn ở đây", () => room.stay(), "small");
  stay.id = "stay";
  stay.dataset.expires = String(view.members.find((m) => m.userId === me)?.idleDeadlineMs ?? 0n);
  bar.append(stay, action(s, "Rời phòng", s.leave, "bare small"));
  table.replaceChildren(bar);
  if (match) {
    const board = boardOf(match);
    table.dataset.phase = Phase[board.phase];
    const active = board.active.includes(me);
    const myTurn = (board.phase === Phase.CLUE || board.phase === Phase.GUESS) && match.turnPlayer === me;
    table.dataset.myTurn = myTurn ? "yes" : "";
    const clock = node("span", "", "clock");
    clock.id = "clock";
    const hand = handOf(view);
    const header = wrap(
      "phase",
      label(`VÒNG ${board.round}`),
      title(
        board.phase === Phase.CLUE
          ? myTurn
            ? "Đến lượt bạn"
            : `${person(s, match.turnPlayer)} đang mô tả`
          : stageOf(board.phase).label,
      ),
      clock,
    );
    header.querySelector("h3")?.setAttribute("aria-live", "polite");
    const progress = node("progress");
    progress.id = "time-left";
    progress.max = stageOf(board.phase).millis;
    progress.setAttribute("aria-label", "Thời gian còn lại");
    const deck = tiles(s, board, match, !prev || board.clues.length > prevClues);
    const controls = input(s, board, match);
    const history = node("details", "", "summary");
    history.append(node("summary", "Diễn biến và kết quả bỏ phiếu"), evidence(s, board));
    const tools = node("details", "", "room-tools");
    tools.open = !!rosterOpen;
    tools.append(node("summary", view.host === me ? "Quản lý phòng" : "Thành viên"), roster(s, board));
    table.append(header, progress);
    const summary = roleSummary(board);
    if (summary) table.append(node("div", summary, "role-summary"));
    if (match.players.length > 8 || board.phase === Phase.GUESS) table.append(controls, deck);
    else table.append(deck, controls);
    if (board.phase === Phase.DISCUSSION) updateReady(table, board, me);
    if (board.tallies.length) {
      const tally = board.tallies.at(-1);
      if (tally?.eliminated) {
        const notice = wrap("expelled", node("strong", `${person(s, tally.eliminated)} đã bị loại`));
        if (prev && prevRound !== String(board.round)) notice.classList.add("reveal");
        table.append(notice);
      }
    }
    table.append(ballot(s, match), wrap("extras", history, tools));
    table.dataset.round = String(board.round);
    table.dataset.clues = String(board.clues.length);
    if (changed) {
      const reminderKey = myTurn && (room.remainingMs(match) ?? 0) > 0 ? `${me}-${turn}` : undefined;
      enterStage(board, myTurn, !prev || prevRound !== String(board.round), active, reminderKey);
    }
    newCard(marker, hand, summary, board.phase === Phase.CLUE);
  } else {
    if (table.dataset.phase) endStage(!!s.result);
    delete table.dataset.phase;
    newCard(marker);
    table.append(lobby(s));
    if (s.result && table.dataset.result !== String(s.result.match)) {
      table.dataset.result = String(s.result.match);
      table.querySelector(".result")?.classList.add("reveal");
    }
  }
  tick(room, view, s.conn.serverNow());
}
