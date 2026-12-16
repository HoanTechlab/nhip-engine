import type { Connection } from "@bzn/net";
import { type CallState, RoomCall, type VoiceIssue } from "@bzn/voice";

const button = (id: string) => document.getElementById(id) as HTMLButtonElement;
const issues: Record<VoiceIssue, string> = {
  "mic-blocked": "Mic bị chặn. Cấp quyền trong trình duyệt để nói. Bạn vẫn nghe được.",
  device: "Không mở được mic. Kiểm tra thiết bị âm thanh. Bạn vẫn nghe được.",
  removed: "Bạn đã rời kênh thoại của người chơi.",
  permission: "Ghế của bạn hiện không có quyền thoại.",
  unavailable: "Kênh thoại chưa khả dụng. Bạn vẫn có thể chơi tiếp.",
};
export function voiceControls(conn: Connection, notify: (text: string) => void) {
  const bar = document.getElementById("voice") as HTMLElement;
  const status = document.getElementById("voice-status") as HTMLElement;
  const enter = button("call"),
    talk = button("mic"),
    listen = button("sound"),
    exit = button("hangup");
  const call = new RoomCall(conn, {
    audioContainer: bar,
    allowLoopback: import.meta.env.MODE === "trial",
    changed: paint,
    issue: (code) => notify(issues[code]),
  });
  enter.onclick = () => void call.join();
  talk.onclick = () => void call.toggleMic();
  listen.onclick = () => call.toggleSound();
  exit.onclick = () => call.hangup();
  document.getElementById("table")?.addEventListener("click", (e) => {
    const control = e.target instanceof Element ? e.target.closest<HTMLElement>("[data-silence]") : null;
    if (control?.dataset.silence) call.silence(BigInt(control.dataset.silence));
  });
  function paint(s: CallState) {
    bar.hidden = !s.eligible;
    const joined = s.phase === "joined";
    const active = s.phase !== "idle";
    enter.hidden = !!active;
    enter.disabled = !s.supported;
    exit.hidden = !active;
    talk.hidden = listen.hidden = !joined;
    talk.disabled = s.requesting;
    talk.textContent = s.requesting ? "Đang xin quyền…" : s.mic ? "Tắt mic" : "Bật mic";
    talk.setAttribute("aria-pressed", String(!!s.mic));
    const blocked = s.blocked;
    listen.textContent = s.quiet || blocked ? "Bật loa" : "Tắt loa";
    const online = s.peers.filter((p) => p.connected).length;
    status.textContent = !s.supported
      ? "Cần HTTPS và WebRTC"
      : !active
        ? "Mic tắt khi vào"
        : !joined
          ? "Đang vào thoại…"
          : blocked
            ? "Chạm bật loa để nghe"
            : s.retry
              ? "Đang nối lại…"
              : online < s.peers.length
                ? "Đang kết nối…"
                : online
                  ? `${online + 1} người trong cuộc gọi`
                  : "Đang chờ người khác";
    bar.dataset.connected = String(online);
    for (const indicator of document.querySelectorAll<HTMLElement>("[data-speaker]")) {
      const id = BigInt(indicator.dataset.speaker ?? 0);
      const p = s.peers.find((p) => p.id === id);
      const self = joined && id === s.me;
      const muted = self ? !s.mic : p?.muted;
      const silent = p?.silent;
      indicator.hidden = !self && !p;
      indicator.textContent = silent ? "Đã ẩn tiếng" : muted ? "Đang nghe" : "Mic bật";
      indicator.classList.toggle("hot", !muted && !silent);
      if (p) {
        indicator.dataset.silence = String(id);
        indicator.title = silent ? "Nghe lại người này" : "Tắt tiếng người này";
        indicator.setAttribute("aria-label", indicator.title);
      }
    }
  }
  return call;
}
