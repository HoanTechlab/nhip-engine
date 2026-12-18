import type { Hand } from "./game.js";

let round = "";
let word = "";
let white = false;
let roles = "";
export function hideCard() {
  document.getElementById("secret")?.remove();
}
export function clearCard() {
  round = "";
  word = "";
  white = false;
  roles = "";
  hideCard();
}
export function newCard(match: string, hand?: Hand, summary = "", open = false) {
  if (!hand || (!hand.word && !hand.mrWhite)) {
    clearCard();
    return;
  }
  if (match === round) return;
  round = match;
  white = hand.mrWhite;
  word = white ? "Mr. White" : hand.word;
  roles = summary;
  if (open && !document.hidden) showCard();
}
export function showCard() {
  hideCard();
  if (!word) return;
  const dialog = document.createElement("dialog");
  dialog.id = "secret";
  dialog.setAttribute("aria-label", "Từ bí mật của bạn");
  const heading = document.createElement("h2");
  heading.textContent = "Từ bí mật của bạn";
  const summary = document.createElement("div");
  summary.className = "role-summary";
  summary.textContent = roles;
  summary.hidden = !roles;
  const hint = document.createElement("p");
  hint.textContent = "Chạm để lật thẻ. Đừng để ai nhìn thấy nhé!";
  const timer = document.createElement("small");
  timer.className = "card-timer";
  const card = document.createElement("button");
  card.className = "card";
  card.type = "button";
  card.setAttribute("aria-label", "Lật thẻ");
  const back = document.createElement("span");
  back.className = "card-back";
  back.textContent = "?";
  const front = document.createElement("strong");
  front.className = "card-front";
  const close = document.createElement("button");
  close.className = "primary";
  close.textContent = "Xem sau";
  close.onclick = hideCard;
  dialog.oncancel = hideCard;
  card.onclick = () => {
    const open = card.classList.toggle("flipped");
    front.textContent = open ? word : "";
    card.setAttribute("aria-label", open ? "Úp thẻ" : "Lật thẻ");
    hint.textContent = open
      ? white
        ? "Bạn không có từ. Hãy nghe gợi ý để đoán từ của Dân."
        : "Ghi nhớ từ của bạn rồi úp thẻ lại."
      : "Chạm để lật thẻ. Đừng để ai nhìn thấy nhé!";
    close.textContent = open ? "Đã nhớ" : "Xem sau";
  };
  card.append(back, front);
  dialog.append(heading, summary, hint, card, close, timer);
  document.body.append(dialog);
  dialog.showModal();
}
