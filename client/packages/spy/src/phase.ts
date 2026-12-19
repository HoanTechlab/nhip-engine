import { reminders, stageNotices } from "@bzn/social-room";
import { type Board, Phase } from "./game.js";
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
const stages = stageNotices();
export const { endStage } = stages;
const { remindMe, useTurnReminder } = reminders("spy");

export { useTurnReminder };

// Chỉ gọi khi sang lượt. Xác nhận của người khác và tin nhắn không phát lại hiệu ứng.
export function enterStage(board: Board, myTurn: boolean, newRound: boolean, active: boolean, reminderKey?: string) {
  const { phase, round } = board;
  const stage = stageOf(phase);
  const name = myTurn ? "Đến lượt bạn" : stage.label;
  const voting = phase === Phase.VOTE || phase === Phase.RUNOFF;
  stages.show(
    Phase[phase],
    name,
    `Vòng ${round}`,
    phase === Phase.CLUE && !myTurn ? (document.querySelector(".phase h3")?.textContent ?? name) : name,
    voting && active ? "Đi bỏ phiếu" : "Về bàn",
  );
  if (phase === Phase.CLUE && !myTurn && !newRound) return;
  if (phase !== Phase.CLUE) hideCard();
  const heading = myTurn ? (phase === Phase.GUESS ? "Đến lượt bạn đoán từ" : "Đến lượt bạn mô tả") : stage.heading;
  const detail =
    phase === Phase.GUESS ? stage.tip : myTurn ? "Gửi một gợi ý cho cả phòng" : active ? stage.tip : "Đang quan sát";
  const cue = stages.announce(heading, `Vòng ${round} · ${detail}`, stage.icon, Phase[phase]);
  if (myTurn && reminderKey) remindMe(reminderKey, cue);
}
