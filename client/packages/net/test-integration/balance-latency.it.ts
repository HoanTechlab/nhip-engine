import { create, toBinary } from "@bufbuild/protobuf";
import { Currency, RoundBetRequestSchema, RoundOp } from "@bzn/protocol";
import { BalanceStore, bindConnection, computed, watch } from "@bzn/state";
import { expect, it } from "vitest";
import { Harness, makeClient } from "./support/harness.js";

const USER = 21;
const TRIALS = 60;

function waitForBoth(stores: readonly BalanceStore[], currency: Currency, amount: bigint): Promise<number> {
  return new Promise((resolve, reject) => {
    const timeout = setTimeout(() => {
      unsubscribe();
      reject(new Error("Chưa cập nhật số dư ở cả hai phiên"));
    }, 4_000);
    const unsubscribe = watch(
      computed(() => stores.every((store) => store.balance(currency).get()?.amount === amount)),
      (both) => {
        if (both) {
          clearTimeout(timeout);
          unsubscribe();
          resolve(performance.now());
        }
      },
    );
  });
}

it.skipIf(process.env.BZN_MEASURE_BALANCES !== "1")("đo số dư từ lệnh cược tới hai SDK qua hai gateway", async () => {
  const harness = await Harness.start("round");
  const { conn: player } = makeClient(harness, USER, [harness.url("A")]);
  const { conn: lobby } = makeClient(harness, USER, [harness.url("B")]);
  const states = [new BalanceStore(), new BalanceStore()] as const;
  const unbindA = bindConnection(player, { balances: states[0] });
  const unbindB = bindConnection(lobby, { balances: states[1] });
  try {
    player.start();
    lobby.start();
    await Promise.all([player.whenReady(), lobby.whenReady()]);
    const room = await harness.roundRoom();
    await player.joinRoom(room);
    const observed: number[] = [];
    for (let i = 0; i < TRIALS; i++) {
      const currency = i % 2 === 0 ? Currency.VIN : Currency.XU;
      const amount = (currency === Currency.VIN ? 1000n : 80n) - BigInt(Math.floor(i / 2) + 1);
      const actionId = `019ae9a4-3c00-7000-8000-${(i + 1).toString(16).padStart(12, "0")}`;
      const bet = create(RoundBetRequestSchema, { actionId, round: 1n, amount: 1n, currency });
      const changed = waitForBoth(states, currency, amount);
      const started = performance.now();
      const [, updatedAt] = await Promise.all([
        player.sendAction(RoundOp.BET, room, toBinary(RoundBetRequestSchema, bet), actionId),
        changed,
      ]);
      observed.push(updatedAt - started);
    }
    const p95 = observed.sort((a, b) => a - b)[Math.ceil(TRIALS * 0.95) - 1] ?? Number.POSITIVE_INFINITY;
    console.info(`Cập nhật số dư trên hai gateway, ${TRIALS} lệnh, p95=${p95.toFixed(2)} ms`);
    expect(p95).toBeLessThan(200);
    for (const state of states) {
      expect(state.current(Currency.VIN)?.amount).toBe(970n);
      expect(state.current(Currency.XU)?.amount).toBe(50n);
    }
    expect(await harness.roundLedger()).toMatchObject({
      intents: TRIALS,
      confirmed: TRIALS,
      holds: TRIALS,
      held: TRIALS,
    });
  } finally {
    unbindA();
    unbindB();
    player.stop();
    lobby.stop();
    await harness.stop();
  }
});
