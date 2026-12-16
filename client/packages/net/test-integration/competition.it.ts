import { ErrorCode, QueuePhase, RoomRole } from "@bzn/protocol";
import { afterAll, beforeAll, expect, it } from "vitest";
import { type Connection, HostedRoom, RankedQueue } from "../src/index.js";
import { Harness, makeClient, waitFor } from "./support/harness.js";
import { actionId } from "./support/two-cells.js";

let h: Harness;
let id: bigint;
let peers: Connection[] = [];
const denied = { code: ErrorCode.PERMISSION_DENIED };

beforeAll(async () => {
  h = await Harness.start("round", 6);
  await h.enableHosted();
  id = (await h.roundRoom()) + 100n;
  peers = [21, 22, 23, 24, 25].map(
    (id, i) => makeClient(h, id, [h.url(i === 1 || i === 2 ? "B" : "A")], { wallet: false }).conn,
  );
  for (const peer of peers) peer.start();
  await Promise.all(peers.map((p) => p.whenReady()));
});
afterAll(async () => {
  for (const peer of peers) peer.stop();
  await h?.stop();
});

it("đội khác và khán giả không đọc được, không nhận tin, không thu hồi được tin đội", async () => {
  await h.teams(true);
  const rooms = peers.map((p) => new HostedRoom(p, id));
  const [owner, enemy, mate, , viewer] = rooms;
  if (!owner || !enemy || !mate || !viewer) throw new Error("Thiếu người thử");
  const fresh = await owner.create("An");
  try {
    for (const [i, room] of rooms.entries()) {
      if (i) await room.enter(`Bạn ${i}`, i === 4 ? RoomRole.OBSERVER : RoomRole.PLAYER);
      if (i < 4) {
        await room.takeSeat(i);
        await room.ready();
      }
    }
    const opening = await owner.start(fresh.lastMatch);
    const match = opening.lastMatch;
    expect(opening.current?.teammates).toEqual([23n]);
    expect((await viewer.view()).current?.teammates).toEqual([]);
    const inbox = rooms.map(() => [] as string[]);
    const offs = rooms.map((room, i) => room.watchTeam(match, (event) => inbox[i]?.push(event.message?.text ?? "")));
    const item = (
      await owner.teamChat(match, "Đội xanh").catch((e) => {
        throw new Error("Gửi tin", { cause: e });
      })
    ).message;
    if (!item) throw new Error("Thiếu tin");
    await waitFor("phát qua hai cổng", () => inbox[2]?.length === 1);
    expect((await mate.teamHistory(match)).messages).toEqual([item]);
    expect((await enemy.teamHistory(match)).messages).toEqual([]);
    await expect(viewer.teamChat(match, "Thử")).rejects.toMatchObject(denied);
    await expect(viewer.teamHistory(match)).rejects.toMatchObject(denied);
    await expect(enemy.removeTeamMessage(match, item.messageId)).rejects.toMatchObject(denied);
    await owner.removeTeamMessage(match, item.messageId).catch((e) => {
      throw new Error("Thu hồi tin", { cause: e });
    });
    await waitFor("thu hồi", () => inbox[2]?.length === 2);
    expect((await mate.teamHistory(match)).messages).toEqual([]);
    expect(inbox).toEqual([["Đội xanh", ""], [], ["Đội xanh", ""], [], []]);
    for (const off of offs) off();
    await expect(viewer.replay(match)).rejects.toMatchObject(denied);
    await expect(owner.replay(match)).rejects.toMatchObject(denied);
    const token = actionId();
    const step = () => owner.play(match, 0n, token, 1, Uint8Array.of(1));
    await step();
    await step();
    await mate.play(match, 1n, actionId(), 1, Uint8Array.of(2));
    await enemy.play(match, 2n, actionId(), 1, Uint8Array.of(3));
    await owner.play(match, 3n, actionId(), 1, Uint8Array.of(121));
    await expect(mate.teamHistory(match)).rejects.toMatchObject(denied);
    await expect(viewer.replay(match)).rejects.toMatchObject(denied);
    await owner.leave();
    const output = [];
    for await (const frame of owner.frames(match)) output.push([frame.stage, frame.publicState.at(-1)]);
    expect(output).toEqual([
      ["PLAYING", 0],
      ["PLAYING", 1],
      ["PLAYING", 3],
      ["PLAYING", 6],
      ["PLAYING", 127],
      ["FINISHED", 127],
    ]);
    const seen: bigint[] = [];
    await owner.playback(
      match,
      (frame) => {
        seen.push(frame.index);
      },
      { fromFrame: 3n, speed: 16 },
    );
    expect(seen).toEqual([3n, 4n, 5n]);
    expect((await owner.replay(match, 3n)).scores).toHaveLength(4);
  } finally {
    for (const room of rooms) if (peers[rooms.indexOf(room)]?.joinedRooms.includes(id)) await room.leave();
  }
});

it("ghép chéo cổng theo mùa, hủy, chống xác nhận cũ, ghi Elo một lần khi kết thúc", async () => {
  await h.teams(false);
  await h.startSeason();
  if (!peers[0] || !peers[1]) throw new Error("Thiếu cặp thử");
  const first = new RankedQueue(peers[0], id),
    second = new RankedQueue(peers[1], id);
  const queued = await first.find("An");
  expect(queued).toMatchObject({ phase: QueuePhase.WAITING, rating: 1500, range: 100 });
  expect((await first.find("An")).ticketId).toBe(queued.ticketId);
  const offer = await second.find("Bình");
  expect(offer.phase).toBe(QueuePhase.OFFERED);
  await expect(first.accept(queued)).rejects.toMatchObject({ code: ErrorCode.STALE_STATE });
  expect((await second.cancel(offer)).phase).toBe(QueuePhase.CANCELLED);
  expect((await first.poll(queued)).phase).toBe(QueuePhase.CANCELLED);
  const next = await first.find("An");
  const b = await second.find("Bình");
  const a = await first.poll(next);
  expect(a.offerId).toBe(b.offerId);
  expect(a.offerId).not.toBe(offer.offerId);
  await expect(second.accept(offer)).rejects.toMatchObject({ code: ErrorCode.STALE_STATE });
  const both = await Promise.all([first.accept(a), second.accept(b)]);
  expect(both.map((t) => t.phase).sort()).toEqual([QueuePhase.CONFIRMED, QueuePhase.MATCHED].sort());
  const assigned = await second.accept(b);
  expect(assigned.phase).toBe(QueuePhase.MATCHED);
  const one = await first.join(a),
    two = await second.join(b);
  const initial = await one.view();
  const old = initial.lastMatch;
  const vote = (await one.propose(old, "RESTART")).vote;
  if (!vote) throw new Error("Thiếu phiếu");
  const current = await two.vote(old, vote.voteId, true);
  await expect(one.replay(old)).rejects.toMatchObject(denied);
  const match = current.lastMatch;
  expect((await first.poll(a)).match).toBe(match);
  await one.play(match, 0n, actionId(), 1, Uint8Array.of(1));
  const key = actionId();
  const finish = () => two.play(match, 1n, key, 1, Uint8Array.of(127));
  await finish();
  await finish();
  const ratings = await Promise.all([first.poll(a), second.poll(b)]);
  expect(ratings.map((t) => t.phase)).toEqual([QueuePhase.CLOSED, QueuePhase.CLOSED]);
  expect(ratings.map((t) => t.rating).sort()).toEqual([1484, 1516]);
  await one.leave();
  await two.leave();
  expect((await one.replay(match)).nextFrame).toBe(3n);
});
