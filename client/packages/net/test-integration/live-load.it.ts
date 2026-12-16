import { setTimeout as delay } from "node:timers/promises";
import { expect, it } from "vitest";
import { HostedRoom } from "../src/index.js";
import { Harness, makeClient, waitFor } from "./support/harness.js";

const rooms = Number(process.env.BZN_LIVE_ROOMS ?? "0");
const seconds = Number(process.env.BZN_LIVE_SECONDS ?? "12");
const hz = Number(process.env.BZN_LIVE_INPUT_HZ ?? "20");

it.runIf(rooms > 0)(
  "đo nhịp 60 Hz qua hai cổng theo lịch cố định và kiểm lại từng phòng",
  async () => {
    if (
      ![rooms, seconds, hz].every(Number.isInteger) ||
      rooms > 64 ||
      seconds < 5 ||
      seconds > 600 ||
      hz < 1 ||
      hz > 60
    )
      throw new RangeError("Sai cấu hình đo");
    const h = await Harness.start("journal", Math.max(4, rooms * 2), 1, 1, 2, rooms + 1);
    const players = Array.from({ length: rooms * 2 }, (_, i) => {
      const conn = makeClient(h, 21 + i, [h.url(i % 2 ? "B" : "A")]).conn;
      const room = new HostedRoom(conn, 5001n + BigInt(i >> 1));
      return { conn, room, match: 0n, last: 0, first: 0, frames: 0, applied: 0, off: () => {} };
    });
    let start = Infinity;
    let end = Infinity;
    try {
      for (const p of players) p.conn.start();
      await Promise.all(players.map((p) => p.conn.whenReady()));
      for (let i = 0; i < players.length; i += 2) {
        const a = players[i],
          b = players[i + 1];
        if (!a || !b) throw new Error("Thiếu cặp");
        const opening = await a.room.create("Một");
        await b.room.enter("Hai");
        await Promise.all([a.room.takeSeat(0), b.room.takeSeat(1)]);
        await Promise.all([a.room.ready(), b.room.ready()]);
        const view = await a.room.start(opening.lastMatch);
        expect(view.current?.tickHz).toBe(60);
        for (const p of [a, b]) {
          p.match = view.lastMatch;
          p.off = p.room.watchLive(p.match, (f) => {
            const now = performance.now();
            if (now < start || now >= end) return;
            p.last = Number(f.tick);
            if (!p.frames) p.first = p.last;
            p.frames++;
          });
        }
      }
      await delay(500);
      let errors = 0,
        coalesced = 0,
        late = 0,
        sent = 0,
        inFlight = 0;
      const samples: number[] = [];
      const failures: Record<string, number> = {};
      const count = seconds * hz * players.length;
      start = performance.now();
      end = start + seconds * 1000;
      for (let i = 0; i < count; i++) {
        const due = start + (i * 1000) / (hz * players.length);
        const gap = due - performance.now();
        if (gap > 0) await delay(gap);
        const p = players[i % players.length];
        if (!p) throw new Error("Thiếu người chơi");
        if (performance.now() >= due + 1000 / hz) late++;
        sent++;
        inFlight++;
        const seq = BigInt(1 + Math.floor(i / players.length));
        void p.room
          .input(p.match, seq, Uint8Array.of(1))
          .then(
            (ack) => {
              if (ack.sequence !== seq || ack.tick <= 0n) errors++;
              else if (ack.applied) p.applied++;
              else coalesced++;
              samples.push(performance.now() - due);
            },
            (reason) => {
              const code = String(reason?.code ?? "unknown");
              failures[code] = (failures[code] ?? 0) + 1;
              errors++;
            },
          )
          .finally(() => {
            inFlight--;
          });
      }
      await delay(Math.max(0, end - performance.now()));
      const atEnd = inFlight;
      await waitFor("hết lệnh chờ", () => inFlight === 0);
      let mismatches = 0;
      for (let i = 0; i < players.length; i += 2) {
        const a = players[i],
          b = players[i + 1];
        if (!a || !b) throw new Error("Thiếu cặp");
        const state = (await a.room.view()).current?.publicState;
        if (
          state?.length !== 8 ||
          new DataView(state.buffer, state.byteOffset, 8).getBigInt64(0) !== BigInt(a.applied + b.applied)
        )
          mismatches++;
        await a.room.input(a.match, BigInt(seconds * hz + 1), Uint8Array.of(127));
      }
      samples.sort((a, b) => a - b);
      const at = (q: number) => Number(samples[Math.ceil(q * samples.length) - 1]?.toFixed(2) ?? 0);
      const applied = players.reduce((n, p) => n + p.applied, 0);
      const tickMin = Math.min(...players.map((p) => (p.last - p.first + 1) / seconds));
      const framesMin = Math.min(...players.map((p) => p.frames / seconds));
      console.log(
        "LIVE_LOAD",
        JSON.stringify({
          rooms,
          players: players.length,
          seconds,
          hz,
          count,
          sent,
          applied,
          coalesced,
          errors,
          failures,
          late,
          atEnd,
          mismatches,
          tickMin,
          framesMin,
          p50: at(0.5),
          p95: at(0.95),
          p99: at(0.99),
          max: at(1),
        }),
      );
      expect(sent).toBe(count);
      expect(applied + coalesced).toBe(count);
      expect(applied).toBeGreaterThanOrEqual(count * 0.99);
      expect(late).toBe(0);
      expect(errors + mismatches).toBe(0);
      expect(samples.length).toBe(count);
      expect(tickMin).toBeGreaterThanOrEqual(58);
      expect(framesMin).toBeGreaterThanOrEqual(50);
      expect(at(0.99)).toBeLessThan(50);
    } finally {
      for (const p of players) {
        p.off();
        p.conn.stop();
      }
      await h.stop();
    }
  },
  (seconds + 300) * 1000,
);
