let round = "";
let word = "";
export function hideCard() {
  document.getElementById("secret")?.remove();
}
export function clearCard() {
  round = "";
  word = "";
  hideCard();
}
export function newCard(match: string, value?: string) {
  if (!value) {
    clearCard();
    return;
  }
  if (match === round) return;
  round = match;
  word = value;
  if (!document.hidden) showCard();
}
export function showCard() {
  hideCard();
  if (!word) return;
  const dialog = document.createElement("dialog");
  dialog.id = "secret";
  dialog.setAttribute("aria-label", "Từ bí mật của bạn");
  const heading = document.createElement("h2");
  heading.textContent = "Từ bí mật của bạn";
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
    hint.textContent = open ? "Ghi nhớ từ của bạn rồi úp thẻ lại." : "Chạm để lật thẻ. Đừng để ai nhìn thấy nhé!";
    close.textContent = open ? "Đã nhớ" : "Xem sau";
  };
  card.append(back, front);
  dialog.append(heading, hint, card, close, timer);
  document.body.append(dialog);
  dialog.showModal();
}
