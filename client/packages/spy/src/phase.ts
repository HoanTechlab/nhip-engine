import { type Board, Phase } from "./game.js";
import { remindMe } from "./reminder.js";
import { hideCard } from "./secret.js";

export function stageOf(phase: Phase) {
  switch (phase) {
    case Phase.CLUE:
      return { label: "Mô tả", millis: 40_000, icon: "eye", heading: "Lượt mô tả", tip: "Lắng nghe các gợi ý" };
    case Phase.DISCUSSION:
      return {
        label: "Thảo luận",
        millis: 45_000,
        icon: "bubble",
        heading: "Cùng thảo luận",
        tip: "Trao đổi trước khi bỏ phiếu",
      };
    case Phase.GUESS:
      return {
        label: "Mr. White đoán từ",
        millis: 20_000,
        icon: "eye",
        heading: "Lượt đoán của Mr. White",
        tip: "Đoán đúng từ của Dân sẽ thắng riêng",
      };
    case Phase.VOTE:
      return {
        label: "Bỏ phiếu",
        millis: 25_000,
        icon: "ballot-box",
        heading: "Bắt đầu bỏ phiếu",
        tip: "Bấm Bầu để chọn · Hết giờ tự chốt",
      };
    case Phase.RUNOFF:
      return {
        label: "Bầu phụ",
        millis: 15_000,
        icon: "ballot-box",
        heading: "Hòa phiếu · Bầu phụ",
        tip: "Chỉ chọn trong số người hòa phiếu",
      };
    default:
      return { label: "Chờ cập nhật", millis: 1, icon: "time", heading: "Đang đồng bộ", tip: "Tải lại trang nếu cần" };
  }
}
const get = (id: string) => document.getElementById(id) as HTMLElement;
const originalTitle = document.title;
const alert = get("phase-alert");
const chatStage = get("chat-stage");
let dismiss: number | undefined;

function clearCue() {
  window.clearTimeout(dismiss);
  alert.replaceChildren();
}

// Khi đổi thẻ trình duyệt, chỉ giữ thông báo của lượt mới nhất.
function scheduleDismiss() {
  window.clearTimeout(dismiss);
  alert.hidden = document.hidden;
  if (!document.hidden && alert.firstChild) dismiss = window.setTimeout(clearCue, 3400);
}
document.addEventListener("visibilitychange", scheduleDismiss);

function announce(heading: string, detail: string, symbol: string, phase: Phase) {
  const cue = document.createElement("div");
  cue.className = "phase-cue";
  cue.dataset.phase = Phase[phase];
  const svg = document.createElementNS("http://www.w3.org/2000/svg", "svg");
  svg.setAttribute("aria-hidden", "true");
  const icon = document.createElementNS(svg.namespaceURI, "use");
  icon.setAttribute("href", `#${symbol}`);
  svg.append(icon);
  const copy = document.createElement("div");
  const title = document.createElement("strong");
  title.textContent = heading;
  const subtitle = document.createElement("span");
  subtitle.textContent = detail;
  copy.append(title, subtitle);
  cue.append(svg, copy);
  alert.replaceChildren(cue);
  scheduleDismiss();
  return cue;
}

export function endStage(finished = false) {
  document.title = originalTitle;
  chatStage.hidden = true;
  clearCue();
  if (finished) announce("Ván đấu kết thúc", "Cùng xem kết quả", "eye", Phase.OVER);
}

// Chỉ gọi khi sang lượt. Xác nhận của người khác và tin nhắn không phát lại hiệu ứng.
export function enterStage(board: Board, myTurn: boolean, newRound: boolean, active: boolean, reminderKey?: string) {
  clearCue();
  const { phase, round } = board;
  const stage = stageOf(phase);
  const name = myTurn ? "Đến lượt bạn" : stage.label;
  const voting = phase === Phase.VOTE || phase === Phase.RUNOFF;
  document.title = `${name} · Vòng ${round} · ${originalTitle}`;
  chatStage.hidden = false;
  chatStage.dataset.phase = Phase[phase];
  get("chat-phase").textContent =
    phase === Phase.CLUE && !myTurn ? (document.querySelector(".phase h3")?.textContent ?? name) : name;
  get("chat-return").textContent = voting && active ? "Đi bỏ phiếu" : "Về bàn";
  if (phase === Phase.CLUE && !myTurn && !newRound) return;
  if (phase !== Phase.CLUE) hideCard();
  const heading = myTurn ? (phase === Phase.GUESS ? "Đến lượt bạn đoán từ" : "Đến lượt bạn mô tả") : stage.heading;
  const detail =
    phase === Phase.GUESS ? stage.tip : myTurn ? "Gửi một gợi ý cho cả phòng" : active ? stage.tip : "Đang quan sát";
  const cue = announce(heading, `Vòng ${round} · ${detail}`, stage.icon, phase);
  if (myTurn && reminderKey) remindMe(reminderKey, cue);
}
