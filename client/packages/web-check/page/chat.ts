import type { AppShell } from "@bzn/app-shell";
import { GatewayError } from "@bzn/net";
import { ChatAction, ErrorCode, type RoomChatEvent } from "@bzn/protocol";
import { effect, signal } from "@bzn/state";

export function chatPanel(
  shell: AppShell,
  room: bigint,
  parent: HTMLElement,
  tr: (vi: string, en: string) => string,
  problem: (e: unknown) => void,
) {
  const lobby = room === BigInt(0);
  const box = document.createElement("section");
  const title = document.createElement("h3");
  const messages = document.createElement("div");
  messages.className = "messages";
  messages.setAttribute("role", "log");
  const form = document.createElement("form");
  form.className = "chat";
  const input = document.createElement("input");
  input.required = true;
  input.maxLength = 240;
  const send = document.createElement("button");
  const notice = document.createElement("small");
  notice.setAttribute("role", "status");
  const tools = document.createElement("details");
  const summary = document.createElement("summary");
  const reason = document.createElement("input");
  reason.maxLength = 160;
  const target = document.createElement("input");
  target.inputMode = "numeric";
  const mute = document.createElement("button");
  const unmute = document.createElement("button");
  tools.hidden = true;
  tools.append(summary, reason, target, mute, unmute);
  form.append(input, send);
  box.append(title, messages, form, notice, tools);
  parent.append(box);
  let disposed = false;
  let epoch = 0;
  let busy = false;
  const events = signal<readonly RoomChatEvent[]>([]);
  const admin = signal(false);
  const seen = new Map<bigint, RoomChatEvent>();
  function merge(batch: readonly RoomChatEvent[]) {
    for (const e of batch) {
      const id = BigInt(e.messageId);
      if (BigInt(e.roomId) === room && !seen.get(id)?.removed) seen.set(id, e);
    }
    const ordered = [...seen.keys()].sort((a, b) => (a < b ? -1 : a > b ? 1 : 0));
    // Giữ dấu thu hồi đến trước lịch sử để không hiện lại tin cũ.
    for (const id of ordered.slice(0, -100)) seen.delete(id);
    events.set(
      ordered
        .slice(-100)
        .flatMap((id) => {
          const e = seen.get(id);
          return e && !e.removed ? [e] : [];
        })
        .slice(-50),
    );
  }
  const unwatch = shell.lobby.watchChat(room, (e) => {
    if (!disposed) merge([e]);
  });
  let connected = false;
  const ready = effect(() => {
    const open = shell.session.online.get() && (!lobby || !!shell.directory.get());
    if (open === connected) return;
    connected = open;
    const revision = ++epoch;
    admin.set(false);
    seen.clear();
    events.set([]);
    if (!open) return;
    void shell.lobby
      .history(room)
      .then((page) => {
        if (disposed || revision !== epoch) return;
        admin.set(page.moderator);
        merge(page.messages);
        if (page.muted) notice.textContent = tr("Bạn đang bị tắt tiếng trong kênh này.", "You are muted here.");
      })
      .catch((e) => {
        if (!disposed && revision === epoch) problem(e);
      });
  });
  async function manage(action: ChatAction, item?: RoomChatEvent) {
    if (busy || disposed || !admin.get()) return;
    if (!reason.value.trim()) {
      tools.open = true;
      reason.focus();
      notice.textContent = tr("Nhập lý do rồi chọn lại thao tác.", "Enter a reason and retry.");
      return;
    }
    if (!item && !/^[1-9][0-9]{0,18}$/.test(target.value)) {
      target.focus();
      notice.textContent = tr("Cần mã người chơi.", "Enter a player ID.");
      return;
    }
    busy = true;
    try {
      await shell.lobby.moderate(room, {
        action,
        reason: reason.value,
        messageId: BigInt(item?.messageId ?? 0),
        userId: item ? BigInt(0) : BigInt(target.value),
        durationSeconds: action === ChatAction.MUTE ? 300 : 0,
      });
      notice.textContent = tr("Đã xử lý trong kênh này.", "Action completed in this channel.");
    } catch (e) {
      problem(e);
    } finally {
      busy = false;
    }
  }
  mute.onclick = () => void manage(ChatAction.MUTE);
  unmute.onclick = () => void manage(ChatAction.UNMUTE);
  form.onsubmit = async (e) => {
    e.preventDefault();
    if (send.disabled || !input.value.trim() || disposed) return;
    const text = input.value;
    send.disabled = true;
    try {
      await shell.lobby.chat(room, text);
      if (text === input.value) input.value = "";
      notice.textContent = "";
    } catch (e) {
      if (e instanceof GatewayError && e.code === ErrorCode.PERMISSION_DENIED)
        notice.textContent = tr(
          "Không được phép gửi tin này. Kiểm tra nội dung hoặc quyền chat.",
          "Check message content or chat access.",
        );
      else problem(e);
    } finally {
      send.disabled = false;
    }
  };
  const draw = effect(() => {
    title.textContent = lobby ? tr("Trò chuyện ở sảnh", "Lobby chat") : tr("Trò chuyện trong phòng", "Room chat");
    input.placeholder = lobby ? tr("Nhắn ở sảnh", "Lobby message") : tr("Nhắn trong phòng", "Room message");
    input.setAttribute("aria-label", input.placeholder);
    send.textContent = lobby ? tr("Gửi ở sảnh", "Send to lobby") : tr("Gửi", "Send");
    tools.hidden = !admin.get();
    summary.textContent = tr("Quản lý chat", "Manage chat");
    reason.placeholder = tr("Lý do xử lý", "Reason");
    target.placeholder = tr("Mã người chơi", "Player ID");
    mute.textContent = tr("Tắt tiếng 5 phút", "Mute for 5 minutes");
    unmute.textContent = tr("Mở tiếng", "Unmute");
    messages.replaceChildren(
      ...events.get().map((item) => {
        const line = document.createElement("p");
        line.textContent = `#${item.userId} · ${item.text}`;
        if (admin.get()) {
          const remove = document.createElement("button");
          remove.type = "button";
          remove.className = "quiet";
          remove.textContent = tr("Thu hồi", "Remove");
          remove.onclick = () => void manage(ChatAction.REMOVE, item);
          line.append(remove);
        }
        return line;
      }),
    );
    messages.scrollTop = messages.scrollHeight;
  });
  return () => {
    disposed = true;
    ready();
    unwatch();
    draw();
    box.remove();
  };
}
