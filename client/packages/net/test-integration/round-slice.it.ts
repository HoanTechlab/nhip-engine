import { create, fromBinary, toBinary } from "@bufbuild/protobuf";
import {
  Currency,
  ErrorCode,
  RoundBetRequestSchema,
  RoundBetResponseSchema,
  RoundOp,
  RoundStateSchema,
} from "@bzn/protocol";
import { BalanceStore, bindConnection, RoomStore, SessionStore } from "@bzn/state";
import { afterAll, beforeAll, expect, it } from "vitest";
import type { Connection, ResyncedEvent } from "../src/index.js";
import { Harness, makeClient, waitFor } from "./support/harness.js";

let h: Harness;
beforeAll(async () => {
  h = await Harness.start("round");
});
afterAll(async () => {
  await h?.stop();
});

const USER = 21;
const FIRST = "019ae9a4-3c00-7000-8000-000000000001";
const SECOND = "019ae9a4-3c00-7000-8000-000000000002";
const INVALID = "019ae9a4-3c00-7000-8000-000000000003";
const THIRD = "019ae9a4-3c00-7000-8000-000000000004";

function bet(actionId: string, round: bigint, amount: bigint) {
  return toBinary(
    RoundBetRequestSchema,
    create(RoundBetRequestSchema, { actionId, round, amount, currency: Currency.VIN }),
  );
}

async function transfer(conn: Connection, room: bigint, payload: Uint8Array, actionId: string) {
  const reply = await conn.sendAction(RoundOp.BET, room, payload, actionId);
  return fromBinary(RoundBetResponseSchema, reply.body).transferId;
}

it("gửi lại đúng vé sau khi phòng đổi chủ và lấy lại số dư đã bỏ lỡ từ ví thật", async () => {
  const room = await h.roundRoom();
  const { conn: player, gate } = makeClient(h, USER, [h.url("A"), h.url("B")]);
  const { conn: lobby } = makeClient(h, USER, [h.url("B")]);
  const playerBalances = new BalanceStore();
  const lobbyBalances = new BalanceStore();
  const rooms = new RoomStore((body) => ({ version: 0n, event: body }));
  const session = new SessionStore();
  const syncs: ResyncedEvent[] = [];
  player.on("resynced", (e) => syncs.push(e));
  const unbindPlayer = bindConnection(player, { balances: playerBalances, rooms, session });
  const unbindLobby = bindConnection(lobby, { balances: lobbyBalances });

  try {
    player.start();
    lobby.start();
    await Promise.all([player.whenReady(), lobby.whenReady()]);
    expect(session.userId.get()).toBe(BigInt(USER));
    const firstSession = session.sessionId.get();
    expect(firstSession).toBeTruthy();
    expect(playerBalances.current(Currency.VIN)?.amount).toBe(1000n);
    expect(playerBalances.current(Currency.XU)?.amount).toBe(80n);

    const firstBet = bet(FIRST, 1n, 100n);
    await expect(lobby.request(RoundOp.BET, firstBet, { room })).rejects.toMatchObject({
      code: ErrorCode.PERMISSION_DENIED,
    });
    const joined = await player.joinRoom(room);
    expect(fromBinary(RoundStateSchema, joined.state)).toMatchObject({ round: 1n, betsOpen: true });
    const first = await transfer(player, room, firstBet, FIRST);
    expect(first).toMatch(/^[0-9a-f]{8}-[0-9a-f]{4}-7[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/);
    await waitFor(
      "số dư ở phòng và sảnh",
      () =>
        playerBalances.current(Currency.VIN)?.amount === 900n && lobbyBalances.current(Currency.VIN)?.amount === 900n,
    );
    expect(lobbyBalances.current(Currency.VIN)?.held).toBe(100n);
    expect(await h.roundLedger()).toMatchObject({
      intents: 1,
      confirmed: 1,
      holds: 1,
      held: 100,
      ownerEpoch: 1,
      errors: 0,
    });

    // Ví ghi bền khoản giữ, nhưng phòng còn chờ kết quả nên chưa thể trả lời client.
    await h.pauseRoundHold();
    const secondResult = transfer(player, room, bet(SECOND, 1n, 75n), SECOND);
    void secondResult.catch(() => undefined); // nhánh dọn dẹp có thể dừng kết nối trước khi thử lại
    await waitFor(
      "ví đã ghi khoản giữ",
      () =>
        playerBalances.current(Currency.VIN)?.amount === 825n && lobbyBalances.current(Currency.VIN)?.amount === 825n,
    );
    const beforeHandoff = await h.roundLedger();
    expect(beforeHandoff).toMatchObject({ intents: 2, confirmed: 1, holds: 2, held: 175 });
    gate.block(h.url("B"));
    await h.abortGateway("A");
    await waitFor("máy khách mất kết nối", () => playerBalances.needsSync.get());
    await h.handoffRound();
    await lobby.joinRoom(room);
    const third = await transfer(lobby, room, bet(THIRD, 2n, 50n), THIRD);
    await waitFor("số dư trên gateway B", () => lobbyBalances.current(Currency.VIN)?.amount === 775n);
    expect(playerBalances.current(Currency.VIN)?.amount).toBe(825n);

    gate.unblock(h.url("B"));
    await player.whenReady();
    expect(session.sessionId.get()).not.toBe(firstSession);
    expect(player.joinedRooms).toEqual([room]);
    expect(syncs.at(-1)).toMatchObject({ reason: "gateway-switch", failedRooms: [] });
    expect(syncs.at(-1)?.snapshots.map((s) => s.roomId)).toEqual([room]);
    const restored = rooms.current(room);
    expect(restored?.needsSync).toBe(false);
    expect(restored?.version).toBeGreaterThan(joined.version);
    expect(fromBinary(RoundStateSchema, restored?.state ?? new Uint8Array())).toMatchObject({
      round: 2n,
      betsOpen: true,
    });
    const second = await secondResult;
    expect(beforeHandoff.transfers).toContain(second);
    expect(new Set([first, second, third]).size).toBe(3);
    expect(playerBalances.needsSync.get()).toBe(false);
    expect(playerBalances.current(Currency.VIN)).toEqual(lobbyBalances.current(Currency.VIN));
    expect(playerBalances.current(Currency.VIN)?.amount).toBe(775n);
    expect(playerBalances.current(Currency.XU)?.amount).toBe(80n);

    expect(await transfer(player, room, firstBet, FIRST)).toBe(first);
    await expect(player.request(RoundOp.BET, bet(FIRST, 1n, 200n), { room })).rejects.toMatchObject({
      code: ErrorCode.DUPLICATE_ACTION_MISMATCH,
    });
    await expect(player.request(RoundOp.BET, bet(INVALID, 2n, 5_000n), { room })).rejects.toMatchObject({
      code: ErrorCode.INSUFFICIENT_FUNDS,
    });
    expect(await h.roundLedger()).toEqual({
      intents: 4,
      confirmed: 3,
      holds: 3,
      held: 225,
      transfers: [first, second, third].sort(),
      ownerEpoch: 2,
      errors: 0,
    });
    const refreshed = await player.getBalances();
    expect(refreshed.find((value) => value.currency === Currency.VIN)?.held).toBe(225n);
    expect(refreshed.find((value) => value.currency === Currency.VIN)?.amount).toBe(775n);
    expect(refreshed.find((value) => value.currency === Currency.XU)?.amount).toBe(80n);
  } finally {
    unbindPlayer();
    unbindLobby();
    player.stop();
    lobby.stop();
  }
});
