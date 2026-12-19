import { GatewayError, type HostedRoom } from "@bzn/net";
import { ErrorCode, RoomRole, type RoomView } from "@bzn/protocol";

export const seats = (view: RoomView) => view.members.filter((m) => m.seated).sort((a, b) => a.seat - b.seat);
export function freeSeat(view: RoomView) {
  const occupied = new Set(seats(view).map((m) => m.seat));
  return Array.from({ length: view.capacity }, (_, i) => i).find((i) => !occupied.has(i));
}

type SeatPort = Pick<HostedRoom, "view" | "takeSeat">;

/** Thử lại khi có người vừa lấy ghế. Không tiếp tục sau khi mất tư cách thành viên. */
export async function takeAvailableSeat(room: SeatPort, initial: RoomView, me: bigint) {
  let view = initial;
  for (let i = 0; i < 3; i++) {
    const mine = view.members.find((m) => m.userId === me);
    if (
      view.current ||
      mine?.role !== RoomRole.PLAYER ||
      mine.seated ||
      view.membershipId !== initial.membershipId ||
      view.roomId !== initial.roomId
    )
      return view;
    const seat = freeSeat(view);
    if (seat === undefined) return view;
    try {
      return await room.takeSeat(seat);
    } catch (error) {
      if (!(error instanceof GatewayError && error.code === ErrorCode.STALE_STATE)) throw error;
      view = await room.view();
    }
  }
  return view;
}

type RoomFeed = Pick<HostedRoom, "onChange" | "view">;
export interface RoomAdapter {
  refresh(): void;
  clear(): void;
}

/** Một phiên chỉ nghe một phòng. Bỏ phản hồi cũ kể cả khi vừa vào lại cùng mã. */
export class RoomSession {
  private entry: { room: RoomFeed; adapter: RoomAdapter; release: () => void } | undefined;
  bind(room: RoomFeed, adapter: RoomAdapter) {
    if (this.entry?.room === room && this.entry.adapter === adapter) return;
    this.clear();
    const item = { room, adapter, release: () => {} };
    this.entry = item;
    try {
      const release = room.onChange(() => {
        if (this.entry === item) adapter.refresh();
      });
      if (item === this.entry) item.release = release;
      else release();
    } catch (e) {
      if (item === this.entry) this.clear();
      throw e;
    }
  }
  async read() {
    const item = this.entry;
    if (!item) return;
    try {
      const view = await item.room.view();
      if (item === this.entry) return view;
    } catch (e) {
      if (item === this.entry) throw e;
    }
  }
  clear() {
    const item = this.entry;
    this.entry = undefined;
    if (item) {
      try {
        item.release();
      } finally {
        item.adapter.clear();
      }
    }
  }
}
