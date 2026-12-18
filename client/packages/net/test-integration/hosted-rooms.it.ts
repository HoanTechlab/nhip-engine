import { Currency, ErrorCode, RoomMode, RoomRole, SystemOp, TablePhase, WalletOp } from "@bzn/protocol";
import { afterAll, beforeAll, expect, it } from "vitest";
import { type Connection, HostedRoom, invitationLink, Lobby, parseInvitationLink, TableKit } from "../src/index.js";
import { Harness, makeClient, waitFor } from "./support/harness.js";
import { actionId } from "./support/two-cells.js";

let h: Harness;
let free: bigint;
let a: Connection, b: Connection, c: Connection, d: Connection;
const denied = { code: ErrorCode.PERMISSION_DENIED };

beforeAll(async () => {
  h = await Harness.start("round", 4);
  await h.enableHosted();
  free = (await h.roundRoom()) + 100n;
  const client = (id: number) => makeClient(h, id, [h.url(id % 2 ? "A" : "B")]).conn;
  a = client(21);
  b = client(22);
  c = client(23);
  d = client(24);
  for (const p of [a, b, c, d]) p.start();
  await Promise.all([a, b, c, d].map((p) => p.whenReady()));
});
afterAll(async () => {
  for (const p of [a, b, c, d]) p?.stop();
  await h?.stop();
});

function lobby(peer: Connection) {
  return new Lobby(peer, {
    version: 1,
    expiresAtMs: Date.now() + 60_000,
    gatewayUrls: [h.url("A"), h.url("B")],
    games: [{ id: "test-counter", name: "Thử" }],
  });
}

it("phòng riêng, khách xem và chơi lại không cần ví, hoãn mời ra đến khi dừng", async () => {
  const one = new HostedRoom(a, free),
    two = new HostedRoom(b, free),
    watch = new HostedRoom(c, free),
    other = new HostedRoom(d, free);
  const fresh = await one.create("Một", true);
  expect(fresh).toMatchObject({ host: 21n, wallet: false, idleSeconds: 300 });
  const deadline = fresh.members[0]?.idleDeadlineMs;
  expect((await one.view()).members[0]?.idleDeadlineMs).toBe(deadline);
  await expect(two.enter("Hai")).rejects.toMatchObject(denied);
  let received = "";
  const off = HostedRoom.onInvitation(b, (t) => {
    received = t.invitationId;
  });
  const direct = await one.invite(22n);
  await waitFor("nhận mời đích danh", () => received === direct.invitationId);
  off();
  await expect(other.accept(direct, "Lạ")).rejects.toMatchObject(denied);
  await two.accept(direct, "Hai");
  const old = await one.invite();
  await one.revoke(old.invitationId);
  await expect(other.accept(old, "Lạ")).rejects.toMatchObject(denied);
  const url = invitationLink("https://example.org/play", await one.invite(0n, RoomRole.OBSERVER));
  const ticket = parseInvitationLink(url);
  await expect(other.accept({ ...ticket, key: "A".repeat(43) }, "Lạ")).rejects.toMatchObject(denied);
  await watch.accept(ticket, "Xem");
  await expect(other.accept(ticket, "Lạ")).rejects.toMatchObject(denied);
  const messages: string[] = [];
  const unsubscribe = lobby(c).watchChat(free, (event) => messages.push(event.text));
  await lobby(b).chat(free, "Xin chào");
  await waitFor("khách nhận chat", () => messages.includes("Xin chào"));
  expect((await lobby(c).history(free)).messages).toHaveLength(1);
  await expect(lobby(c).chat(free, "khách")).rejects.toMatchObject(denied);
  unsubscribe();
  await expect(watch.takeSeat(0)).rejects.toMatchObject(denied);
  await one.takeSeat(0);
  await two.takeSeat(1);
  await one.ready();
  await two.ready();
  const initial = await one.start(fresh.lastMatch);
  const first = initial.lastMatch;
  expect(initial.mode).toBe(RoomMode.CASUAL);
  expect(initial.personalState.at(-1)).toBe(21);
  expect((await two.view()).personalState.at(-1)).toBe(22);
  expect((await watch.view()).personalState).toHaveLength(0);
  expect(initial.current?.players).toEqual([21n, 22n]);
  await expect(one.kick(22n, first)).rejects.toMatchObject({ code: ErrorCode.PHASE_CLOSED });
  await one.schedule(22n, first);
  await expect(watch.propose(first, "STOP")).rejects.toMatchObject(denied);
  const stop = (await one.propose(first, "STOP")).vote;
  if (!stop) throw new Error("Thiếu phiếu");
  await expect(watch.vote(first, stop.voteId, true)).rejects.toMatchObject(denied);
  expect((await two.vote(first, stop.voteId, false)).vote).toBeUndefined();
  const key = actionId();
  const command = () => one.play(first, 0n, key, 1, Uint8Array.of(2));
  const receipt = (await command()).receipt;
  expect(receipt?.version).toBe(1n);
  expect((await command()).receipt).toEqual(receipt);
  expect((await watch.view()).current?.publicState.at(-1)).toBe(2);
  const restart = (await two.propose(first, "RESTART")).vote;
  if (!restart) throw new Error("Thiếu phiếu");
  const second = await one.vote(first, restart.voteId, true);
  expect(second.current?.version).toBe(0n);
  expect(second.current?.publicState.at(-1)).toBe(0);
  expect(second.lastMatch).toBe(first + 1n);
  await expect(one.play(first, 0n, actionId(), 1, Uint8Array.of(3))).rejects.toMatchObject(denied);
  expect(second.members.find((m) => m.userId === 22n)?.removeAfter).toBe(true);
  const end = (await one.propose(second.lastMatch, "STOP")).vote;
  if (!end) throw new Error("Thiếu phiếu");
  const result = await two.vote(second.lastMatch, end.voteId, true);
  expect(result.current).toBeUndefined();
  await waitFor("rời phòng đúng lịch", () => !b.joinedRooms.includes(free));
  await expect(two.view()).rejects.toMatchObject(denied);
  expect((await watch.history()).history).toHaveLength(0);
  expect((await one.history()).history.map((row) => row.stage)).toEqual(["STOPPED", "RESTARTED"]);
  await one.leave();
  expect((await watch.view()).host).toBe(23n);
  await watch.leave();
});

it("hết hạn cả chủ, đổi chủ đúng một lần và mở nhóm mới khi hết người", async () => {
  const one = new HostedRoom(a, free),
    two = new HostedRoom(b, free),
    watch = new HostedRoom(c, free);
  const opened = await one.create("Một");
  expect(opened.current).toBeUndefined();
  expect((await lobby(a).history(free)).messages).toHaveLength(0);
  expect((await one.history()).history.every((row) => row.players.includes(21n))).toBe(true);
  await two.enter("Hai");
  await watch.enter("Xem", RoomRole.OBSERVER);
  const reasons: string[] = [];
  const off = a.on("roomRemoved", (e) => {
    if (e.room === free && e.membershipId === opened.membershipId) reasons.push(e.reason);
  });
  await h.idle(free, 21);
  await waitFor("hết hạn chủ qua cổng", () => reasons.length === 1);
  off();
  expect(reasons).toEqual(["IDLE"]);
  expect(a.joinedRooms).not.toContain(free);
  await expect(one.invite()).rejects.toMatchObject(denied);
  const next = await watch.view();
  expect([22n, 23n]).toContain(next.host);
  expect((await two.view()).host).toBe(next.host);
  expect(next.members).toHaveLength(2);
  await h.idle(free, 22);
  await waitFor("hết hạn người chơi", () => !b.joinedRooms.includes(free));
  expect((await watch.view()).host).toBe(23n);
  await h.idle(free, 23);
  await waitFor("hết hạn khách", () => !c.joinedRooms.includes(free));
  const reset = await one.create("Mới");
  expect(reset.membershipId).not.toBe(opened.membershipId);
  expect(reset.members).toHaveLength(1);
  await one.leave();
});

it("phiên khách chỉ có quyền ở phòng chơi vui, xác nhận còn theo dõi mới gia hạn", async () => {
  const guest = makeClient(h, 0, [h.url("B")], { getToken: () => h.token(1n << 62n) }).conn;
  guest.start();
  try {
    await guest.whenReady();
    expect(await guest.getBalances()).toEqual([]);
    await expect(guest.request(WalletOp.BALANCES_GET)).rejects.toMatchObject(denied);
    await expect(guest.request(SystemOp.TABLE, new Uint8Array(), { room: free + 200n })).rejects.toMatchObject(denied);
    await expect(new HostedRoom(guest, free + 200n).create("Khách")).rejects.toMatchObject(denied);
    await expect(guest.joinRoom(free - 100n)).rejects.toMatchObject(denied);
    const one = new HostedRoom(a, free),
      watch = new HostedRoom(guest, free);
    await one.create("Một");
    const status = await watch.enter("Theo dõi", RoomRole.OBSERVER);
    const before = status.members.find((m) => m.role === RoomRole.OBSERVER)?.idleDeadlineMs ?? 0n;
    expect(before).toBeGreaterThan(0n);
    const after = (await watch.stay()).members.find((m) => m.role === RoomRole.OBSERVER)?.idleDeadlineMs;
    expect(after).toBeGreaterThan(before);
    await one.kick(1n << 62n, status.lastMatch);
    await waitFor("chủ mời khách ra", () => !guest.joinedRooms.includes(free));
    await expect(watch.enter("Vào lại")).rejects.toMatchObject(denied);
    await one.leave();
  } finally {
    guest.stop();
  }
});

it("bàn có tiền chỉ chơi lại sau khi ví chốt lượt cũ, dừng trả đủ tiền không thu phí", async () => {
  const table = free + 200n;
  const one = new HostedRoom(a, table),
    two = new HostedRoom(b, table);
  const x = new TableKit(a, table),
    y = new TableKit(b, table);
  expect((await one.create("Chủ")).wallet).toBe(true);
  await two.enter("Bạn");
  const terms = await x.view();
  const left = actionId(),
    right = actionId();
  await x.seats.reserve(0, left);
  await y.seats.reserve(1, right);
  await x.buyIn(actionId(), left, terms);
  await y.buyIn(actionId(), right, terms);
  await expect.poll(async () => (await x.view()).phase, { timeout: 12000 }).toBe(TablePhase.PLAYING);
  const first = (await one.view()).lastMatch;
  const previous = await x.view();
  await x.pick(actionId(), previous, 2);
  const proposal = (await one.propose(first, "RESTART")).vote;
  if (!proposal) throw new Error("Thiếu phiếu");
  await two.vote(first, proposal.voteId, true);
  await expect.poll(async () => (await one.view()).lastMatch, { timeout: 12000 }).toBe(first + 1n);
  expect((await h.tableLedger()).fees).toBe(0);
  await expect(x.pick(actionId(), previous, 2)).rejects.toThrow();
  const end = (await two.propose(first + 1n, "STOP")).vote;
  if (!end) throw new Error("Thiếu phiếu");
  await one.vote(first + 1n, end.voteId, true);
  for (const peer of [x, y]) {
    await expect.poll(async () => (await peer.view()).phase, { timeout: 12000 }).toBe(TablePhase.CLOSED);
    expect((await peer.view()).returned).toBe(20n);
  }
  expect(await h.tableLedger()).toEqual({ hands: 2, fees: 0, discrepancies: 0, pending: 0, imbalances: 0, escrow: 0 });
  for (const client of [a, b])
    expect((await client.refreshBalances()).find((v) => v.currency === Currency.VIN)?.amount).toBe(1000n);
  await two.leave();
  await one.leave();
});

it("khóa chế độ theo trận, chỉ ghi điểm một lần khi kết thúc tự nhiên", async () => {
  await h.startSeason();
  const one = new HostedRoom(a, free),
    two = new HostedRoom(b, free);
  await expect(one.create("Riêng", true)).rejects.toMatchObject(denied);
  const opened = await one.create("Một");
  expect(opened).toMatchObject({ mode: RoomMode.RANKED, season: "S1", wallet: false });
  await expect(one.invite(22n)).rejects.toMatchObject(denied);
  await two.enter("Hai");
  await one.takeSeat(0);
  await two.takeSeat(1);
  await one.ready();
  await two.ready();
  const first = (await one.start(opened.lastMatch)).lastMatch;
  const restart = (await one.propose(first, "RESTART")).vote;
  if (!restart) throw new Error("Thiếu phiếu");
  const active = await two.vote(first, restart.voteId, true);
  expect((await one.standings()).standings).toHaveLength(0);
  const id = actionId();
  const finish = () => one.play(active.lastMatch, 0n, id, 1, Uint8Array.of(127));
  const ended = await finish();
  expect(ended.current).toBeUndefined();
  expect((await finish()).receipt).toEqual(ended.receipt);
  expect((await one.standings()).standings.map((s) => [s.userId, s.points, s.played])).toEqual([
    [21n, 127n, 1n],
    [22n, 127n, 1n],
  ]);
  const history = (await one.history()).history;
  expect(history[0]).toMatchObject({ mode: RoomMode.RANKED, stage: "FINISHED", season: "S1" });
  expect(history[0]?.scores).toHaveLength(2);
  expect(history[1]?.scores).toHaveLength(0);
  for (const old of history.slice(2)) expect(old.mode).toBe(RoomMode.CASUAL);
  await two.leave();
  await one.leave();
});

it("32 thành viên qua hai cổng, hai thiết bị chung chủ và hết hạn hàng loạt", async () => {
  const owner = new HostedRoom(a, free);
  const peers = Array.from({ length: 32 }, (_, index) => {
    const user = index === 0 ? 21 : 100 + index;
    const connection = makeClient(h, user, [h.url(index % 2 ? "A" : "B")], { autoSyncBalances: false }).conn;
    const room = new HostedRoom(connection, free);
    return { connection, user, room };
  });
  try {
    const fresh = await owner.create("Chủ");
    for (let offset = 0; offset < peers.length; offset += 8) {
      await Promise.all(
        peers.slice(offset, offset + 8).map(async ({ connection, user, room }) => {
          connection.start();
          await connection.whenReady();
          const entered = await room.enter(`Người ${user}`);
          if (user === 21) expect(entered.membershipId).toBe(fresh.membershipId);
        }),
      );
    }
    expect((await owner.view()).members).toHaveLength(32);
    const removed = peers.slice(0, 16);
    const kept = peers.slice(16);
    await Promise.all(removed.map(({ user }) => h.idle(free, user)));
    await waitFor(
      "cả hai thiết bị đều mất quyền",
      () => !a.joinedRooms.includes(free) && removed.every((p) => !p.connection.joinedRooms.includes(free)),
    );
    const states = await Promise.all(kept.map(({ room }) => room.view()));
    const hosts = new Set(states.map((v) => v.host));
    expect(hosts.size).toBe(1);
    const [host] = hosts;
    expect(kept.map(({ user }) => BigInt(user))).toContain(host);
    for (const view of states) expect(view.members).toHaveLength(16);
    await Promise.all(kept.map((p) => p.room.leave()));
    expect((await owner.create("Nhóm kế")).host).toBe(21n);
    await owner.leave();
  } finally {
    for (const peer of peers) peer.connection.stop();
  }
});
