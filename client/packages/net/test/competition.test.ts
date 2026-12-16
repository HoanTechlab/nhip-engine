import { create } from "@bufbuild/protobuf";
import { QueuePhase, QueueTicketSchema, ReplayPageSchema } from "@bzn/protocol";
import { afterEach, expect, it, vi } from "vitest";
import { HostedRoom, RankedQueue } from "../src/index.js";
import { makeRig, tick } from "./support/rig.js";

afterEach(() => vi.useRealTimers());

function page(ids: number[], more = 0) {
  return create(ReplayPageSchema, {
    roomId: 8n,
    match: 12n,
    frames: ids.map((n, i) => ({
      index: BigInt(n),
      elapsedMs: BigInt(n * 1000),
      stage: !more && i === ids.length - 1 ? "FINISHED" : "PLAYING",
    })),
    nextFrame: BigInt(more),
  });
}

it("tua tới khung giữa, giữ nhịp khi sang trang, dừng không hiển thị thêm", async () => {
  vi.useFakeTimers();
  const room = new HostedRoom(makeRig().make(), 8n);
  const read = vi
    .spyOn(room, "replay")
    .mockResolvedValueOnce(page([2, 3], 4))
    .mockResolvedValueOnce(page([4, 5]));
  const events: bigint[] = [];
  const ctrl = new AbortController();
  const playback = room.playback(
    12n,
    (f) => {
      events.push(f.index);
    },
    { speed: 2, fromFrame: 2n, signal: ctrl.signal },
  );
  await tick(499);
  expect(events).toEqual([2n]);
  await tick(501);
  expect(events).toEqual([2n, 3n, 4n]);
  expect(read.mock.calls).toEqual([
    [12n, 2n],
    [12n, 4n],
  ]);
  ctrl.abort();
  await playback;
  await tick(1000);
  expect(events).toEqual([2n, 3n, 4n]);
  expect(vi.getTimerCount()).toBe(0);
});

it("không tải trang khi đã dừng hoặc chọn tốc độ ngoài giới hạn", async () => {
  const room = new HostedRoom(makeRig().make(), 8n);
  const read = vi.spyOn(room, "replay");
  const ctrl = new AbortController();
  ctrl.abort();
  await room.playback(12n, vi.fn(), { signal: ctrl.signal });
  for (const speed of [0, 0.24, 17, Number.NaN])
    await expect(room.playback(12n, vi.fn(), { speed })).rejects.toThrow(RangeError);
  await expect(room.frames(12n, -1n).next()).rejects.toThrow(RangeError);
  expect(read).not.toHaveBeenCalled();
});

it("từ chối sai phòng, sai thời gian, đứt trang hoặc thiếu khung cuối", async () => {
  const room = new HostedRoom(makeRig().make(), 8n);
  const read = vi.spyOn(room, "replay");
  const wrong = page([0]);
  wrong.roomId = 9n;
  const reverse = page([0, 1, 2]);
  if (reverse.frames[2]) reverse.frames[2].elapsedMs = 0n;
  const missing = page([0]);
  if (missing.frames[0]) missing.frames[0].stage = "PLAYING";
  for (const broken of [wrong, reverse, missing, page([0, 2]), page([0, 1], 1), page([])]) {
    read.mockResolvedValueOnce(broken);
    await expect(async () => {
      for await (const _ of room.frames(12n)) {
        /* Đọc hết trang. */
      }
    }).rejects.toThrow();
  }
});

it("dừng chờ khi có lời ghép, người chơi tự quyết định nhận hoặc hủy", async () => {
  vi.useFakeTimers();
  const queue = new RankedQueue(makeRig().make(), 8n);
  const ticket = create(QueueTicketSchema, { phase: QueuePhase.WAITING });
  const offered = create(QueueTicketSchema, { phase: QueuePhase.OFFERED });
  const poll = vi.spyOn(queue, "poll").mockResolvedValueOnce(ticket).mockResolvedValueOnce(offered);
  const accept = vi.spyOn(queue, "accept");
  const pending = queue.wait(ticket);
  await tick(2000);
  expect(await pending).toBe(offered);
  expect(accept).not.toHaveBeenCalled();
  const signal = new AbortController();
  const stopped = queue.wait(ticket, signal.signal);
  signal.abort();
  expect(await stopped).toBe(ticket);
  expect(poll).toHaveBeenCalledTimes(2);
  expect(vi.getTimerCount()).toBe(0);
});
