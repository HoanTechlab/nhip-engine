import { writeFile } from "node:fs/promises";
import { setTimeout as delay } from "node:timers/promises";
import { BauCuaFace, Currency, ErrorCode } from "@bzn/protocol";
import { expect, it } from "vitest";
import { type Connection, InstantRoom, RoundRoom } from "../src/index.js";
import { BauCuaRoom, MiniPokerRoom } from "./support/legacy-rooms.js";
import {
  actionId,
  client,
  forward,
  moveRoom,
  registerPlayer,
  roomOwner,
  sql,
  until,
  walletOwners,
} from "./support/two-cells.js";

const bauCuaId = 4n;
const miniPokerId = 5n;

async function roomCell(roomId: bigint) {
  const { node } = await roomOwner(roomId);
  if (node.startsWith("room-a-")) return "a";
  if (node.startsWith("room-b-")) return "b";
  throw new Error(`Phòng ${roomId} chưa có chủ ở A hoặc B`);
}

async function roundState(game: BauCuaRoom) {
  return await until(
    "Bầu cua còn ít nhất 6 giây nhận cược",
    () => game.state(),
    (state) => state.betsOpen && game.remainingMs(state.betClosesAtMs) >= 6000,
    25_000,
  );
}

async function sqlNoGaps(query: string) {
  expect(await sql("ledger", query)).toBe("0");
}

it.runIf(process.env.BZN_P1_GAMES === "1")(
  "Bầu cua và MiniPoker dùng chung phiên, chuyển chủ và khớp từng bút toán",
  async () => {
    const cleanup: (() => void)[] = [];
    const viewers: Connection[] = [];
    try {
      await walletOwners(2);
      const [idA, idB, gatewayA, gatewayB] = await Promise.all([
        forward("a", "identity", 18081, cleanup),
        forward("b", "identity", 18081, cleanup),
        forward("a", "gateway", 18082, cleanup),
        forward("b", "gateway", 18082, cleanup),
      ]);
      await moveRoom(bauCuaId, "a");
      await moveRoom(miniPokerId, "b");
      const { token, user } = await registerPlayer(idA, idB);
      const a = client([`ws://127.0.0.1:${gatewayA}/ws`], () => token);
      const b = client([`ws://127.0.0.1:${gatewayB}/ws`], () => token);
      viewers.push(a, b);
      a.start();
      b.start();
      await Promise.all([a.whenReady(), b.whenReady()]);

      const cauA = new BauCuaRoom(a, bauCuaId);
      const cauB = new BauCuaRoom(b, bauCuaId);
      const pokerA = new MiniPokerRoom(a, miniPokerId);
      const pokerB = new MiniPokerRoom(b, miniPokerId);
      const published: { round: bigint; dice: readonly number[] }[] = [];
      cleanup.push(cauB.watch((state) => published.push({ round: state.resultRound, dice: state.dice })));
      await Promise.all([cauA.join(), cauB.join(), pokerA.join(), pokerB.join()]);
      expect([...a.joinedRooms].sort()).toEqual([bauCuaId, miniPokerId]);
      const selected = BauCuaFace.GOURD;
      const open = await roundState(cauA);
      const roundAction = actionId();
      const firstSpin = actionId();
      const initial = await cauA.bet(roundAction, open.round, selected, 100n, Currency.VIN);
      const played = await pokerA.spin(firstSpin, 100n, Currency.VIN);
      expect(new Set(played.cards).size).toBe(5);
      expect(played.cards.every((card) => card >= 0 && card < 52)).toBe(true);

      expect(await roomCell(bauCuaId)).toBe("a");
      expect(await roomCell(miniPokerId)).toBe("b");
      const otherAction = actionId();
      const inFlight = pokerA.spin(otherAction, 100n, Currency.VIN);
      // Keep the pending promise handled even if a subsequent assertion fails.
      void inFlight.catch(() => {});
      const [roundMs, instantMs] = await Promise.all([moveRoom(bauCuaId, "b"), moveRoom(miniPokerId, "a")]);
      expect(Math.max(roundMs, instantMs)).toBeLessThan(10_000);
      const following = await inFlight;
      expect(following.transferId).not.toBe(played.transferId);
      expect(await pokerB.spin(otherAction, 100n, Currency.VIN)).toEqual(following);
      expect(await pokerB.spin(firstSpin, 100n, Currency.VIN)).toEqual(played);
      const genericSpin = await new InstantRoom(b, miniPokerId).spin(firstSpin, 100n, Currency.VIN);
      expect(genericSpin.values).toEqual(played.cards);
      expect(genericSpin.transferId).toBe(played.transferId);
      await expect(pokerB.spin(firstSpin, 101n, Currency.VIN)).rejects.toMatchObject({
        code: ErrorCode.DUPLICATE_ACTION_MISMATCH,
      });

      const result = await until(
        "hai gateway nhận kết quả đã ghi của Bầu cua",
        () => cauB.state(),
        (state) => state.resultRound === open.round,
        25_000,
      );
      expect((await cauA.state()).dice).toEqual(result.dice);
      expect(result.dice).toHaveLength(3);
      const genericRound = new RoundRoom(b, bauCuaId);
      expect((await genericRound.state()).outcome).toEqual(result.dice);
      expect(await genericRound.bet(roundAction, open.round, selected, 100n, Currency.VIN)).toEqual(initial);
      const event = await until(
        "gateway B đẩy cùng kết quả mà SDK thấy trong ảnh chụp",
        async () => published.find((state) => state.round === open.round),
        Boolean,
      );
      expect(event?.dice).toEqual(result.dice);
      expect(await cauB.bet(roundAction, open.round, selected, 100n, Currency.VIN)).toEqual(initial);
      await expect(cauB.bet(roundAction, open.round, BauCuaFace.CRAB, 100n, Currency.VIN)).rejects.toMatchObject({
        code: ErrorCode.DUPLICATE_ACTION_MISMATCH,
      });
      await expect(cauB.bet(actionId(), open.round, selected, 100n, Currency.VIN)).rejects.toMatchObject({
        code: ErrorCode.PHASE_CLOSED,
      });

      const ids = [initial.transferId, played.transferId, following.transferId];
      expect(ids.every((id) => /^[0-9a-f-]{36}$/.test(id))).toBe(true);
      const list = ids.map((id) => `'${id}'`).join(",");
      const states = await until(
        "ví chốt cược chung và hai lượt tức thời",
        () =>
          sql("ledger", `SELECT string_agg(state::text, ',' ORDER BY state) FROM tx_registry WHERE tx_id IN (${list})`),
        (v) => v === "2,7,7",
        20_000,
      );
      expect(states).toBe("2,7,7");
      const hits = BigInt(result.dice.filter((face) => face === selected).length);
      const won = hits === 0n ? 0n : 100n + 98n * hits;
      const expected = 1_000n - 300n + won + played.payout + following.payout;
      const snapshots = await Promise.all([a.getBalances(), b.getBalances()]);
      for (const snapshot of snapshots) {
        expect(snapshot.find((balance) => balance.currency === Currency.VIN)?.amount).toBe(expected);
      }
      expect(
        await sql(
          "ledger",
          `SELECT available, held FROM account WHERE account_id = bzn_wallet_account_id(1,${user},1)`,
        ),
      ).toBe(`${expected}|0`);
      await sqlNoGaps(
        `SELECT count(*) FROM (SELECT tx_id FROM ledger_entry WHERE tx_id IN (${list}) GROUP BY tx_id HAVING sum(amount) <> 0) bad`,
      );
      expect(
        await sql(
          "ledger",
          `SELECT count(*) FROM action_registry WHERE action_id IN ('${firstSpin}','${otherAction}')`,
        ),
      ).toBe("2");
      await writeFile(
        new URL("../../../../local/two-cells/p1-games.json", import.meta.url),
        JSON.stringify(
          { roundMs, instantMs, dice: result.dice, settlements: 1, spins: 2, balance: String(expected) },
          null,
          2,
        ),
        { mode: 0o600 },
      );
    } finally {
      for (const connection of viewers) connection.stop();
      for (const stop of cleanup) stop();
      await Promise.all([moveRoom(bauCuaId, "a"), moveRoom(miniPokerId, "b")]);
    }
  },
  110_000,
);

it.runIf(process.env.BZN_P1_BALANCE === "1")(
  "đo số dư hai game tới một phiên trong ô và một phiên khác ô",
  async () => {
    const cleanup: (() => void)[] = [];
    const connections: Connection[] = [];
    const wallets = [];
    try {
      await moveRoom(bauCuaId, "a");
      await moveRoom(miniPokerId, "b");
      const [idA, idB, gatewayA, gatewayB] = await Promise.all([
        forward("a", "identity", 18081, cleanup),
        forward("b", "identity", 18081, cleanup),
        forward("a", "gateway", 18082, cleanup),
        forward("b", "gateway", 18082, cleanup),
      ]);
      for (let i = 0; i < 16; i++) {
        const { token } = await registerPlayer(idA, idB);
        const round = i % 2 === 0;
        const local = round ? gatewayA : gatewayB;
        const other = round ? gatewayB : gatewayA;
        const [actor, same, cross] = [local, local, other].map((port) =>
          client([`ws://127.0.0.1:${port}/ws`], () => token),
        ) as [Connection, Connection, Connection];
        connections.push(actor, same, cross);
        const tracked = [same, cross].map((socket) => {
          const samples: { version: bigint; amount: bigint; time: number }[] = [];
          cleanup.push(
            socket.on("balance", ({ balance }) => {
              if (balance.currency === Currency.VIN) {
                samples.push({ version: balance.version, amount: balance.amount, time: performance.now() });
              }
            }),
          );
          return { samples, lastSeen: 0n };
        });
        const game = round ? new BauCuaRoom(actor, bauCuaId) : new MiniPokerRoom(actor, miniPokerId);
        for (const connection of [actor, same, cross]) connection.start();
        await Promise.all([actor.whenReady(), same.whenReady(), cross.whenReady()]);
        await game.join();
        wallets.push({ game, tracked });
      }
      const shared = wallets.find((wallet) => wallet.game instanceof BauCuaRoom)?.game as BauCuaRoom | undefined;
      if (!shared) throw new Error("Thiếu phiên giữ cửa cược");
      const open = await until(
        "Bầu cua còn 9 giây nhận cược cho phép đo",
        () => shared.state(),
        (state) => state.betsOpen && shared.remainingMs(state.betClosesAtMs) >= 9000,
        25_000,
      );
      const started = performance.now() + 50;
      const rate = 20;
      const perPlayer = 8;
      const measured = await Promise.all(
        wallets.map(async ({ game, tracked }, index) => {
          const measurements = [];
          let expected = 1000n;
          for (let order = 0; order < perPlayer; order++) {
            const scheduled = started + (order * wallets.length + index) * (1000 / rate);
            await delay(Math.max(0, scheduled - performance.now()));
            const sent = performance.now();
            if (game instanceof BauCuaRoom) {
              await game.bet(actionId(), open.round, BauCuaFace.GOURD, 10n, Currency.VIN);
              expected -= 10n;
            } else {
              const receipt = await game.spin(actionId(), 100n, Currency.VIN);
              expected += receipt.payout - 100n;
            }
            const timings = await Promise.all(
              tracked.map(async (peer) => {
                const point = await until(
                  "phiên quan sát nhận phiên bản số dư mới",
                  async () =>
                    peer.samples.find(
                      (sample) => sample.time >= sent && sample.version > peer.lastSeen && sample.amount === expected,
                    ),
                  Boolean,
                  5000,
                );
                if (!point) throw new Error("Thiếu mẫu độ trễ số dư");
                peer.lastSeen = point.version;
                return point.time - sent;
              }),
            );
            measurements.push({ sent, lag: sent - scheduled, local: timings[0] ?? 0, cross: timings[1] ?? 0 });
          }
          return measurements;
        }),
      );
      const rows = measured.flat();
      const p95 = (values: number[]) =>
        Math.round((values.toSorted((a, b) => a - b)[Math.ceil(values.length * 0.95) - 1] ?? 0) * 100) / 100;
      const timestamps = rows.map((row) => row.sent);
      const result = {
        players: wallets.length,
        commands: rows.length,
        offered: rate,
        sentPerSecond: Math.round((1_000 * (rows.length - 1)) / (Math.max(...timestamps) - Math.min(...timestamps))),
        p95ScheduleLagMs: p95(rows.map((row) => row.lag)),
        localP95: p95(rows.map((row) => row.local)),
        crossP95: p95(rows.map((row) => row.cross)),
      };
      await writeFile(
        new URL("../../../../local/two-cells/p1-balance.json", import.meta.url),
        JSON.stringify(result, null, 2),
        { mode: 0o600 },
      );
      expect(result.commands).toBe(wallets.length * perPlayer);
      expect(result.sentPerSecond).toBeGreaterThanOrEqual(rate * 0.95);
      expect(result.p95ScheduleLagMs).toBeLessThan(100);
      expect(result.localP95).toBeLessThan(200);
      expect(result.crossP95).toBeLessThan(300);
    } finally {
      for (const connection of connections) connection.stop();
      for (const stop of cleanup) stop();
    }
  },
  120_000,
);
