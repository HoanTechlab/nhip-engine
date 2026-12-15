import { ChatAction, Currency, ErrorCode, RoomAvailability } from "@bzn/protocol";
import { afterAll, beforeAll, expect, it } from "vitest";
import { InstantRoom, Lobby, SeatClient, StateRoom } from "../src/index.js";
import { Harness, makeClient, waitFor } from "./support/harness.js";
import { actionId } from "./support/two-cells.js";

let h: Harness;
beforeAll(async () => {
  h = await Harness.start("round");
});
afterAll(async () => {
  await h?.stop();
});

it("đếm theo tài khoản trên hai cổng, chơi ở hai phòng và chỉ chat trong phòng đã vào", async () => {
  const room = await h.roundRoom();
  const a = makeClient(h, 21, [h.url("A")]).conn;
  const b = makeClient(h, 21, [h.url("B")]).conn;
  const config = {
    version: 1,
    expiresAtMs: Date.now() + 600_000,
    gatewayUrls: [h.url("A"), h.url("B")],
    games: [
      { id: "manual", name: "Theo ván" },
      { id: "test-counter", name: "Bộ đếm" },
    ],
  };
  const lobby = new Lobby(a, config);
  const other = new Lobby(b, config);
  const samples: bigint[] = [];
  const stopPots = other.watchJackpots((snapshot) => {
    const pot = snapshot.pots.find((x) => x.currency === Currency.VIN && x.gameId === 1n && x.stake === 0n);
    if (pot) samples.push(BigInt(pot.amount));
  });
  const counter = new StateRoom(a, room + 100n);
  const chat: string[] = [];
  const stop = other.watchChat(room, (event) => chat.push(`${event.userId}|${event.text}`));
  try {
    a.start();
    b.start();
    await Promise.all([a.whenReady(), b.whenReady()]);
    expect([a.protocolVersion, b.protocolVersion]).toEqual([2, 2]);
    expect(a.maxFrameBytes).toBe(65536);
    await expect(lobby.chat(room, "chưa vào")).rejects.toMatchObject({ code: ErrorCode.PERMISSION_DENIED });
    await expect
      .poll(async () => (await lobby.list()).rooms.map((r) => r.availability), { timeout: 10_000 })
      .toEqual([RoomAvailability.ONLINE, RoomAvailability.ONLINE]);
    const partial = new Lobby(a, { ...config, games: config.games.slice(1) });
    expect((await partial.list()).rooms.map((r) => r.gameName)).toEqual(["Bộ đếm"]);
    await Promise.all([a.joinRoom(room), b.joinRoom(room)]);
    const seats = new SeatClient(a, room + 100n);
    const twin = new SeatClient(b, room + 100n);
    await expect(seats.list()).rejects.toMatchObject({ code: ErrorCode.PERMISSION_DENIED });
    const snapshot = await counter.join();
    await b.joinRoom(room + 100n);
    const reservationId = actionId();
    const held = await seats.reserve(0, reservationId);
    expect(held.capacity).toBe(2);
    expect(held.occupied[0]).toMatchObject({ reservationId, confirmed: false });
    const claim = { position: 0, reservationId };
    expect((await twin.confirm(claim)).occupied[0]?.confirmed).toBe(true);
    await b.leaveRoom(room + 100n);
    await b.joinRoom(room + 100n);
    expect((await twin.list()).occupied[0]).toMatchObject({ reservationId, confirmed: true });
    await expect(seats.reserve(1, actionId())).rejects.toMatchObject({ code: ErrorCode.STALE_STATE });
    expect((await seats.release(claim)).occupied).toEqual([]);
    expect((await twin.release(claim)).occupied).toEqual([]);
    await b.leaveRoom(room + 100n);
    const group = (await lobby.list()).rooms.find((r) => r.roomId === room + 100n)?.seatGroup;
    if (!group) throw new Error("Thiếu nhóm ghế");
    const key = actionId();
    const fast = await lobby.quickSeat(group, key);
    expect(fast.roomId).toEqual(room + 100n);
    expect(fast.seat.confirmed).toBe(false);
    await expect(other.quickSeat(group, key)).rejects.toMatchObject({ code: ErrorCode.PERMISSION_DENIED });
    await other.list();
    expect(await other.quickSeat(group, key)).toEqual(fast);
    await expect(twin.list()).rejects.toMatchObject({ code: ErrorCode.PERMISSION_DENIED });
    await b.joinRoom(room + 100n);
    await twin.release(fast.seat);
    await b.leaveRoom(room + 100n);
    await expect(lobby.quickSeat(group, key)).rejects.toMatchObject({ code: ErrorCode.ACTION_EXPIRED });
    await counter.command("019ae9a4-3c00-7000-8000-000000000045", BigInt(snapshot.version), 1, Uint8Array.of(4));
    const next = await counter.state();
    expect(new DataView(next.state.buffer, next.state.byteOffset).getBigInt64(0)).toBe(4n);
    await expect
      .poll(async () => (await lobby.list()).rooms.map((r) => r.onlinePlayers), { timeout: 10_000 })
      .toEqual([1, 1]);
    expect((await other.list()).onlinePlayers).toBe(1);
    await expect(lobby.chat(room, "a\nb")).rejects.toMatchObject({ code: ErrorCode.INVALID_ARGUMENT });
    await lobby.chat(room, "  Xin chào  ");
    await expect(other.chat(room, "gửi quá nhanh")).rejects.toMatchObject({ code: ErrorCode.RATE_LIMITED });
    await waitFor("tin nhắn tới cổng bên kia", () => chat.length === 1);
    expect(chat).toEqual(["21|Xin chào"]);
    const message = (await lobby.history(room)).messages[0];
    expect(message?.text).toBe("Xin chào");
    await expect(other.chat(0n, "ở sảnh")).rejects.toMatchObject({ code: ErrorCode.RATE_LIMITED });
    await a.leaveRoom(room);
    await expect(lobby.history(room)).rejects.toMatchObject({ code: ErrorCode.PERMISSION_DENIED });
    const roomAfterLeave: string[] = [];
    const unsubscribe = lobby.watchChat(room, (event) => roomAfterLeave.push(event.text));
    const hall: string[] = [];
    const unwatch = other.watchChat(0n, (event) => hall.push(event.removed ? "đã ẩn" : event.text));
    await new Promise((resolve) => setTimeout(resolve, 1050));
    await other.chat(room, "chỉ trong phòng");
    await waitFor("tin phòng sau khi rời", () => chat.length === 2);
    expect(roomAfterLeave).toEqual([]);
    expect(hall).toEqual([]);
    await new Promise((resolve) => setTimeout(resolve, 1050));
    await lobby.chat(0n, "Xin chào sảnh");
    await waitFor("tin sảnh sang cổng bên kia", () => hall.length === 1);
    const recent = await other.history(0n);
    expect(recent.messages.map((m) => m.text)).toEqual(["Xin chào sảnh"]);
    expect(recent.moderator).toBe(true);
    await lobby.moderate(0n, {
      action: ChatAction.REMOVE,
      reason: "gửi nhầm",
      messageId: BigInt(recent.messages[0]?.messageId ?? 0),
    });
    await waitFor("thu hồi ở cổng thứ hai", () => hall.length === 2);
    expect(hall).toEqual(["Xin chào sảnh", "đã ẩn"]);
    expect((await other.history(0n)).messages).toEqual([]);
    expect(chat).toEqual(["21|Xin chào", "21|chỉ trong phòng"]);
    unsubscribe();
    unwatch();
    await expect(lobby.chat(room, "đã rời")).rejects.toMatchObject({ code: ErrorCode.PERMISSION_DENIED });
    await counter.leave();
    await expect
      .poll(async () => (await lobby.list()).rooms.map((r) => r.onlinePlayers), { timeout: 10_000 })
      .toEqual([1, 0]);
    await b.leaveRoom(room);
    await expect
      .poll(async () => (await lobby.list()).rooms.map((r) => r.onlinePlayers), { timeout: 10_000 })
      .toEqual([0, 0]);
    expect((await h.roundLedger()).intents).toBe(0);

    await waitFor("ảnh hũ trước lượt", () => samples.includes(0n));
    const first = new InstantRoom(a, room + 200n);
    const second = new InstantRoom(b, room + 200n);
    await Promise.all([first.join(), second.join()]);
    const id = actionId();
    await expect(
      first.spin("019ae9a4-3c00-7000-8000-000000000046", 10n, Currency.VIN, Uint8Array.of(2)),
    ).rejects.toMatchObject({ code: ErrorCode.ACTION_EXPIRED });
    await expect(first.spin(id, 10n, Currency.VIN, Uint8Array.of(4))).rejects.toMatchObject({
      code: ErrorCode.INVALID_ARGUMENT,
    });
    const [left, right] = await Promise.all([
      first.spin(id, 10n, Currency.VIN, Uint8Array.of(2)),
      second.spin(id, 10n, Currency.VIN, Uint8Array.of(2)),
    ]);
    expect(left).toEqual(right);
    expect(left).toMatchObject({ values: [2], payout: 2n });
    await expect(second.spin(id, 10n, Currency.VIN, Uint8Array.of(3))).rejects.toMatchObject({
      code: ErrorCode.DUPLICATE_ACTION_MISMATCH,
    });
    const lines = (await other.walletHistory(Currency.VIN, id)).entries;
    expect(lines.length).toBeGreaterThan(0);
    expect((await lobby.walletHistory(Currency.XU, id)).entries).toEqual([]);
    await expect(lobby.walletHistory(Currency.VIN, "không hợp lệ")).rejects.toMatchObject({
      code: ErrorCode.INVALID_ARGUMENT,
    });
    const balances = await b.refreshBalances();
    expect(balances.find((x) => x.currency === Currency.VIN)?.amount).toBe(992n);
    expect(balances.find((x) => x.currency === Currency.XU)?.amount).toBe(80n);
    await waitFor("hũ đã ghi sổ qua cổng thứ hai", () => samples.includes(1n));
    expect(samples.every((amount) => amount === 0n || amount === 1n)).toBe(true);
    await Promise.all([first.leave(), second.leave()]);
  } finally {
    stopPots();
    stop();
    a.stop();
    b.stop();
  }
});
