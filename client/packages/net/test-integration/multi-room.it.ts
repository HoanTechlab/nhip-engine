import { writeFile } from "node:fs/promises";
import { setTimeout as sleep } from "node:timers/promises";
import { Currency, ErrorCode } from "@bzn/protocol";
import { expect, it } from "vitest";
import { InstantRoom, Lobby } from "../src/index.js";
import { Harness, makeClient } from "./support/harness.js";
import { actionId } from "./support/two-cells.js";

const rooms = Number(process.env.BZN_ENGINE_ROOMS ?? 0);
const players = Number(process.env.BZN_ENGINE_PLAYERS ?? 64);
const turns = Number(process.env.BZN_ENGINE_TURNS ?? 12);
const lanes = Number(process.env.BZN_ENGINE_LANES ?? 2);
const nodes = Number(process.env.BZN_ENGINE_NODES ?? 1);
const rate = Number(process.env.BZN_ENGINE_RATE ?? 0);
const first = 10_000n;

function stats(points: number[]) {
  const values = [...points].sort((a, b) => a - b);
  const at = (q: number) => Number((values[Math.ceil(q * values.length) - 1] ?? 0).toFixed(2));
  return { n: values.length, p50: at(0.5), p95: at(0.95), p99: at(0.99), max: at(1) };
}

// Giới hạn đợt đăng nhập và kiểm cuối. Lúc chơi tất cả người dùng đều hoạt động đồng thời.
async function waves<T>(items: T[], fn: (x: T) => Promise<void>) {
  for (let i = 0; i < items.length; i += 16) await Promise.all(items.slice(i, i + 16).map(fn));
}

it.runIf(rooms > 0)(
  "nhiều phòng có người chơi, chat, kiểm soát truy cập và ghi tiền đồng thời",
  async () => {
    if (
      !Number.isInteger(turns) ||
      turns < 2 ||
      turns > 100 ||
      !Number.isInteger(rate) ||
      rate < 0 ||
      players % rooms !== 0 ||
      players < rooms * 2
    )
      throw new Error("Cần ít nhất hai người mỗi phòng, chia đều");
    const h = await Harness.start("journal", players, rooms, lanes, nodes);
    const config = {
      version: 1,
      expiresAtMs: Date.now() + 600_000,
      gatewayUrls: [h.url("A"), h.url("B")],
      games: [{ id: "test-instant", name: "Tức thời" }],
    };
    const peers = Array.from({ length: players }, (_, i) => {
      const id = first + BigInt(i % rooms);
      const index = Math.floor(i / rooms);
      const conn = makeClient(h, 21 + i, [h.url((index + (i % rooms)) % 2 ? "B" : "A")]).conn;
      return {
        i,
        id,
        index,
        conn,
        game: new InstantRoom(conn, id),
        lobby: new Lobby(conn, config),
        historyKey: "",
        inbox: [] as string[],
        hall: [] as string[],
      };
    });
    const leader = peers[0];
    if (!leader) throw new Error("Thiếu người thử");
    const heads = peers.filter((p) => p.index === 0);
    const cleanup: (() => void)[] = [];
    const spin: number[] = [];
    const schedule: number[] = [];
    const completion: number[] = [];
    const lists: number[] = [];
    const messages: number[] = [];
    const startChat = new Map<string, number>();
    const perRoom = new Map<bigint, number[]>();
    const failures: string[] = [];
    let sentInWindow = 0;
    const total = players * turns;
    let sent = 0;
    let doneInWindow = 0;
    let duplicates = 0;
    let received = 0;
    const begin = performance.now();
    try {
      await waves(peers, async (p) => {
        p.conn.start();
        await p.conn.whenReady();
        await p.lobby.list();
        await p.game.join();
        cleanup.push(
          p.lobby.watchChat(p.id, (item) => {
            p.inbox.push(item.text);
            received++;
            if (p.index === 1) messages.push(performance.now() - (startChat.get(item.text) ?? Infinity));
          }),
        );
        cleanup.push(
          p.lobby.watchChat(0n, (item) => {
            p.hall.push(item.text);
            received++;
          }),
        );
      });
      const state = await h.state();
      expect((state.A?.connections ?? 0) + (state.B?.connections ?? 0)).toBe(players);
      const occupancy = async () => {
        const snapshot = await leader.lobby.list();
        const active = snapshot.rooms.filter((r) => r.roomId >= first);
        return [
          snapshot.onlinePlayers,
          active.length,
          active.filter((r) => r.onlinePlayers === players / rooms).length,
        ];
      };
      await expect.poll(occupancy, { timeout: 12_000 }).toEqual([players, rooms, rooms]);
      const startupMs = Math.round(performance.now() - begin);
      const t0 = performance.now();
      const send = async (peer: typeof leader, target: bigint, text: string) => {
        startChat.set(text, performance.now());
        try {
          await peer.lobby.chat(target, text);
        } catch (error) {
          throw new Error(`chat ${target} sau ${Math.round(performance.now() - t0)} ms, ${error}`);
        }
      };
      const play = async (peer: typeof leader) => {
        const samples: number[] = perRoom.get(peer.id) ?? [];
        perRoom.set(peer.id, samples);
        for (let k = 0; k < turns; k++) {
          const due = rate ? t0 + ((k * players + peer.i) * 1000) / rate : performance.now();
          if (rate) {
            let remaining = due - performance.now();
            while (remaining > 0) {
              await sleep(Math.ceil(remaining));
              remaining = due - performance.now();
            }
          }
          const key = actionId();
          const start = performance.now();
          sent++;
          if (!rate || start - t0 <= (total * 1000) / rate) sentInWindow++;
          const result = await peer.game.spin(key, 10n, Currency.VIN, Uint8Array.of(2));
          const end = performance.now();
          if (result.payout !== 2n) throw new Error("Sai thưởng");
          if (!rate || end - t0 <= (total * 1000) / rate) doneInWindow++;
          spin.push(end - start);
          samples.push(end - start);
          schedule.push(start - due);
          completion.push(end - due);
          if (!k) {
            peer.historyKey = key;
            if (!peer.index) {
              expect(await peer.game.spin(key, 10n, Currency.VIN, Uint8Array.of(2))).toEqual(result);
              duplicates++;
            }
          }
          if (peer.index === 0 && k % 6 === 0) {
            const before = performance.now();
            const snapshot = await peer.lobby.list();
            lists.push(performance.now() - before);
            expect(snapshot.onlinePlayers).toBe(players);
          }
        }
      };
      const speaker = peers[rooms];
      if (!speaker) throw new Error("Thiếu người gửi tin sảnh");
      const finished = await Promise.allSettled([
        ...peers.map(play),
        ...heads.map((peer) => send(peer, peer.id, `Tin phòng ${peer.id}`)),
        send(speaker, 0n, "Tin sảnh"),
      ]);
      const elapsedMs = performance.now() - t0;
      for (const [i, r] of finished.entries()) {
        if (r.status === "rejected") failures.push(`#${i} ${String(r.reason).slice(0, 180)}`);
      }
      if (failures.length)
        throw new Error(JSON.stringify({ total, sent, completed: spin.length, failures: failures.slice(0, 8) }));
      await expect.poll(() => received, { timeout: 10_000 }).toBe(2 * players);
      await waves(peers, async (p) => {
        expect(p.inbox).toEqual([`Tin phòng ${p.id}`]);
        expect(p.hall).toEqual(["Tin sảnh"]);
        const amounts = await p.conn.refreshBalances();
        expect(amounts.find((b) => b.currency === Currency.VIN)?.amount).toBe(1000n - BigInt(8 * turns));
        expect(amounts.find((b) => b.currency === Currency.XU)?.amount).toBe(80n);
      });
      await waves(heads, async (p) => {
        expect((await p.lobby.walletHistory(Currency.VIN, p.historyKey)).entries).toHaveLength(1);
        expect((await p.lobby.history(p.id)).messages.map((m) => m.text)).toEqual(p.inbox);
        if (rooms > 1)
          await expect(p.lobby.history(first + BigInt((p.i + 1) % rooms))).rejects.toMatchObject({
            code: ErrorCode.PERMISSION_DENIED,
          });
      });
      const traffic = await h.traffic();
      const audit = await h.walletAudit();
      expect(traffic).toMatchObject({
        rooms,
        intents: total,
        resolved: total,
        broken: 0,
        min: total / rooms,
        max: total / rooms,
        finished: total,
        submitted: total,
        overloaded: 0,
        fallbacks: 0,
        rejected: 0,
        roomErrors: 0,
      });
      expect(traffic.owners).toBeGreaterThanOrEqual(1);
      expect(traffic.owners).toBeLessThanOrEqual(nodes);
      if (rooms >= 16 && nodes === 2) {
        expect(traffic.owners).toBe(2);
        expect(traffic.forwarded).toBeGreaterThan(0);
      }
      expect(traffic.accessRequests).toBe(total + rooms + 2 * players + traffic.forwarded);
      expect(traffic.accessQueries).toBeGreaterThan(0);
      expect(traffic.pageQueries).toBeGreaterThan(0);
      expect(audit).toMatchObject({
        actions: total,
        spins: total,
        unfinishedOrRefused: 0,
        entries: 4 * players + 3 * total,
        pot: total,
        players: players * 1000 - 8 * total,
        held: 0,
        unbalanced: false,
        errors: 0,
        backlog: 0,
      });
      expect(audit.batches).toBeGreaterThan(0);
      expect(audit.online).toBe(audit.batches);
      expect(duplicates).toBe(rooms);
      expect(lists).toHaveLength(rooms * Math.ceil(turns / 6));
      expect(messages).toHaveLength(rooms);
      expect(messages.every((n) => Number.isFinite(n) && n >= 0)).toBe(true);
      expect(sent).toBe(total);
      expect(spin).toHaveLength(total);
      const report = JSON.stringify({
        rooms,
        players,
        turns,
        lanes,
        nodes,
        rate,
        total,
        sent,
        sentInWindow,
        doneInWindow,
        duplicates,
        received,
        startupMs,
        elapsedMs: Math.round(elapsedMs),
        perSecond: Number(((1000 * total) / elapsedMs).toFixed(2)),
        spin: stats(spin),
        fromSchedule: stats(completion),
        dispatchLag: stats(schedule),
        lobby: stats(lists),
        chat: stats(messages),
        worstRoomP99: Math.max(...Array.from(perRoom.values(), (v) => stats(v).p99)),
        traffic,
        audit,
      });
      console.log("ENGINE_LOOP", report);
      if (process.env.BZN_ENGINE_REPORT) await writeFile(process.env.BZN_ENGINE_REPORT, `${report}\n`, { flag: "wx" });
    } finally {
      for (const stop of cleanup) stop();
      for (const p of peers) p.conn.stop();
      await h.stop();
    }
  },
  300_000,
);
