import { create } from "@bufbuild/protobuf";
import { RoomMatchSchema } from "@bzn/protocol";
import { expect, it, vi } from "vitest";
import { HostedRoom } from "../src/index.js";
import { makeRig } from "./support/rig.js";

it("đếm theo đồng hồ máy chủ, không âm và không áp cho trận thường", () => {
  const conn = makeRig().make();
  const now = vi.spyOn(conn, "serverNow").mockReturnValue(51.5);
  const room = new HostedRoom(conn, 8n);
  const timed = create(RoomMatchSchema, { stage: "PLAYING", turn: 1n, turnDeadlineMs: 100n });
  expect(room.remainingMs(timed)).toBe(49);
  now.mockReturnValue(111);
  expect(room.remainingMs(timed)).toBe(0);
  expect(room.remainingMs({ ...timed, stage: "STOPPED" })).toBeUndefined();
  expect(room.remainingMs({ ...timed, turn: 0n })).toBeUndefined();
});

it("không gửi dữ liệu trực tiếp vượt giới hạn hoặc thiếu số thứ tự", () => {
  const room = new HostedRoom(makeRig().make(), 8n);
  for (const seq of [0n, -1n, 9223372036854775808n])
    expect(() => room.input(1n, seq, Uint8Array.of(1))).toThrow(RangeError);
  expect(() => room.input(1n, 1n, new Uint8Array(257))).toThrow(RangeError);
  expect(() => room.playTurn(create(RoomMatchSchema), "", 1, new Uint8Array())).toThrow(RangeError);
});
