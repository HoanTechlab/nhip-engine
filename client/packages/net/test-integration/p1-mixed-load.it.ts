import { writeFile } from "node:fs/promises";
import { setTimeout as delay } from "node:timers/promises";
import { BauCuaFace, Currency, ErrorCode, type RoundState } from "@bzn/protocol";
import { expect, it } from "vitest";
import type { Connection } from "../src/index.js";
import { BauCuaRoom, MiniPokerRoom } from "./support/legacy-rooms.js";
import {
  actionId,
  client,
  command,
  forward,
  moveRoom,
  registerPlayer,
  roomOwner,
  sql,
  until,
} from "./support/two-cells.js";

const initial = 100_000n;
const rate = 20;
const seconds = 45;
const roundRoom = 4n;
const instantRoom = 5n;

function quantile(points: number[], percentile: number) {
  return Math.round((points.sort((a, b) => a - b)[Math.ceil(points.length * percentile) - 1] ?? 0) * 100) / 100;
}

it.runIf(process.env.BZN_P1_MIXED === "1")(
  "đo tải hai game thật và cắt leaf ô giữ phòng Bầu cua",
  async () => {
    const teardown: (() => void)[] = [];
    const sockets: Connection[] = [];
    let stopped = false;
    let sending: Promise<unknown> = Promise.resolve();
    let drill: Promise<void> | undefined;
    try {
      await moveRoom(roundRoom, "a");
      await moveRoom(instantRoom, "b");
      const [idA, idB, gA, gB] = await Promise.all([
        forward("a", "identity", 18081, teardown),
        forward("b", "identity", 18081, teardown),
        forward("a", "gateway", 18082, teardown),
        forward("b", "gateway", 18082, teardown),
      ]);
      const urls = [gA, gB].map((port) => `ws://127.0.0.1:${port}/ws`);
      const players = [];
      for (let i = 0; i < 16; i++) {
        const { user, token } = await registerPlayer(idA, idB);
        await sql(
          "ledger",
          `SELECT bzn_wallet_open_aggregate(6, 8, 1, true);
           SELECT bzn_wallet_credit(uuidv7(), bzn_wallet_account_id(6,8,1),
             bzn_wallet_account_id(1,${user},1), ${initial - 1000n}, '\\x01'::bytea)`,
        );
        const socket = client(i % 2 === 0 ? urls : [...urls].reverse(), () => token);
        const bauCua = new BauCuaRoom(socket, roundRoom);
        const poker = new MiniPokerRoom(socket, instantRoom);
        sockets.push(socket);
        socket.start();
        await socket.whenReady();
        await Promise.all([bauCua.join(), poker.join()]);
        players.push({ user, socket, bauCua, poker });
      }
      const watch = players[1]?.bauCua;
      if (!watch) throw new Error("Thiếu phiên đọc cửa sổ cược");
      let state: RoundState | undefined;
      const observe = async () => {
        while (!stopped) {
          try {
            state = await watch.state();
          } catch {
            state = undefined;
          }
          await delay(350);
        }
      };
      const observer = observe();
      const start = performance.now();
      let roomRecoveryMs = 0;
      let cutAt = 0;
      let healedAt = 0;
      drill = (async () => {
        await delay(13_000);
        if (stopped) return;
        cutAt = performance.now();
        await command("leaf-off", "a");
        await until(
          "ô B giành phòng Bầu cua",
          () => roomOwner(roundRoom),
          (head) => head.node.startsWith("room-b-"),
          16_000,
        );
        roomRecoveryMs = Math.round(performance.now() - cutAt);
        await command("leaf-on", "a");
        healedAt = performance.now();
      })();
      void drill.catch(() => {});
      // Each time slot is recorded, including a closed window; attempts don't wait for earlier replies.
      const jobs = [];
      let skippedClosed = 0;
      let skippedBusy = 0;
      const busy = new Set<string>();
      for (let i = 0; i < rate * seconds; i++) {
        await delay(Math.max(0, start + (1000 * i) / rate - performance.now()));
        const player = players[i % players.length];
        if (!player) throw new Error("Thiếu người chơi thử");
        const instant = i % 3 !== 0;
        const window = state;
        if (!instant && (!window?.betsOpen || player.bauCua.remainingMs(window.betClosesAtMs) < 200)) {
          skippedClosed++;
          continue;
        }
        if (busy.has(player.user)) {
          skippedBusy++;
          continue;
        }
        busy.add(player.user);
        const id = actionId();
        const sent = performance.now();
        const action =
          instant || !window
            ? player.poker.spin(id, 100n, Currency.VIN)
            : player.bauCua.bet(id, window.round, BauCuaFace.GOURD, 1n, Currency.VIN);
        jobs.push(
          action
            .then(
              (receipt) => ({ id: receipt.transferId, actionId: id, sent, ms: performance.now() - sent, instant }),
              (error: unknown) => ({ error, sent, instant }),
            )
            .finally(() => busy.delete(player.user)),
        );
      }
      sending = Promise.all(jobs);
      await drill;
      const replies = await Promise.all(jobs);
      stopped = true;
      await observer;
      const receipts = replies.filter((value) => "id" in value);
      const closed = replies.filter((value) => "error" in value);
      expect(
        closed.every((value) => value.error && (value.error as { code?: number }).code === ErrorCode.PHASE_CLOSED),
      ).toBe(true);
      expect(receipts.filter((r) => r.instant).length).toBeGreaterThan(0);
      expect(receipts.some((r) => !r.instant)).toBe(true);
      expect(new Set(receipts.map((r) => r.id)).size).toBe(receipts.length);
      const ids = receipts.map((r) => r.id);
      expect(ids.every((id) => /^[0-9a-f-]{36}$/.test(id))).toBe(true);
      const list = ids.map((id) => `'${id}'`).join(",");
      await until(
        "chốt hết lượt đã xác nhận trong cả hai game",
        () => sql("ledger", `SELECT count(*) FROM tx_registry WHERE tx_id IN (${list}) AND state IN (2,7)`),
        (value) => Number(value) === ids.length,
        35_000,
      );
      const users = players.map((p) => p.user).join(",");
      const mismatch = await sql(
        "ledger",
        `SELECT count(*) FROM account a WHERE a.kind=1 AND a.currency=1 AND a.owner_ref::bigint IN (${users})
             AND (a.held<>0 OR a.available<>(SELECT coalesce(sum(e.amount),0) FROM ledger_entry e WHERE e.account_id=a.account_id))`,
      );
      const unbalanced = await sql(
        "ledger",
        `SELECT count(*) FROM (SELECT tx_id FROM ledger_entry WHERE tx_id IN (${list}) GROUP BY tx_id HAVING sum(amount)<>0) e`,
      );
      expect(mismatch).toBe("0");
      expect(unbalanced).toBe("0");
      const steady = receipts.filter((r) => r.sent < cutAt - 500 || r.sent > healedAt + 1500);
      const interruption = receipts.filter((r) => r.sent >= cutAt && r.sent <= healedAt);
      const result = {
        seconds,
        rate,
        players: players.length,
        scheduled: rate * seconds,
        attempted: replies.length,
        roundAccepted: receipts.filter((r) => !r.instant).length,
        spinsAccepted: receipts.filter((r) => r.instant).length,
        skippedClosed,
        skippedBusy,
        phaseClosed: closed.length,
        steadyP99Ms: quantile(
          steady.map(({ ms }) => ms),
          0.99,
        ),
        failureP99Ms: quantile(
          interruption.map(({ ms }) => ms),
          0.99,
        ),
        roomRecoveryMs,
        unbalanced: Number(unbalanced),
        mismatch: Number(mismatch),
      };
      await writeFile(
        new URL("../../../../local/two-cells/p1-mixed.json", import.meta.url),
        JSON.stringify(result, null, 2),
        { mode: 0o600 },
      );
      expect(roomRecoveryMs).toBeLessThan(10_000);
      expect(replies.length + skippedClosed + skippedBusy).toBe(rate * seconds);
    } finally {
      stopped = true;
      for (const socket of sockets) socket.stop();
      for (const stop of teardown) stop();
      await drill?.catch(() => {});
      await command("leaf-on", "a");
      await sending.catch(() => {});
      await moveRoom(roundRoom, "a");
    }
  },
  150_000,
);
