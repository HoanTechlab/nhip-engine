import { create } from "@bufbuild/protobuf";
import { LobbyListResponseSchema } from "@bzn/protocol";
import { expect, it, vi } from "vitest";
import { type Connection, publicRooms, watchPublicRooms } from "../src/index.js";

const room = { moduleId: "spy", hosted: true, occupied: true };

it("gửi mã trò trên mọi trang, lọc cả khi máy chủ cũ trả danh mục chung", async () => {
  const requestMessage = vi
    .fn()
    .mockResolvedValueOnce(
      create(LobbyListResponseSchema, {
        rooms: [
          { ...room, roomId: 1n, moduleId: "other" },
          { ...room, roomId: 2n, inviteOnly: true },
          { ...room, roomId: 3n, occupied: false },
        ],
        nextAfterRoomId: 3n,
      }),
    )
    .mockResolvedValueOnce(create(LobbyListResponseSchema, { rooms: [{ ...room, roomId: 6n }] }))
    .mockResolvedValueOnce(create(LobbyListResponseSchema, { rooms: [{ ...room, roomId: 7n }] }));
  const connection = { pendingOwner: { userId: 21n }, requestMessage } as unknown as Connection;
  expect((await publicRooms(connection, "spy")).map((r) => r.roomId)).toEqual([6n]);
  expect((await publicRooms(connection, "spy")).map((r) => r.roomId)).toEqual([7n]);
  expect(requestMessage.mock.calls.map((args) => args[2])).toEqual([
    { afterRoomId: 0n, publicModuleId: "spy" },
    { afterRoomId: 3n, publicModuleId: "spy" },
    { afterRoomId: 0n, publicModuleId: "spy" },
  ]);
  for (const invalid of ["", "s py", "a".repeat(64)]) await expect(publicRooms(connection, invalid)).rejects.toThrow();
  expect(requestMessage).toHaveBeenCalledTimes(3);
});

it("không đưa danh mục của tài khoản cũ vào phiên mới", async () => {
  const connection = {
    pendingOwner: { userId: 21n },
    requestMessage: async () => {
      connection.pendingOwner = { userId: 22n };
      return create(LobbyListResponseSchema, { rooms: [{ ...room, roomId: 1n }] });
    },
  };
  await expect(publicRooms(connection as unknown as Connection, "spy")).rejects.toThrow("Đã đổi tài khoản");
});

it("thay đăng ký rồi bỏ tin trễ, sai nhóm hoặc sai tài khoản", async () => {
  const calls: Array<(msg: { moduleId: string }, frame: { room: bigint }) => void> = [];
  const remove = vi.fn();
  const requestMessage = vi.fn(async (_op: number, _schema: unknown, input: { moduleId: string }) => input);
  const mock = {
    state: "ready",
    pendingOwner: { userId: 21n },
    requestMessage,
    on: () => remove,
    subscribeMessage: (_op: number, _schema: unknown, fn: (typeof calls)[number]) => {
      calls.push(fn);
      return remove;
    },
  };
  const conn = mock as unknown as Connection;
  const old = vi.fn(),
    next = vi.fn();
  const a = watchPublicRooms(conn, "spy", old);
  const b = watchPublicRooms(conn, "word-chain", next);
  expect(await a.ready).toBe(false);
  expect(await b.ready).toBe(true);
  calls[0]?.({ moduleId: "spy" }, { room: 0n });
  calls[1]?.({ moduleId: "spy" }, { room: 0n });
  calls[1]?.({ moduleId: "word-chain" }, { room: 2n });
  expect(old).not.toHaveBeenCalled();
  expect(next).not.toHaveBeenCalled();
  a.stop();
  calls[1]?.({ moduleId: "word-chain" }, { room: 0n });
  mock.pendingOwner.userId = 22n;
  calls[1]?.({ moduleId: "word-chain" }, { room: 0n });
  expect(next).toHaveBeenCalledTimes(1);
  b.stop();
  b.stop();
  expect(remove).toHaveBeenCalledTimes(4);
  expect(requestMessage.mock.calls.map((c) => c[2].moduleId)).toEqual(["spy", "", "word-chain", ""]);
});

it("cổng cũ từ chối đăng ký vẫn đọc được trang công khai", async () => {
  const requestMessage = vi
    .fn()
    .mockRejectedValueOnce(new Error("Không hỗ trợ"))
    .mockResolvedValue(create(LobbyListResponseSchema, { rooms: [{ ...room, roomId: 6n }] }));
  const conn = {
    state: "ready",
    pendingOwner: { userId: 21n },
    requestMessage,
    on: () => () => {},
    subscribeMessage: () => () => {},
  } as unknown as Connection;
  const watch = watchPublicRooms(conn, "spy", vi.fn());
  expect(await watch.ready).toBe(false);
  expect((await publicRooms(conn, "spy")).map((r) => r.roomId)).toEqual([6n]);
  watch.stop();
});
