import { DirectoryWatchSchema, ErrorCode, SystemOp } from "@bzn/protocol";
import { expect, it } from "vitest";
import { HostedRoom, publicRooms, watchPublicRooms } from "../src/index.js";
import { Harness, makeClient, waitFor } from "./support/harness.js";

it("hai danh mục qua hai cổng, không phát phòng riêng, rời nhóm và khôi phục sau đổi cổng", async () => {
  const h = await Harness.start("round", 5, 0, 1, 1, 1, 2);
  const player = makeClient(h, 21, [h.url("A")]).conn;
  const reader = makeClient(h, 22, [h.url("B"), h.url("A")]);
  const other = makeClient(h, 23, [h.url("A")]).conn;
  const all = [player, reader.conn, other];
  try {
    for (const c of all) c.start();
    await Promise.all(all.map((c) => c.whenReady()));
    const spy = new HostedRoom(player, 6100n);
    const hidden = new HostedRoom(other, 6101n);
    const counter = new HostedRoom(other, 5000n);
    let first = 0,
      second = 0;
    const events: string[] = [];
    const off = reader.conn.subscribeMessage(SystemOp.DIRECTORY_CHANGED, DirectoryWatchSchema, (msg, env) => {
      expect(env.room).toBe(0n);
      expect(env.seq).toBe(0n);
      events.push(msg.moduleId);
    });
    const a = watchPublicRooms(reader.conn, "spy", () => first++);
    const b = watchPublicRooms(other, "test-timed", () => second++);
    expect(await Promise.all([a.ready, b.ready])).toEqual([true, true]);
    await expect(
      reader.conn.requestMessage(
        SystemOp.DIRECTORY_WATCH,
        DirectoryWatchSchema,
        { moduleId: "*" },
        DirectoryWatchSchema,
      ),
    ).rejects.toMatchObject({ code: ErrorCode.INVALID_ARGUMENT });
    expect(await publicRooms(reader.conn, "spy")).toEqual([]);
    await hidden.create("Riêng", true);
    await hidden.takeSeat(0);
    await counter.create("Nhóm khác");
    await waitFor("danh mục khác", () => second > 0, 6000);
    expect(first).toBe(0);
    expect(events).toEqual([]);
    const begin = performance.now();
    await spy.create("An");
    await waitFor("nhóm công khai", () => first > 0, 6000);
    const open = await publicRooms(reader.conn, "spy");
    console.log("NH05_VISIBLE_MS", Math.round(performance.now() - begin));
    expect(open.map((r) => r.roomId)).toEqual([6100n]);
    expect(events).toEqual(["spy"]);
    const seen = second;
    await spy.takeSeat(0);
    await waitFor("cập nhật ghế", () => first === 2, 6000);
    expect((await publicRooms(reader.conn, "spy"))[0]?.seatedPlayers).toBe(1);
    expect(second).toBe(seen);
    reader.gate.block(h.url("B"), h.url("A"));
    reader.gate.dropCurrent();
    await waitFor("ngừng đăng ký", () => !a.listening(), 6000);
    await spy.leave();
    reader.gate.unblock(h.url("A"));
    await reader.conn.whenReady();
    const again = watchPublicRooms(reader.conn, "spy", () => first++);
    expect(await again.ready).toBe(true);
    expect(await publicRooms(reader.conn, "spy")).toEqual([]);
    const third = watchPublicRooms(reader.conn, "test-timed", () => second++);
    expect(await third.ready).toBe(true);
    expect(again.listening()).toBe(false);
    const previous = first;
    await spy.create("Mới");
    await counter.takeSeat(0);
    await waitFor("cùng nhận nhóm thứ hai", () => second >= seen + 2, 6000);
    expect(first).toBe(previous);
    expect(events.at(-1)).toBe("test-timed");
    third.stop();
    const prior = events.length;
    // Yêu cầu tiếp theo làm mốc sau lệnh hủy.
    await publicRooms(reader.conn, "test-timed");
    const last = second;
    await counter.leave();
    await waitFor("người còn đăng ký", () => second > last, 6000);
    expect(events).toHaveLength(prior);
    off();
    b.stop();
  } finally {
    for (const c of all) c.stop();
    await h.stop();
  }
});
