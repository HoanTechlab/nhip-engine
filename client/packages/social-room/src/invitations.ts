import { type HostedRoom, invitationLink, parseInvitationLink } from "@bzn/net";
import { RoomRole } from "@bzn/protocol";

// Chỉ máy chủ thử nghiệm cục bộ dùng HTTP. Bộ mã hóa vé luôn yêu cầu HTTPS.
export function invitations(trial = false) {
  function secureURL() {
    const url = new URL(location.href);
    if (trial && url.hostname === "127.0.0.1") url.protocol = "https:";
    return url;
  }
  function readLink() {
    const url = secureURL();
    const params = new URLSearchParams(url.hash.slice(1));
    if (!params.has("invitation") && !params.has("key")) return { code: params.get("room") };
    history.replaceState(null, "", location.pathname);
    const ticket = parseInvitationLink(url.href);
    return { code: String(ticket.roomId), ticket };
  }

  const get = <T extends HTMLElement = HTMLElement>(id: string) => document.getElementById(id) as T;
  const dialog = get<HTMLDialogElement>("invite");
  const input = get<HTMLInputElement>("invite-url");
  const actions = get("invite-actions"),
    ticket = get("ticket");
  const status = dialog.querySelector("[role=status]") as HTMLElement;
  let generation = 0;
  dialog.onclose = () => {
    if (dialog.open) return;
    generation++;
    input.value = "";
  };
  function closeInvitation() {
    generation++;
    input.value = "";
    if (dialog.open) dialog.close();
  }

  function inviteTo(room: HostedRoom, privateRoom: boolean) {
    const id = ++generation;
    const url = new URL(location.pathname, location.origin);
    const hint = get("invite-hint");
    status.hidden = true;
    ticket.hidden = privateRoom;
    actions.hidden = !privateRoom;
    actions.inert = false;
    hint.textContent = privateRoom
      ? "Chọn vai trò cho khách. Mỗi liên kết có hiệu lực 15 phút và chỉ dùng được một lần."
      : "Chia sẻ liên kết này để bạn bè vào chơi hoặc xem phòng công khai.";
    input.value = "";
    if (!privateRoom) {
      url.hash = `room=${room.roomId}`;
      input.value = url.href;
    }
    async function issue(role: RoomRole) {
      if (actions.inert) return;
      actions.inert = true;
      status.textContent = "Đang tạo liên kết…";
      status.hidden = false;
      try {
        const invitation = await room.invite(0n, role);
        if (generation !== id || !dialog.open) {
          await room.revoke(invitation.invitationId);
          return;
        }
        url.hash = new URL(invitationLink(secureURL().href, invitation)).hash;
        input.value = url.href;
        hint.textContent = `${role === RoomRole.OBSERVER ? "Mời khán giả" : "Mời người chơi"} · Dùng một lần trong 15 phút.`;
        ticket.hidden = false;
        actions.hidden = status.hidden = true;
        get("copy").focus();
      } catch {
        if (generation !== id) return;
        status.textContent = "Chưa tạo được lời mời. Kiểm tra quyền chủ phòng và thử lại.";
        actions.inert = false;
      }
    }
    get("invite-player").onclick = () => issue(RoomRole.PLAYER);
    get("invite-observer").onclick = () => issue(RoomRole.OBSERVER);
    input.onclick = () => input.select();
    get("copy").onclick = async () => {
      try {
        await navigator.clipboard.writeText(input.value);
        if (generation !== id) return;
        status.textContent = "Đã sao chép liên kết.";
      } catch {
        if (generation !== id) return;
        input.select();
        status.textContent = "Hãy sao chép liên kết đã chọn.";
      }
      status.hidden = false;
    };
    dialog.showModal();
  }

  return { readLink, closeInvitation, inviteTo };
}
