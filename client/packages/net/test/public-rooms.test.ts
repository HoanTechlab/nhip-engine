import { create } from "@bufbuild/protobuf";
import { LobbyListResponseSchema } from "@bzn/protocol";
import { expect, it, vi } from "vitest";
import { type Connection, publicRooms } from "../src/index.js";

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
