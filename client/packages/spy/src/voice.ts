import type { Connection, HostedRoom } from "@bzn/net";
import type { RoomView } from "@bzn/protocol";
import { type CallState, checkMicrophone, RoomCall, type VoiceIssue } from "@bzn/voice";
import { boardOf } from "./game.js";

const button = (id: string) => document.getElementById(id) as HTMLButtonElement;
const issues: Record<VoiceIssue, string> = {
  "mic-blocked": "Mic bị chặn. Mở cài đặt trang cạnh thanh địa chỉ, chọn Micro → Cho phép rồi bật lại.",
  "mic-missing": "Không tìm thấy mic. Kết nối thiết bị rồi bật lại.",
  "mic-busy": "Không mở được mic. Kiểm tra quyền hệ thống và ứng dụng khác đang dùng mic.",
  device: "Không mở được mic. Kiểm tra thiết bị âm thanh.",
  removed: "Bạn đã rời kênh thoại của người chơi.",
  permission: "Ghế của bạn hiện không có quyền thoại.",
  unavailable: "Kênh thoại chưa khả dụng. Bạn vẫn có thể chơi tiếp.",
};
export function voiceControls(conn: Connection, notify: (text: string) => void) {
  const bar = document.getElementById("voice") as HTMLElement;
  const status = document.getElementById("voice-status") as HTMLElement;
  const hint = document.getElementById("mic-hint") as HTMLElement;
  let warning = "";
  let idle = true;
  const enter = button("call"),
    talk = button("mic"),
    listen = button("sound"),
    exit = button("hangup");
  const call = new RoomCall(conn, {
    audioContainer: bar,
    allowLoopback: import.meta.env.MODE === "trial",
    changed: paint,
    issue: (code) => {
      if (code.startsWith("mic-") || code === "device") warning = issues[code];
      else notify(issues[code]);
    },
  });
  enter.onclick = () => void call.join();
  talk.onclick = () => void (idle ? call.join({ mic: true }) : call.toggleMic());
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
    idle = !active;
    listen.hidden = !joined;
    talk.disabled = !s.supported || s.requesting || s.phase === "joining";
    if (idle || s.requesting || s.mic) warning = "";
    hint.textContent = s.requesting ? "Nếu trình duyệt hỏi quyền micro, hãy chọn Cho phép." : warning;
    hint.hidden = !hint.textContent;
    talk.textContent = s.requesting ? "Đang xin quyền…" : s.mic ? "Tắt mic" : "Bật mic";
    talk.setAttribute("aria-pressed", String(!!s.mic));
    const blocked = s.blocked;
    listen.textContent = s.quiet || blocked ? "Bật loa" : "Tắt loa";
    const online = s.peers.filter((p) => p.connected).length;
    status.textContent = !s.supported
      ? "Cần HTTPS và WebRTC"
      : !active
        ? "Chọn cách tham gia"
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
  const test = document.getElementById("mic-test") as HTMLElement;
  const result = test.querySelector("span") as HTMLElement;
  const probe = button("probe-mic");
  const initial = result.textContent;
  let scope = "";
  function testScope(next: string) {
    if (scope === next) return;
    scope = next;
    test.hidden = !next;
    result.textContent = initial;
    probe.disabled = false;
  }
  probe.onclick = async () => {
    const current = scope;
    if (!current || probe.disabled) return;
    probe.disabled = true;
    result.textContent = "Chọn Cho phép nếu trình duyệt hỏi quyền micro.";
    const error = await checkMicrophone();
    if (scope !== current) return;
    result.textContent = error ? issues[error] : "Đã mở được mic và tắt ngay. Phòng chưa bật thoại.";
    probe.disabled = false;
  };
  conn.on("state", ({ state }) => {
    if (state !== "ready") testScope("");
  });
  return {
    sync(room: HostedRoom, me: bigint, view: RoomView) {
      call.sync(room, me, view);
      const canTest =
        conn.state === "ready" &&
        !view.voicePlayers.length &&
        view.members.some((m) => m.userId === me && m.seated) &&
        (!view.current || boardOf(view.current).active.includes(me));
      testScope(canTest ? view.membershipId : "");
    },
    clear() {
      testScope("");
      call.clear();
    },
    hangup() {
      call.hangup();
    },
  };
}
