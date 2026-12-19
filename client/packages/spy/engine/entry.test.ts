import { createActionId, HostedRoom, type OpenRoomOptions } from "@bzn/net";
import { ErrorCode, RoomRole } from "@bzn/protocol";
import { expect, it, vi } from "vitest";
import { Harness, makeClient } from "../../net/test-integration/support/harness.js";
import { SPY_RULES_VERSION } from "../src/game.js";

it("cấp một nhóm và một ghế khi hai cổng gửi lặp, không tiêu vé hoặc tái nhập sau khi rời", async () => {
  const h = await Harness.start("round", 16, 0, 1, 1, 0, 3);
  const device = (user: number, gateway: "A" | "B") =>
    makeClient(h, user, [h.url(gateway)], { autoSyncBalances: false }).conn;
  const owner = device(21, "A"),
    twin = device(21, "B"),
    guest = device(22, "B"),
    third = device(23, "A");
  const others = Array.from({ length: 12 }, (_, i) => device(24 + i, i % 2 ? "A" : "B"));
  const all = [owner, twin, guest, third, ...others];
  try {
    for (const conn of all) conn.start();
    await Promise.all(all.map((c) => c.whenReady()));
    const options = (nickname: string, fields: Partial<OpenRoomOptions> = {}): OpenRoomOptions => ({
      nickname,
      requestId: createActionId(owner.serverNow()),
      moduleId: "spy",
      rulesVersion: SPY_RULES_VERSION,
      firstRoom: 6100n,
      roomCount: 3,
      ...fields,
    });
    const init = options("An", { inviteOnly: true });
    await expect(
      HostedRoom.open(owner, { ...init, requestId: createActionId(owner.serverNow() - 3900000) }),
    ).rejects.toMatchObject({ code: ErrorCode.ACTION_EXPIRED });
    await expect(HostedRoom.open(owner, { ...init, moduleId: "unknown" })).rejects.toMatchObject({
      code: ErrorCode.STALE_STATE,
    });
    const [a, b] = await Promise.all([HostedRoom.open(owner, init), HostedRoom.open(twin, init)]);
    expect(a.room.roomId).toBe(b.room.roomId);
    expect(a.snapshot.membershipId).toBe(b.snapshot.membershipId);
    expect(a.snapshot.members).toHaveLength(1);
    expect(a.snapshot.members[0]).toMatchObject({ seated: true, seat: 0, ready: true });
    await expect(HostedRoom.open(twin, { ...init, nickname: "Khác" })).rejects.toMatchObject({
      code: ErrorCode.DUPLICATE_ACTION_MISMATCH,
    });
    const ticket = await a.room.invite();
    const enter = options("Bình", { roomId: a.room.roomId, ticket });
    // Máy chủ đã ghi. Thiết bị mất kết nối trước khi đăng ký nhận tin.
    const lost = vi.spyOn(guest, "joinRoom").mockRejectedValueOnce(new Error("Mất kết nối"));
    await expect(HostedRoom.open(guest, enter)).rejects.toThrow("Mất kết nối");
    lost.mockRestore();
    expect((await a.room.view()).members).toHaveLength(2);
    const restored = await HostedRoom.open(guest, enter);
    expect(restored.snapshot.members.filter((m) => m.seated)).toHaveLength(2);
    await expect(HostedRoom.open(third, enter)).rejects.toMatchObject({ code: ErrorCode.PERMISSION_DENIED });
    await restored.room.leave();
    await expect(HostedRoom.open(guest, enter)).rejects.toMatchObject({ code: ErrorCode.STALE_STATE });
    await a.room.leave();
    const [other, another] = await Promise.all([
      HostedRoom.open(guest, options("Bình", { roomCount: 2 })),
      HostedRoom.open(third, options("Chi", { roomCount: 2 })),
    ]);
    expect(new Set([other.room.roomId, another.room.roomId])).toEqual(new Set([6100n, 6101n]));
    await expect(HostedRoom.open(twin, init)).rejects.toMatchObject({ code: ErrorCode.STALE_STATE });
    const roomId = other.room.roomId;
    const players = await Promise.all(
      others.slice(0, 10).map((c, i) => HostedRoom.open(c, options(`Bạn ${i}`, { roomId }))),
    );
    const last = others.slice(10);
    const tickets = await Promise.all(last.map(() => other.room.invite()));
    const attempts = last.map((c, i) => {
      const ticket = tickets[i];
      if (!ticket) throw new Error("Thiếu vé");
      return { c, o: options(`Ghế cuối ${i}`, { roomId, ticket }) };
    });
    const results = await Promise.allSettled(attempts.map(({ c, o }) => HostedRoom.open(c, o)));
    expect(results.filter((r) => r.status === "fulfilled")).toHaveLength(1);
    expect(results.find((r) => r.status === "rejected")).toMatchObject({ reason: { code: ErrorCode.STALE_STATE } });
    const full = await other.room.view();
    expect(full.members).toHaveLength(12);
    expect(new Set(full.members.map((m) => m.seat)).size).toBe(12);
    if (!players[0]) throw new Error("Thiếu người rời");
    await players[0].room.leave();
    const loser = attempts[results.findIndex((r) => r.status === "rejected")];
    if (!loser) throw new Error("Thiếu người chưa có ghế");
    expect((await HostedRoom.open(loser.c, loser.o)).snapshot.members.filter((m) => m.seated)).toHaveLength(12);
    const watching = await HostedRoom.open(owner, options("An", { roomId, role: RoomRole.OBSERVER }));
    expect(watching.snapshot.members.find((m) => m.userId === 21n)).toMatchObject({
      seated: false,
      role: RoomRole.OBSERVER,
    });
  } finally {
    for (const conn of all) conn.stop();
    await h.stop();
  }
}, 300000);
