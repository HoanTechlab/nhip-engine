import { HostedRoom } from "@bzn/net";
import { ErrorCode, RoomRole, SystemOp } from "@bzn/protocol";
import { expect, it, vi } from "vitest";
import { Harness, makeClient } from "../../net/test-integration/support/harness.js";
import { boardOf, handOf, Phase } from "../src/game.js";

it("ba ghế, một khán giả, hai thiết bị của một người và hai cổng cùng thấy đúng một ván", async () => {
  const h = await Harness.start("round", 5, 0, 1, 1, 0, 3);
  try {
    const times: number[] = [];
    for (const number of [6100n, 6101n, 6102n]) {
      function device(id: number, gateway: "A" | "B") {
        const { conn } = makeClient(h, id, [h.url(gateway)], { autoSyncBalances: false });
        const requests = vi.spyOn(conn, "requestMessage");
        conn.start();
        return { conn, requests, room: new HostedRoom(conn, number) };
      }
      const owner = device(21, "A"),
        two = device(22, "B"),
        three = device(23, "A"),
        observer = device(24, "B"),
        twin = device(22, "A");
      const devices = [owner, two, three, observer, twin];
      try {
        await Promise.all(devices.map((d) => d.conn.whenReady()));
        const begin = performance.now();
        const first = await owner.room.create("An");
        expect(first.profile).toMatchObject({ moduleId: "spy", minimumPlayers: 3, hostStartSeconds: 45 });
        expect(first.profile?.rulesVersion).toBeGreaterThanOrEqual(5);
        await owner.room.takeSeat(0);
        await two.room.enter("Bích");
        await two.room.takeSeat(1);
        const waiting = await two.room.ready();
        expect(waiting.startDeadlineMs).toBe(0n);
        await three.room.enter("Chi");
        await three.room.takeSeat(2);
        const opened = await three.room.ready();
        const watch = await observer.room.enter("Dung", RoomRole.OBSERVER);
        const copy = await twin.room.enter("Bích");
        expect(copy.membershipId).toBe(waiting.membershipId);
        expect(copy.members).toHaveLength(4);
        expect(copy.members.filter((m) => m.seated)).toHaveLength(3);
        expect(copy.startDeadlineMs).toBe(opened.startDeadlineMs);
        expect(watch.startDeadlineMs).toBe(opened.startDeadlineMs);
        expect(Number(opened.startDeadlineMs) - owner.conn.serverNow()).toBeGreaterThan(40000);
        const started = await owner.room.start(first.lastMatch);
        const elapsed = performance.now() - begin;
        times.push(elapsed);
        const requests = devices.reduce(
          (sum, d) => sum + d.requests.mock.calls.filter(([op]) => op === SystemOp.ROOM_CONTROL).length,
          0,
        );
        console.log("SG_OPEN", JSON.stringify({ ms: Number(elapsed.toFixed(2)), requests }));
        expect(started.wallet).toBe(false);
        expect(started.current?.players).toEqual([21n, 22n, 23n]);
        const match = started.current;
        if (!match) throw new Error("Thiếu ván");
        expect(boardOf(match)).toMatchObject({ phase: Phase.CLUE, round: 1 });
        const [a, b, c, s, t] = await Promise.all([
          owner.room.view(),
          two.room.view(),
          three.room.view(),
          observer.room.view(),
          twin.room.view(),
        ]);
        for (const view of [a, b, c, s, t]) {
          expect(view.profile).toEqual(first.profile);
          expect(view.profile?.rulesVersion).toBe(match.rulesVersion);
          expect(view.current?.publicState).toEqual(match.publicState);
          expect(view.current?.turnDeadlineMs).toBe(match.turnDeadlineMs);
        }
        expect(handOf(t)).toEqual(handOf(b));
        expect(handOf(b)?.word).toBeTruthy();
        expect(handOf(s)).toBeUndefined();
        expect(new Set([a, b, c].map((v) => handOf(v)?.word)).size).toBe(2);
        await expect(observer.room.takeSeat(3)).rejects.toMatchObject({ code: ErrorCode.PERMISSION_DENIED });
      } finally {
        for (const d of devices) d.conn.stop();
      }
    }
    console.log("SG_OPEN_MEDIAN_MS", times.sort((a, b) => a - b)[1]?.toFixed(2));
  } finally {
    await h.stop();
  }
}, 300000);
