import { fromBinary } from "@bufbuild/protobuf";
import { EnvelopeSchema, SystemOp } from "@bzn/protocol";
import { expect, it } from "vitest";
import { defaultSocketFactory, HostedRoom, publicRooms, type SocketLike, watchPublicRooms } from "../src/index.js";
import { Harness, makeClient } from "./support/harness.js";

// Chỉ đếm khung giao thức của danh mục. Loại xác thực, lưu lượng giữ kết nối và khung WebSocket.
function reader(h: Harness, user: number) {
  const stats = { pages: 0, requests: 0, bytes: 0, signals: 0, observed: [] as number[] };
  function record(data: Uint8Array, sent: boolean) {
    const { op } = fromBinary(EnvelopeSchema, data);
    if (op !== SystemOp.LOBBY_LIST && op !== SystemOp.DIRECTORY_WATCH && op !== SystemOp.DIRECTORY_CHANGED) return;
    stats.bytes += data.byteLength;
    if (sent) stats.requests++;
    if (sent && op === SystemOp.LOBBY_LIST) stats.pages++;
    if (!sent && op === SystemOp.DIRECTORY_CHANGED) stats.signals++;
  }
  const { conn } = makeClient(h, user, [h.url("B")], {
    autoSyncBalances: false,
    socketFactory: (url) => {
      const ws = defaultSocketFactory(url);
      const socket: SocketLike = {
        binaryType: "arraybuffer",
        onclose: null,
        onopen: null,
        onerror: null,
        onmessage: null,
        send(data) {
          record(data, true);
          ws.send(data);
        },
        close(code, reason) {
          ws.close(code, reason);
        },
      };
      ws.binaryType = "arraybuffer";
      ws.onopen = (e) => socket.onopen?.(e);
      ws.onerror = (e) => socket.onerror?.(e);
      ws.onclose = (e) => socket.onclose?.(e);
      ws.onmessage = (e) => {
        if (e.data instanceof ArrayBuffer) record(new Uint8Array(e.data), false);
        else if (e.data instanceof Uint8Array) record(e.data, false);
        socket.onmessage?.(e);
      };
      return socket;
    },
  });
  return { conn, stats };
}

it("đối chứng 30 giây cùng hai thay đổi danh mục công khai qua hai cổng", async () => {
  const h = await Harness.start("round", 4, 0, 1, 1, 0, 2);
  const baseline = reader(h, 22),
    live = reader(h, 23);
  const host = makeClient(h, 21, [h.url("A")]).conn;
  const guest = makeClient(h, 24, [h.url("A")]).conn;
  const all = [host, guest, baseline.conn, live.conn];
  let refresh: ReturnType<typeof setTimeout> | undefined;
  try {
    for (const c of all) c.start();
    await Promise.all(all.map((c) => c.whenReady()));
    const room = new HostedRoom(host, 6100n);
    await room.create("An");
    await room.takeSeat(0);
    await new Promise((resolve) => setTimeout(resolve, 1100));
    let scheduled = 0;
    const errors: unknown[] = [];
    async function read(r: ReturnType<typeof reader>) {
      const rooms = await publicRooms(r.conn, "spy");
      const seen = rooms[0]?.seatedPlayers;
      if ((r.stats.observed.length === 0 && seen === 2) || (r.stats.observed.length === 1 && seen === 1))
        r.stats.observed.push(Number((performance.now() - scheduled).toFixed(1)));
    }
    const watch = watchPublicRooms(live.conn, "spy", () => {
      clearTimeout(refresh);
      refresh = setTimeout(() => void read(live).catch((e) => errors.push(e)), 100);
    });
    expect(await watch.ready).toBe(true);
    const start = performance.now();
    await Promise.all([read(live), read(baseline)]);
    const visitor = new HostedRoom(guest, 6100n);
    for (let second = 1; second <= 30; second++) {
      await new Promise((resolve) => setTimeout(resolve, Math.max(0, start + second * 1000 - performance.now())));
      if (second === 1) {
        scheduled = performance.now();
        await visitor.enter("Bình");
        await visitor.takeSeat(1);
      }
      if (second === 10) await visitor.ready();
      if (second === 15) {
        scheduled = performance.now();
        await visitor.leave();
      }
      if (second % 6 === 0) await read(baseline);
      if (second === 30) await read(live);
    }
    watch.stop();
    await new Promise((resolve) => setTimeout(resolve, 200));
    console.log("NH05_COMPARE", JSON.stringify({ poll: baseline.stats, watch: live.stats }));
    expect(errors).toEqual([]);
    expect(baseline.stats.pages).toBe(6);
    expect(live.stats.pages).toBe(4);
    expect(live.stats.signals).toBe(2);
    expect(live.stats.observed).toHaveLength(2);
    expect(baseline.stats.observed).toHaveLength(2);
  } finally {
    clearTimeout(refresh);
    for (const c of all) c.stop();
    await h.stop();
  }
});

it("đối chứng 128 thay đổi ở 16 phòng, đọc định kỳ và theo dõi hai mức gom", async () => {
  const count = 16,
    total = 8 * count;
  const h = await Harness.start("round", count * 2 + 3, 0, 1, 1, 0, count);
  const poll = reader(h, 21),
    live = reader(h, 22),
    grouped = reader(h, 23);
  const actors = Array.from({ length: count * 2 }, (_, i) => makeClient(h, 24 + i, [h.url("A")]).conn);
  const all = [poll.conn, live.conn, grouped.conn, ...actors];
  const errors: unknown[] = [];
  const changes = new Map<bigint, { since: number; seats: number; index: number }>();
  const stop: (() => void)[] = [];
  const wait = (ms: number) => new Promise<void>((done) => setTimeout(done, Math.max(ms, 0)));
  async function read(client: ReturnType<typeof reader>) {
    const rooms = await publicRooms(client.conn, "spy");
    const now = performance.now();
    expect(rooms).toHaveLength(count);
    for (const room of rooms) {
      const e = changes.get(BigInt(room.roomId));
      if (e && e.seats === room.seatedPlayers && client.stats.observed[e.index] === undefined) {
        client.stats.observed[e.index] = Number((now - e.since).toFixed(1));
      }
    }
  }
  // Gom tín hiệu từ lần đầu, các tin sau không đẩy lùi hạn đã đặt.
  async function follow(client: ReturnType<typeof reader>, gap: number) {
    let timer: ReturnType<typeof setTimeout> | undefined;
    let last = -Infinity;
    let queued = Promise.resolve();
    const watch = watchPublicRooms(client.conn, "spy", () => {
      if (timer !== undefined) return;
      timer = setTimeout(
        () => {
          timer = undefined;
          last = performance.now();
          queued = queued
            .then(() => read(client))
            .catch((error) => {
              errors.push(error);
            });
        },
        Math.max(100, gap + last - performance.now()),
      );
    });
    stop.push(() => {
      clearTimeout(timer);
      watch.stop();
    });
    expect(await watch.ready).toBe(true);
    return () => queued;
  }
  try {
    for (const conn of all) conn.start();
    await Promise.all(all.map((c) => c.whenReady()));
    const visitors: HostedRoom[] = [];
    for (let i = 0; i < count; i++) {
      const host = actors[i],
        visitor = actors[i + count];
      if (!host || !visitor) throw new Error("Thiếu người thử");
      const roomId = BigInt(6100 + i);
      const room = new HostedRoom(host, roomId);
      await room.create(`Chủ ${i + 1}`);
      await room.takeSeat(0);
      visitors.push(new HostedRoom(visitor, roomId));
    }
    await wait(1100);
    const before = await h.traffic();
    const finished = await Promise.all([follow(live, 0), follow(grouped, 2000)]);
    await Promise.all([poll, live, grouped].map(read));
    const start = performance.now();
    const until = (ms: number) => wait(start + ms - performance.now());
    const polling = async () => {
      for (let step = 1; step <= 12; step++) {
        await until(step * 6000);
        await read(poll);
      }
    };
    const play = async () => {
      for (let i = 0; i < total; i++) {
        await until(250 + 520 * i);
        const index = i % count;
        const actor = visitors[index];
        if (!actor) throw new Error("Thiếu người đổi ghế");
        const entering = Math.floor(i / count) % 2 === 0;
        changes.set(BigInt(6100 + index), { since: performance.now(), seats: entering ? 2 : 1, index: i });
        if (entering) {
          await actor.enter("Khách");
          await actor.takeSeat(1);
        } else await actor.leave();
      }
    };
    await Promise.all([play(), polling()]);
    for (const cancel of stop.splice(0)) cancel();
    await Promise.all(finished.map((done) => done()));
    await wait(200);
    const after = await h.traffic();
    const counters = {
      pageRequests: after.pageRequests - before.pageRequests,
      pageQueries: after.pageQueries - before.pageQueries,
    };
    console.log("NH05_LOAD", JSON.stringify({ poll: poll.stats, watch: live.stats, grouped: grouped.stats, counters }));
    expect(errors).toEqual([]);
    for (const { stats } of [poll, live, grouped]) {
      // Đếm số lần đổi ghế thực sự được nhìn thấy, kể cả khi mảng có lỗ.
      expect(stats.observed.filter(Number.isFinite)).toHaveLength(total);
    }
    expect(counters.pageRequests).toBe(poll.stats.pages + live.stats.pages + grouped.stats.pages);
    expect(poll.stats.pages).toBe(13);
    expect(grouped.stats.pages).toBeLessThan(live.stats.pages);
  } finally {
    for (const cancel of stop) cancel();
    for (const conn of all) conn.stop();
    await h.stop();
  }
}, 300_000);
