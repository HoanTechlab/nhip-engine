import { createActionId, HostedRoom } from "@bzn/net";
import { ErrorCode, RoomRole, SystemOp } from "@bzn/protocol";
import { expect, it, vi } from "vitest";
import { Harness, makeClient } from "../../net/test-integration/support/harness.js";
import { boardOf, handOf, Phase, SPY_RULES_VERSION } from "../src/game.js";

it("đối chứng hai cách cấp ghế · ba ghế, một khán giả, hai thiết bị của một người và hai cổng cùng thấy đúng một ván", async () => {
  // Xen kẽ AB / BA trên cùng cụm. Không loại lượt đầu và không chọn lần chạy nhanh nhất.
  const modes = Array.from({ length: 6 }, () => [false, true, true, false]).flat();
  const h = await Harness.start("round", 5, 0, 1, 1, 0, modes.length);
  try {
    const legacy: number[] = [],
      combined: number[] = [];
    for (const [index, atomic] of modes.entries()) {
      const number = 6100n + BigInt(index);
      const times = atomic ? combined : legacy;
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
        async function enter(d: ReturnType<typeof device>, nickname: string, seat?: number, role = RoomRole.PLAYER) {
          if (atomic) {
            const opened = await HostedRoom.open(d.conn, {
              requestId: createActionId(d.conn.serverNow()),
              moduleId: "spy",
              rulesVersion: SPY_RULES_VERSION,
              firstRoom: number,
              roomCount: 1,
              roomId: d === owner ? 0n : number,
              nickname,
              role,
            });
            expect(opened.room.roomId).toBe(number);
            return opened.snapshot;
          }
          const view = d === owner ? await d.room.create(nickname) : await d.room.enter(nickname, role);
          return seat === undefined ? view : d.room.takeSeat(seat);
        }
        const first = await enter(owner, "An", 0);
        expect(first.profile).toMatchObject({
          moduleId: "spy",
          minimumPlayers: 3,
          hostStartSeconds: 45,
          rulesVersion: SPY_RULES_VERSION,
        });
        await enter(two, "Bích", 1);
        const waiting = await two.room.ready();
        expect(waiting.startDeadlineMs).toBe(0n);
        await enter(three, "Chi", 2);
        const opened = await three.room.ready();
        const watch = await enter(observer, "Dung", undefined, RoomRole.OBSERVER);
        const copy = await enter(twin, "Bích");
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
        expect(requests).toBe(atomic ? 13 : 16);
        console.log("SG_OPEN", JSON.stringify({ atomic, ms: Number(elapsed.toFixed(2)), requests }));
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
    for (const [atomic, times] of [
      [false, legacy],
      [true, combined],
    ] as const) {
      const sorted = times.toSorted((a, b) => a - b);
      const mid = sorted.length / 2;
      const a = sorted[mid - 1],
        b = sorted[mid];
      if (a === undefined || b === undefined) throw new Error("Thiếu cặp đối chứng");
      console.log("SG_OPEN_MEDIAN_MS", atomic, ((a + b) / 2).toFixed(2));
    }
  } finally {
    await h.stop();
  }
}, 300000);
