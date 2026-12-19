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
