import { create, fromBinary, toBinary } from "@bufbuild/protobuf";
import { Currency, RoundBetRequestSchema, RoundBetResponseSchema, RoundOp } from "@bzn/protocol";
import { BalanceStore, bindConnection } from "@bzn/state";
import { afterAll, beforeAll, expect, it } from "vitest";
import { type ActionSettled, ClosedError } from "../src/index.js";
import { Harness, makeClient, waitFor } from "./support/harness.js";

let h: Harness;
beforeAll(async () => {
  h = await Harness.start("round");
});
afterAll(async () => {
  await h?.stop();
});

// Khác với đổi cổng trên cùng đối tượng: khởi động lại mất cả phiên lẫn danh sách phòng trong bộ nhớ.
it("T-ACCOUNT: đăng nhập lại sau khi ví đã giữ tiền phải nhận đúng mã chuyển tiền trên cổng thật", async () => {
  const room = await h.roundRoom();
  const actionId = "019ae9a4-3c00-7000-8000-000000000005";
  const body = toBinary(
    RoundBetRequestSchema,
    create(RoundBetRequestSchema, { actionId, round: 1n, amount: 100n, currency: Currency.VIN }),
  );
  const { conn: first, storage } = makeClient(h, 21, [h.url("A")]);
  const balances = new BalanceStore();
  const unbind = bindConnection(first, { balances });
  try {
    first.start();
    await first.whenReady();
    await first.joinRoom(room);
    await h.pauseRoundHold();
    const pending = expect(first.sendAction(RoundOp.BET, room, body, actionId)).rejects.toBeInstanceOf(ClosedError);
    await waitFor("ví đã giữ tiền", () => balances.current(Currency.VIN)?.amount === 900n);
    first.stop();
    await pending;
  } finally {
    unbind();
    first.stop();
  }
  const before = await h.roundLedger();
  expect(before).toMatchObject({ intents: 1, holds: 1, held: 100, confirmed: 0 });
  await h.handoffRound();
  const { conn: other } = makeClient(h, 22, [h.url("B")], {}, { storage });
  try {
    other.start();
    await other.whenReady();
    expect(other.joinedRooms).toEqual([]);
    expect(other.pendingActionCount).toBe(0);
  } finally {
    other.stop();
  }
  const { conn: again } = makeClient(h, 21, [h.url("B")], {}, { storage });
  const receipts: ActionSettled[] = [];
  again.on("actionSettled", (receipt) => receipts.push(receipt));
  try {
    expect(again.pendingActionCount).toBe(0);
    again.start();
    await again.whenReady();
    await waitFor("biên nhận từ phòng thật", () => receipts.length > 0);
    expect(receipts).toMatchObject([{ actionId, ok: true }]);
    const receipt = fromBinary(RoundBetResponseSchema, receipts[0]?.reply?.body ?? new Uint8Array());
    expect(before.transfers).toEqual([receipt.transferId]);
    expect(again.pendingActionCount).toBe(0);
    expect(await h.roundLedger()).toMatchObject({ intents: 1, holds: 1, held: 100, confirmed: 1, errors: 0 });
  } finally {
    again.stop();
  }
});
