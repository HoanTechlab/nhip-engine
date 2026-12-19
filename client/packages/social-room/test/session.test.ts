import { create } from "@bufbuild/protobuf";
import { GatewayError } from "@bzn/net";
import { ErrorCode, RoomMemberSchema, RoomRole, type RoomView, RoomViewSchema } from "@bzn/protocol";
import { expect, it, vi } from "vitest";
import { RoomSession, seats, takeAvailableSeat } from "../src/index.js";

const me = 9007199254740993n;
function joined(membershipId = "opening") {
  return create(RoomViewSchema, {
    roomId: 7n,
    membershipId,
    capacity: 3,
    members: [
      { userId: 21n, seat: 0, seated: true, role: RoomRole.PLAYER },
      { userId: me, role: RoomRole.PLAYER },
      { userId: 22n, role: RoomRole.OBSERVER },
    ],
  });
}
const conflict = () => new GatewayError(ErrorCode.STALE_STATE, "", 0, 0, { retryable: false });

it("hai bộ nối thay nhau dùng một phòng, loại tin và phản hồi từ lần vào cũ", async () => {
  const session = new RoomSession();
  const listeners: (() => void)[] = [];
  const off = vi.fn();
  let resolve!: (value: RoomView) => void;
  const read = new Promise<RoomView>((done) => {
    resolve = done;
  });
  const port = {
    onChange: (fn: () => void) => {
      listeners.push(fn);
      return off;
    },
    view: () => read,
  };
  const first = { refresh: vi.fn(), clear: vi.fn() };
  const next = { refresh: vi.fn(), clear: vi.fn() };
  session.bind(port, first);
  session.bind(port, first);
  const pending = session.read();
  listeners[0]?.();
  session.bind(port, next);
  listeners[0]?.();
  listeners[1]?.();
  resolve(joined());
  expect(await pending).toBeUndefined();
  expect(listeners).toHaveLength(2);
  expect(first.refresh).toHaveBeenCalledTimes(1);
  expect(first.clear).toHaveBeenCalledTimes(1);
  expect(next.refresh).toHaveBeenCalledTimes(1);
  session.clear();
  session.clear();
  listeners[1]?.();
  expect(next.refresh).toHaveBeenCalledTimes(1);
  expect(next.clear).toHaveBeenCalledTimes(1);
  expect(off).toHaveBeenCalledTimes(2);
});

it("giải phóng cả đăng ký trả về sau sự kiện đồng bộ đầu tiên", () => {
  const session = new RoomSession();
  const off = vi.fn(),
    clear = vi.fn();
  session.bind(
    {
      onChange: (fn) => {
        fn();
        return off;
      },
      view: async () => joined(),
    },
    { refresh: () => session.clear(), clear },
  );
  expect(off).toHaveBeenCalledTimes(1);
  expect(clear).toHaveBeenCalledTimes(1);
});

it("đọc lại ghế khi có tranh chấp và giữ nguyên mã người 64 bit", async () => {
  const fresh = joined();
  fresh.members.push(create(RoomMemberSchema, { seated: true, seat: 1, userId: 25n, role: RoomRole.PLAYER }));
  const port = {
    view: async () => fresh,
    takeSeat: vi.fn().mockRejectedValueOnce(conflict()).mockResolvedValueOnce(fresh),
  };
  await takeAvailableSeat(port, joined(), me);
  expect(port.takeSeat.mock.calls).toEqual([[1], [2]]);
  expect(seats(fresh).map((m) => m.seat)).toEqual([0, 1]);
});

it("không ngồi thay khán giả hoặc sau đổi nhóm, không gửi lại lỗi chưa rõ kết quả", async () => {
  const port = { view: async () => joined("later"), takeSeat: vi.fn().mockRejectedValueOnce(conflict()) };
  await takeAvailableSeat(port, joined(), 22n);
  expect(port.takeSeat).not.toHaveBeenCalled();
  await takeAvailableSeat(port, joined(), me);
  expect(port.takeSeat).toHaveBeenCalledTimes(1);
  port.takeSeat.mockRejectedValueOnce(new Error("Mất mạng"));
  await expect(takeAvailableSeat(port, joined(), me)).rejects.toThrow("Mất mạng");
  expect(port.takeSeat).toHaveBeenCalledTimes(2);
});
