import { type Connection, groupDirectoryChanges, publicRooms, watchPublicRooms } from "@bzn/net";
import { type LobbyRoom, RoomAvailability } from "@bzn/protocol";
import { avatar } from "./art.js";

const byId = (id: string) => document.getElementById(id) as HTMLElement;
const canPlay = (r: LobbyRoom) => !r.inMatch && r.seatedPlayers < r.seatCapacity;

function row(room: LobbyRoom, join: (code: string, watch: boolean) => void) {
  const code = String(room.roomId);
  const item = document.createElement("article");
  item.dataset.room = code;
  const title = document.createElement("div");
  title.className = "room-description";
  const name = document.createElement("h3");
  name.textContent = `Phòng ${code}`;
  const host = document.createElement("span");
  host.textContent = `Chủ phòng · ${room.hostNickname || "Ẩn danh"}`;
  title.append(name, host);
  const seats = document.createElement("span");
  seats.className = "seat-count";
  seats.textContent = `${room.seatedPlayers}/${room.seatCapacity}`;
  seats.setAttribute("aria-label", `${room.seatedPlayers} trên ${room.seatCapacity} ghế`);
  const status = document.createElement("span");
  status.className = room.inMatch ? "playing" : canPlay(room) ? "waiting" : "full";
  status.textContent = room.inMatch ? "Đang chơi" : canPlay(room) ? "Đang chờ" : "Đủ người";
  const meta = document.createElement("div");
  meta.className = "room-meta";
  meta.append(seats, status);
  const controls = document.createElement("div");
  controls.className = "room-actions";
  const add = (watch: boolean) => {
    const button = document.createElement("button");
    button.type = "button";
    button.className = watch ? "bare" : "primary";
    button.textContent = watch ? "Xem" : "Vào chơi";
    button.setAttribute("aria-label", (watch ? "Xem phòng " : "Vào chơi phòng ") + code);
    button.onclick = () => join(code, watch);
    controls.append(button);
  };
  add(true);
  if (canPlay(room)) add(false);
  item.append(avatar(Number(room.roomId) % 12), title, meta, controls);
  return item;
}

export function directory(
  conn: Connection,
  moduleId: string,
  first: number,
  size: number,
  join: (code: string, watch: boolean) => void,
) {
  const list = byId("room-list"),
    empty = byId("room-empty"),
    count = byId("room-count");
  const status = byId("directory-status"),
    reload = byId("reload"),
    emptyAction = byId("empty-action");
  const tabs = document.querySelectorAll<HTMLButtonElement>("#filters button");
  let filter = "all";
  let rooms: LobbyRoom[] | undefined;
  let version = 0,
    loading = false;
  let last = "";

  function select(value: string) {
    filter = value;
    for (const tab of tabs) tab.setAttribute("aria-pressed", String(tab.dataset.filter === value));
    render();
  }
  function render() {
    const visible = rooms?.filter((r) => filter === "all" || (filter === "open" ? canPlay(r) : r.inMatch)) ?? [];
    const signature = JSON.stringify(
      visible.map((r) => [String(r.roomId), r.hostNickname, r.seatedPlayers, r.seatCapacity, r.inMatch]),
    );
    if (last !== signature) {
      list.replaceChildren(...visible.map((r) => row(r, join)));
      last = signature;
    }
    count.hidden = !rooms;
    count.textContent = String(rooms?.length ?? 0);
    empty.hidden = visible.length > 0;
    if (empty.hidden) return;
    const heading = empty.querySelector("h3") as HTMLElement;
    const hint = empty.querySelector("p") as HTMLElement;
    emptyAction.hidden = !rooms;
    if (!rooms) {
      heading.textContent = status.hidden ? "Đang tìm phòng…" : "Chưa tải được phòng";
      hint.textContent = "";
    } else if (rooms.length) {
      heading.textContent = filter === "playing" ? "Chưa có ván đang chơi" : "Chưa có phòng còn chỗ";
      hint.textContent = "";
      emptyAction.textContent = "Xem tất cả phòng";
      emptyAction.onclick = () => select("all");
    } else {
      heading.textContent = "Chưa có phòng công khai";
      hint.textContent = "Tạo phòng để rủ bạn bè hoặc chờ người chơi khác mở phòng.";
      emptyAction.textContent = "Tạo phòng đầu tiên";
      emptyAction.onclick = () => byId("create").click();
    }
  }
  let subscription: ReturnType<typeof watchPublicRooms> | undefined;
  let streaming = false,
    dirty = false,
    destroyed = false;
  let next: number | undefined;
  const schedule = (delay: number) => {
    window.clearTimeout(next);
    if (!destroyed) next = window.setTimeout(refresh, delay);
  };
  const updates = groupDirectoryChanges(() => void refresh());
  const changed = () => {
    if (loading) dirty = true;
    else updates.changed();
  };
  const reset = () => {
    window.clearTimeout(next);
    updates.reset();
    subscription?.stop();
    subscription = undefined;
    streaming = dirty = false;
    version++;
    rooms = undefined;
    status.hidden = true;
    loading = false;
    reload.removeAttribute("aria-busy");
    select("all");
  };
  async function refresh() {
    if (destroyed || loading || byId("home").hidden || conn.state !== "ready") return;
    updates.cancel();
    if (document.hidden) return schedule(6000);
    window.clearTimeout(next);
    dirty = false;
    const id = version;
    loading = true;
    reload.setAttribute("aria-busy", "true");
    try {
      if (!subscription?.listening()) {
        const watch = watchPublicRooms(conn, moduleId, changed);
        subscription = watch;
        const enabled = await watch.ready;
        if (version !== id) return;
        streaming = enabled;
      }
      const result = await publicRooms(conn, moduleId);
      if (version !== id) return;
      rooms = result
        .filter(
          (r) =>
            r.availability === RoomAvailability.ONLINE && Number(r.roomId) >= first && Number(r.roomId) < first + size,
        )
        .sort((a, b) => Number(canPlay(b)) - Number(canPlay(a)));
      status.hidden = true;
    } catch {
      if (version !== id) return;
      rooms = undefined;
      status.hidden = false;
      status.textContent = "Không thể cập nhật danh sách. Hãy thử làm mới.";
    } finally {
      if (version === id) {
        loading = false;
        reload.removeAttribute("aria-busy");
        render();
        // Ảnh định kỳ bù tin mất và những thay đổi hạ tầng không phát tín hiệu phòng.
        schedule(streaming && rooms ? 30000 : 6000);
        if (dirty) updates.changed();
      }
    }
  }
  for (const tab of tabs) tab.onclick = () => select(tab.dataset.filter ?? "all");
  reload.onclick = refresh;

  return {
    refresh,
    reset,
    destroy() {
      destroyed = true;
      reset();
      reload.onclick = emptyAction.onclick = null;
      for (const tab of tabs) tab.onclick = null;
    },
  };
}
