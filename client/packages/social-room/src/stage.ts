import { label, node, title, wrap } from "./waiting.js";
export function stageHeader(round: string, heading: string, millis: number) {
  const clock = node("span", "", "clock");
  clock.id = "clock";
  const header = wrap("phase", label(round), title(heading), clock);
  header.querySelector("h3")?.setAttribute("aria-live", "polite");
  const progress = node("progress");
  progress.id = "time-left";
  progress.max = millis;
  progress.setAttribute("aria-label", "Thời gian còn lại");
  return { header, progress };
}

export function stageNotices() {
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

  function announce(heading: string, detail: string, symbol: string, phase: string) {
    const cue = document.createElement("div");
    cue.className = "phase-cue";
    cue.dataset.phase = phase;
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

  function endStage(finished = false) {
    document.title = originalTitle;
    chatStage.hidden = true;
    clearCue();
    if (finished) announce("Ván đấu kết thúc", "Cùng xem kết quả", "eye", "OVER");
  }

  function show(phase: string, name: string, round: string, info: string, back: string) {
    clearCue();
    document.title = `${name} · ${round} · ${originalTitle}`;
    chatStage.hidden = false;
    chatStage.dataset.phase = phase;
    get("chat-phase").textContent = info;
    get("chat-return").textContent = back;
  }
  return {
    endStage,
    show,
    announce,
    dispose() {
      document.removeEventListener("visibilitychange", scheduleDismiss);
      endStage();
    },
  };
}
