import { Currency, ErrorCode, TablePhase } from "@bzn/protocol";
import { afterAll, beforeAll, expect, it } from "vitest";
import { TableKit } from "../src/index.js";
import { Harness, makeClient } from "./support/harness.js";
import { actionId } from "./support/two-cells.js";

let h: Harness;
beforeAll(async () => {
  h = await Harness.start("round");
});
afterAll(async () => {
  await h?.stop();
});

it("bàn hai người qua hai cổng, giấu lựa chọn, trả tiền và phí đúng một lần", async () => {
  const id = (await h.roundRoom()) + 300n;
  const a = makeClient(h, 21, [h.url("A")]).conn;
  const b = makeClient(h, 22, [h.url("B")]).conn;
  const spectator = makeClient(h, 23, [h.url("B")]).conn;
  const twin = makeClient(h, 21, [h.url("B")]).conn;
  const connections = [a, b, spectator, twin];
  try {
    for (const c of connections) c.start();
    await Promise.all(connections.map((c) => c.whenReady()));
    const one = new TableKit(a, id);
    const two = new TableKit(b, id);
    const watch = new TableKit(spectator, id);
    const other = new TableKit(twin, id);
    const terms = await one.join();
    await Promise.all([two.join(), watch.join(), other.join()]);
    expect(terms).toMatchObject({
      phase: TablePhase.SPECTATOR,
      buyIn: 20n,
      stake: 10n,
      fee: 1n,
      currency: Currency.VIN,
    });
    const s = actionId(),
      t = actionId();
    await one.seats.reserve(0, s);
    await two.seats.reserve(1, t);
    await expect(one.seats.confirm({ position: 0, reservationId: s })).rejects.toMatchObject({
      code: ErrorCode.PERMISSION_DENIED,
    });
    await expect(watch.buyIn(actionId(), s, terms)).rejects.toMatchObject({ code: ErrorCode.STALE_STATE });
    await expect(one.buyIn(actionId(), s, { ...terms, buyIn: 1n })).rejects.toMatchObject({
      code: ErrorCode.STALE_STATE,
    });
    const key = actionId();
    await one.buyIn(key, s, terms);
    await other.buyIn(key, s, terms);
    await expect(one.seats.release({ position: 0, reservationId: s })).rejects.toMatchObject({
      code: ErrorCode.PERMISSION_DENIED,
    });
    await two.buyIn(actionId(), t, terms);
    await expect.poll(async () => (await one.view()).phase, { timeout: 12000 }).toBe(TablePhase.PLAYING);
    const left = await one.view(),
      right = await two.view();
    expect(right.hand).toEqual(left.hand);
    const choice = actionId();
    await one.pick(choice, left, 2);
    await one.leave();
    await one.join();
    expect((await one.view()).myChoice).toBe(2);
    expect((await other.view()).myChoice).toBe(2);
    await other.pick(choice, left, 2);
    await expect(one.pick(choice, left, 3)).rejects.toMatchObject({ code: ErrorCode.DUPLICATE_ACTION_MISMATCH });
    expect(await watch.view()).toMatchObject({ phase: TablePhase.SPECTATOR, reservationId: "", myChoice: 0 });
    expect((await two.view()).myChoice).toBe(0);
    await expect(watch.pick(actionId(), left, 1)).rejects.toMatchObject({ code: ErrorCode.STALE_STATE });
    await one.requestExit(actionId(), left.reservationId);
    await two.pick(actionId(), right, 1);
    await expect.poll(async () => (await other.view()).phase, { timeout: 12000 }).toBe(TablePhase.CLOSED);
    await expect.poll(async () => (await two.view()).phase, { timeout: 12000 }).toBe(TablePhase.CLOSED);
    expect((await other.view()).returned).toBe(29n);
    expect((await two.view()).returned).toBe(10n);
    await other.buyIn(key, s, terms);
    const balance = async (c: typeof a) => (await c.refreshBalances()).find((x) => x.currency === Currency.VIN)?.amount;
    expect(await Promise.all([balance(a), balance(b), balance(spectator)])).toEqual([1009n, 990n, 1000n]);
    expect((await watch.seats.list()).occupied).toEqual([]);
    const sa = actionId(),
      sb = actionId();
    await one.seats.reserve(0, sa);
    await two.seats.reserve(1, sb);
    await one.buyIn(actionId(), sa, terms);
    await two.buyIn(actionId(), sb, terms);
    await expect.poll(async () => (await one.view()).phase, { timeout: 12000 }).toBe(TablePhase.PLAYING);
    const current = await one.view();
    await expect(one.pick(actionId(), left, 3)).rejects.toMatchObject({ code: ErrorCode.STALE_STATE });
    await one.pick(actionId(), current, 1);
    await h.pauseTable();
    await new Promise((resolve) => setTimeout(resolve, Math.max(0, Number(current.expiresAtMs) - a.serverNow() + 200)));
    await expect(two.pick(actionId(), await two.view(), 2)).rejects.toMatchObject({ code: ErrorCode.PHASE_CLOSED });
    await h.recoverTable();
    await expect.poll(async () => (await one.view()).phase, { timeout: 14000 }).toBe(TablePhase.CLOSED);
    await expect.poll(async () => (await two.view()).phase, { timeout: 10000 }).toBe(TablePhase.CLOSED);
    expect(await Promise.all([balance(a), balance(b)])).toEqual([1009n, 990n]);
    expect((await watch.view()).myChoice).toBe(0);
    expect(await h.tableLedger()).toEqual({
      hands: 2,
      fees: 1,
      discrepancies: 0,
      pending: 0,
      imbalances: 0,
      escrow: 0,
    });
    const waiting = actionId();
    await one.seats.reserve(0, waiting);
    await one.buyIn(actionId(), waiting, terms);
    await one.requestExit(actionId(), waiting);
    await expect.poll(async () => (await one.view()).phase, { timeout: 12000 }).toBe(TablePhase.CLOSED);
    expect((await one.view()).returned).toBe(20n);
    expect(await balance(a)).toBe(1009n);
    expect(await h.tableLedger()).toEqual({
      hands: 2,
      fees: 1,
      discrepancies: 0,
      pending: 0,
      imbalances: 0,
      escrow: 0,
    });
  } finally {
    for (const c of connections) c.stop();
  }
}, 60000);
