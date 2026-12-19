import type { HostedRoom } from "@bzn/net";
import type { RoomMatch, RoomView } from "@bzn/protocol";
import {
  action,
  ballot,
  type ChatControls,
  label,
  micBadge,
  node,
  note,
  person,
  portrait,
  roomBar,
  roster as roomRoster,
  type RoomScreen as Screen,
  stageHeader,
  tickWaiting,
  title,
  waitingRoom,
  wrap,
} from "@bzn/social-room";
import { type Board, boardOf, choices, handOf, move, Outcome, Phase, roleSummary } from "./game.js";
import { endStage, enterStage, stageOf } from "./phase.js";
import { newCard, showCard } from "./secret.js";

const roster = (s: Screen, board: Board) => roomRoster(s, board.active, "Đang mô tả");

function resultPanel(s: Screen, waiting: HTMLElement, result: RoomMatch) {
  const { me } = s;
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
    const confirm = action(s, "Sẵn sàng bỏ phiếu", () => confirmDiscussion(s, match), "primary");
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

export function tick(room: HostedRoom, view: RoomView, now: number) {
  tickWaiting(view, now);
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
  table.replaceChildren(roomBar(s));
  if (match) {
    const board = boardOf(match);
    table.dataset.phase = Phase[board.phase];
    const active = board.active.includes(me);
    const myTurn = (board.phase === Phase.CLUE || board.phase === Phase.GUESS) && match.turnPlayer === me;
    table.dataset.myTurn = myTurn ? "yes" : "";
    const hand = handOf(view);
    const { header, progress } = stageHeader(
      `VÒNG ${board.round}`,
      board.phase === Phase.CLUE
        ? myTurn
          ? "Đến lượt bạn"
          : `${person(s, match.turnPlayer)} đang mô tả`
        : stageOf(board.phase).label,
      stageOf(board.phase).millis,
    );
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
    table.append(waitingRoom(s, { minimumPlayers: 3, startSeconds: 45, autoPlayers: 4, result: resultPanel }));
    if (s.result && table.dataset.result !== String(s.result.match)) {
      table.dataset.result = String(s.result.match);
      table.querySelector(".result")?.classList.add("reveal");
    }
  }
  tick(room, view, s.conn.serverNow());
}

function confirmDiscussion(s: Screen, match: RoomMatch) {
  if ((s.room.remainingMs(match) ?? 0) <= 0) return Promise.resolve();
  return move(s.room, s.conn, match, { readyToVote: true });
}

export function chatControls(s: Screen): ChatControls {
  const { table, view, me, room } = s;
  const match = view.current;
  const board = match && boardOf(match);
  const active = !!board?.active.includes(me);
  const header = table.querySelector<HTMLElement>(".phase");
  return {
    header,
    active,
    stay() {
      const mine = view.members.find((m) => m.userId === me);
      if (!table.hidden && !table.inert && mine) void s.run(() => room.stay());
    },
    back() {
      const field = table.querySelector<HTMLElement>(
        "#start-match:enabled, #ready-to-vote:enabled, #clue, #guess, button.pick:enabled",
      );
      if (field) field.focus();
      else header?.scrollIntoView({ block: "nearest" });
    },
    primary:
      match && board?.phase === Phase.DISCUSSION && active
        ? {
            label: "Sẵn sàng bỏ phiếu trong chat",
            count: `${board.readyToVote.length}/${board.active.length}`,
            enabled: !board.readyToVote.includes(me),
            invoke: () => {
              if (!table.inert && !table.hidden) void s.run(() => confirmDiscussion(s, match));
            },
          }
        : undefined,
  };
}
