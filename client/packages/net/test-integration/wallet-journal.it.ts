import { writeFile } from "node:fs/promises";
import { Currency, ErrorCode, TablePhase } from "@bzn/protocol";
import { afterAll, beforeAll, expect, it } from "vitest";
import { InstantRoom, Lobby, TableKit } from "../src/index.js";
import { Harness, makeClient, waitFor } from "./support/harness.js";
import { actionId } from "./support/two-cells.js";

const journal = process.env.BZN_MIXED_BASELINE !== "1";
const turns = 24;
const players = Number(process.env.BZN_MIXED_PLAYERS ?? 3);
let h: Harness;

beforeAll(async () => {
  h = await Harness.start(journal ? "journal" : "round", players);
});
afterAll(async () => {
  await h?.stop();
});

function timing(values: number[]) {
  const sorted = [...values].sort((a, b) => a - b);
  const at = (fraction: number) => Number(sorted[Math.ceil(fraction * sorted.length) - 1]?.toFixed(2));
  return { n: values.length, p50: at(0.5), p99: at(0.99) };
}

async function stage<T>(label: string, work: Promise<T>) {
  try {
    return await work;
  } catch (cause) {
    throw new Error(label, { cause });
  }
}

async function duel(one: TableKit, two: TableKit) {
  const terms = await one.join();
  await two.join();
  const first = actionId();
  const second = actionId();
  await one.seats.reserve(0, first);
  await two.seats.reserve(1, second);
  const buy = actionId();
  await one.buyIn(buy, first, terms);
  await one.buyIn(buy, first, terms);
  await two.buyIn(actionId(), second, terms);
  await expect.poll(async () => (await one.view()).phase, { timeout: 12_000 }).toBe(TablePhase.PLAYING);
  const [a, b] = await Promise.all([one.view(), two.view()]);
  await one.pick(actionId(), a, 2);
  await one.requestExit(actionId(), a.reservationId);
  await two.pick(actionId(), b, 1);
  for (const seat of [one, two]) {
    await expect.poll(async () => (await seat.view()).phase, { timeout: 12_000 }).toBe(TablePhase.CLOSED);
  }
  expect((await one.view()).returned).toBe(29n);
  expect((await two.view()).returned).toBe(10n);
}

it("đo chung ví, sảnh, phòng, người chơi và chat qua hai cổng rồi đối chiếu toàn sổ", async () => {
  const room = await h.roundRoom();
  const a = makeClient(h, 21, [h.url("A")]).conn;
  const b = makeClient(h, 22, [h.url("B")]).conn;
  const c = makeClient(h, 23, [h.url("A")]).conn;
  const twin = makeClient(h, 21, [h.url("B")]).conn;
  const extra = Array.from({ length: players - 3 }, (_, n) => makeClient(h, 24 + n, [h.url(n % 2 ? "B" : "A")]).conn);
  const peers = [a, b, c, twin, ...extra];
  const config = {
    version: 1,
    expiresAtMs: Date.now() + 600_000,
    gatewayUrls: [h.url("A"), h.url("B")],
    games: [
      { id: "manual", name: "Theo ván" },
      { id: "test-instant", name: "Tức thời" },
      { id: "test-duel", name: "Đấu bàn" },
    ],
  };
  const hall = new Lobby(a, config);
  const table = new Lobby(b, config);
  const viewer = new Lobby(c, config);
  const outside = new Lobby(twin, config);
  const guests = extra.map((peer, n) => ({
    game: new InstantRoom(peer, room + 200n),
    lobby: new Lobby(peer, config),
    user: 24 + n,
    target: n % 2 ? room : 0n,
    text: `Chào từ người chơi ${24 + n}`,
  }));
  const inHall: string[] = [];
  const inRoom: string[] = [];
  const stopHall = outside.watchChat(0n, (event) => inHall.push(event.text));
  const stopRoom = viewer.watchChat(room, (event) => inRoom.push(event.text));
  const spins: number[] = [];
  const firstTurns: number[] = [];
  const followingTurns: number[] = [];
  const lists: number[] = [];
  const chat: number[] = [];
  const play = async (game: InstantRoom, lobby: Lobby) => {
    for (let i = 0; i < turns; i++) {
      const id = actionId();
      const start = performance.now();
      const result = await game.spin(id, 10n, Currency.VIN, Uint8Array.of(2));
      const elapsed = performance.now() - start;
      spins.push(elapsed);
      (i === 0 ? firstTurns : followingTurns).push(elapsed);
      expect(result.payout).toBe(2n);
      if (i === 0) {
        expect(await game.spin(id, 10n, Currency.VIN, Uint8Array.of(2))).toEqual(result);
        expect((await lobby.walletHistory(Currency.VIN, id)).entries).toHaveLength(1);
      }
      if (i % 6 === 0) {
        const before = performance.now();
        const snapshot = await lobby.list();
        lists.push(performance.now() - before);
        expect(snapshot.onlinePlayers).toBe(players);
      }
    }
  };
  try {
    for (const peer of peers) peer.start();
    await Promise.all(peers.map((peer) => peer.whenReady()));
    expect((await h.state()).A?.connections).toBe(2 + Math.ceil(extra.length / 2));
    expect((await h.state()).B?.connections).toBe(2 + Math.floor(extra.length / 2));
    await stage(
      "vào phòng chat",
      Promise.all([a.joinRoom(room), b.joinRoom(room), c.joinRoom(room), ...extra.map((p) => p.joinRoom(room))]),
    );
    const left = new InstantRoom(a, room + 200n);
    const right = new InstantRoom(b, room + 200n);
    const third = new InstantRoom(c, room + 200n);
    await stage(
      "vào phòng tức thời",
      Promise.all([left.join(), right.join(), third.join(), ...guests.map(({ game }) => game.join())]),
    );
    await expect.poll(async () => (await hall.list()).onlinePlayers, { timeout: 10_000 }).toBe(players);
    // Mỗi thiết bị mở sảnh riêng để cổng đăng ký nhận sự kiện sảnh.
    await Promise.all([outside.list(), viewer.list(), table.list(), ...guests.map(({ lobby }) => lobby.list())]);
    await expect(outside.history(room)).rejects.toMatchObject({ code: ErrorCode.PERMISSION_DENIED });
    const send = async (lobby: Lobby, target: bigint, text: string, seen: string[]) => {
      const start = performance.now();
      await lobby.chat(target, text);
      await waitFor(`nhận qua cổng khác ${text}`, () => seen.includes(text));
      chat.push(performance.now() - start);
    };
    const start = performance.now();
    await Promise.all([
      stage("lượt 21", play(left, hall)),
      stage("lượt 22", play(right, table)),
      stage("lượt 23", play(third, viewer)),
      ...guests.map(({ game, lobby, user }) => stage(`lượt ${user}`, play(game, lobby))),
      ...guests.map(({ lobby, target, text }) => send(lobby, target, text, target === 0n ? inHall : inRoom)),
      stage("bàn", duel(new TableKit(a, room + 300n), new TableKit(b, room + 300n))),
      send(hall, 0n, "Chào sảnh", inHall),
      send(table, room, "Chào phòng", inRoom),
    ]);
    const durationMs = Math.round(performance.now() - start);
    const sentTo = (id: bigint) => guests.filter((g) => g.target === id).map((g) => g.text);
    expect(inHall.sort()).toEqual(["Chào sảnh", ...sentTo(0n)].sort());
    expect(inRoom.sort()).toEqual(["Chào phòng", ...sentTo(room)].sort());
    expect((await viewer.history(room)).messages.map((m) => m.text).sort()).toEqual(inRoom);
    expect((await outside.history(0n)).messages.map((m) => m.text).sort()).toEqual(inHall);
    await c.leaveRoom(room);
    await expect(viewer.history(room)).rejects.toMatchObject({ code: ErrorCode.PERMISSION_DENIED });
    await c.joinRoom(room);
    expect((await viewer.history(room)).messages).toHaveLength(inRoom.length);
    const base = 1000n - BigInt(turns * 8);
    const amounts = await Promise.all(
      peers.map(async (peer) => {
        const balances = await peer.refreshBalances();
        expect(balances.find((v) => v.currency === Currency.XU)?.amount).toBe(80n);
        return balances.find((v) => v.currency === Currency.VIN)?.amount;
      }),
    );
    expect(amounts).toEqual([base + 9n, base - 10n, base, base + 9n, ...extra.map(() => base)]);
    expect(await h.tableLedger()).toEqual({
      hands: 1,
      fees: 1,
      discrepancies: 0,
      pending: 0,
      imbalances: 0,
      escrow: 0,
    });
    const audit = await h.walletAudit();
    expect(audit).toMatchObject({
      actions: players * turns,
      spins: players * turns,
      // 4 dòng nạp ban đầu mỗi người, 3 dòng mỗi lượt chơi, 16 dòng chuyển vào/ra bàn và 3 dòng chốt.
      entries: players * (4 + turns * 3) + 19,
      unfinishedOrRefused: 0,
      pot: players * turns,
      players: Number(base * BigInt(players) - 1n),
      held: 0,
      unbalanced: false,
      errors: 0,
      backlog: 0,
    });
    expect(audit.online).toBe(audit.batches);
    expect(audit.batches > 0).toBe(journal);
    expect(audit.rows > 0).toBe(journal);
    expect(spins).toHaveLength(players * turns);
    expect(lists).toHaveLength(players * (turns / 6));
    expect(chat).toHaveLength(players - 1);
    const report = JSON.stringify({
      journal,
      players,
      durationMs,
      spinsMs: timing(spins),
      firstTurnsMs: timing(firstTurns),
      followingTurnsMs: timing(followingTurns),
      lobbyMs: timing(lists),
      chatMs: timing(chat),
      audit,
    });
    if (process.env.BZN_MIXED_REPORT) await writeFile(process.env.BZN_MIXED_REPORT, `${report}\n`, { flag: "wx" });
    console.log("WALLET_MIXED", report);
  } finally {
    stopRoom();
    stopHall();
    for (const peer of peers) peer.stop();
  }
});
