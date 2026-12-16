import { HostedRoom } from "@bzn/net";
import { ErrorCode, RoomRole } from "@bzn/protocol";
import { afterAll, beforeAll, expect, it } from "vitest";
import { Harness, makeClient } from "../../net/test-integration/support/harness.js";
import { boardOf, handOf, move, Outcome, Phase } from "../src/game.js";

let h: Harness;
beforeAll(async () => {
  h = await Harness.start("round", 5, 0, 1, 1, 0, 2);
});
afterAll(async () => {
  await h?.stop();
});

it("hai cổng, bốn ghế, khán giả, phiếu đồng thời, kết quả và phát lại", async () => {
  const ids = [21n, 22n, 23n, 24n, 25n];
  const players = ids.map((id) => {
    const { conn } = makeClient(h, Number(id), [h.url(id % 2n ? "A" : "B")], { wallet: false });
    conn.start();
    return { id, conn, room: new HostedRoom(conn, 6100n) };
  });
  const find = (id: bigint) => {
    const player = players.find((p) => p.id === id);
    if (!player) throw new Error("Thiếu người chơi");
    return player;
  };
  const host = find(21n).room;
  const viewer = find(25n);
  try {
    await Promise.all(players.map((p) => p.conn.whenReady()));
    const opening = await host.create("Lan");
    for (const { room, id } of players.slice(0, 4)) {
      if (id !== 21n) await room.enter(`Bạn ${id}`);
      await room.takeSeat(Number(id - 21n));
      await room.ready();
      if (id === 23n)
        await expect(host.start(opening.lastMatch)).rejects.toMatchObject({ code: ErrorCode.INVALID_ARGUMENT });
    }
    await viewer.room.enter("Xem", RoomRole.OBSERVER);
    let view = await host.start(opening.lastMatch);
    if (!view.current) throw new Error("Thiếu ván");
    expect(view.current.moduleId).toBe("spy");
    expect(view.wallet).toBe(false);
    const hands = new Map<bigint, string>();
    for (const { room, id } of players.slice(0, 4)) {
      const word = handOf(await room.view())?.word;
      if (!word) throw new Error("Thiếu từ");
      hands.set(id, word);
    }
    expect(new Set(hands.values()).size).toBe(2);
    const spy = Array.from(hands).find(
      ([_, word]) => Array.from(hands.values()).filter((w) => w === word).length === 1,
    )?.[0];
    if (!spy) throw new Error("Thiếu gián điệp");
    expect(handOf(await viewer.room.view())).toBeUndefined();
    await expect(move(viewer.room, viewer.conn, view.current, { pass: true })).rejects.toMatchObject({
      code: ErrorCode.PERMISSION_DENIED,
    });
    for (let i = 0; i < 4; i++) {
      const match = view.current;
      if (!match) throw new Error("Không còn ván");
      const p = find(match.turnPlayer);
      expect(boardOf(match).reveal).toBeUndefined();
      view = await move(p.room, p.conn, match, { clue: `Điều tôi nghĩ đến ${i}` });
    }
    const ballot = view.current;
    if (!ballot) throw new Error("Thiếu lượt bầu");
    expect(boardOf(ballot).phase).toBe(Phase.VOTE);
    const other = players.find((p) => p.id !== spy);
    if (!other) throw new Error("Thiếu dân");
    const firstVote = await move(other.room, other.conn, ballot, { vote: spy });
    expect(handOf(firstVote)?.votedFor).toBe(spy);
    expect(handOf(await find(spy).room.view())?.votedFor).toBe(0n);
    const publicView = await viewer.room.view();
    if (!publicView.current) throw new Error("Khán giả không thấy diễn biến");
    expect(boardOf(publicView.current)).toMatchObject({ submitted: 1, tallies: [] });
    await expect(move(other.room, other.conn, ballot, { vote: spy })).rejects.toMatchObject({
      code: ErrorCode.STALE_STATE,
    });
    await Promise.all(
      players
        .slice(0, 4)
        .filter((p) => p !== other)
        .map((p) => move(p.room, p.conn, ballot, { vote: p.id === spy ? other.id : spy })),
    );
    const [result] = (await host.history()).history;
    if (!result) throw new Error("Thiếu kết quả");
    expect(result.stage).toBe("FINISHED");
    expect(boardOf(result).reveal).toMatchObject({ outcome: Outcome.CITIZENS, spies: [spy] });
    expect(result.scores.filter((s) => s.points === 1n)).toHaveLength(3);
    expect((await viewer.room.history()).history).toHaveLength(0);
    const frames = [];
    for await (const frame of host.frames(result.match)) frames.push(boardOf(frame));
    expect(frames.at(-1)?.reveal?.spies).toEqual([spy]);
    expect(frames.slice(0, -2).every((f) => !f.reveal)).toBe(true);
  } finally {
    for (const p of players) {
      await p.room.leave().catch(() => {});
      p.conn.stop();
    }
  }
});
