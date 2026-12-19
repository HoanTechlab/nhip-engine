import { Lobby } from "@bzn/net";
import { Currency, ErrorCode, RoomAvailability, type RoomChatEvent, RoomMode, SystemOp } from "@bzn/protocol";
import { afterEach, expect, it, vi } from "vitest";
import { GW_A, GW_B, makeRig, tick } from "../../net/test/support/rig.js";
import { AppShell } from "../src/index.js";

afterEach(() => {
  vi.restoreAllMocks();
  vi.useRealTimers();
});

it("tự sửa số dư nếu mất đúng sự kiện cuối và không có giao dịch tiếp", async () => {
  vi.useFakeTimers();
  const rig = makeRig();
  const list = vi.spyOn(Lobby.prototype, "list").mockResolvedValue({ onlinePlayers: 1, rooms: [] });
  rig.net.world.set(42n, Currency.VIN, 100, false);
  const shell = new AppShell(
    {
      gatewayUrls: [GW_A, GW_B],
      games: [],
      version: 1,
      expiresAtMs: Date.now() + 60000,
    },
    {
      getToken: async () => "jwt:42",
      environment: "test",
      clientVersion: "it",
      platform: "vitest",
      storage: rig.storage,
      socketFactory: rig.net.socketFactory,
    },
  );
  const start = shell.start();
  await tick();
  await start;
  expect(shell.balances.current(Currency.VIN)?.amount).toBe(100n);
  rig.net.world.set(42n, Currency.VIN, 81, false);
  await tick(14999);
  expect(shell.balances.current(Currency.VIN)?.amount).toBe(100n);
  await tick(5);
  expect(shell.balances.current(Currency.VIN)?.amount).toBe(81n);
  shell.close();
  const calls = list.mock.calls.length;
  await tick(30_000);
  expect(list).toHaveBeenCalledTimes(calls);
  expect(shell.balances.current(Currency.VIN)).toBeUndefined();
  expect(shell.session.userId.get()).toBeUndefined();
  expect(shell.directory.get()).toBeUndefined();
  await expect(shell.start()).rejects.toThrow();
});

it("chuyển cổng lúc phòng chưa đọc được ảnh, giữ một đăng ký và bỏ khi bị từ chối", () => verifyRoomRecovery([], 0));

it("giữ đăng ký chat đến lần thử lại muộn và chỉ lấy lịch sử đúng một lần khi hồi phục", () =>
  // Lần lỗi ở 3.875 ms hẹn lại sau 90% của 16 giây, tức ở 18.275 ms trên đồng hồ giả.
  verifyRoomRecovery([0.25, 0.25, 0.25, 0.25, 0.25, 0.9], 6_000));

it("hết hạn sau khi đổi cổng sẽ đóng phòng và bỏ đăng ký chat", () => verifyRoomRecovery([], 0, true));

async function verifyRoomRecovery(delays: number[], extraMs: number, idle = false) {
  vi.useFakeTimers();
  const rig = makeRig();
  const id = BigInt(7);
  const watch = vi.spyOn(Lobby.prototype, "watchChat").mockReturnValue(() => {});
  const history = vi.spyOn(Lobby.prototype, "history").mockImplementation(async (room) => ({
    $typeName: "bzn.client.v1alpha1.ChatHistory",
    moderator: false,
    muted: false,
    messages: room === id ? [message(1n)] : [],
  }));
  function message(messageId: bigint, removed = false): RoomChatEvent {
    return {
      $typeName: "bzn.client.v1alpha1.RoomChatEvent",
      roomId: id,
      userId: 42n,
      messageId,
      text: removed ? "" : String(messageId),
      removed,
    };
  }
  vi.spyOn(Lobby.prototype, "list").mockResolvedValue({
    onlinePlayers: 1,
    rooms: [
      {
        $typeName: "bzn.client.v1alpha1.LobbyRoom",
        roomId: id,
        jackpotId: 0n,
        feeCode: "",
        completedRounds: 0n,
        cancelledRounds: 0n,
        seatCapacity: 0,
        hosted: false,
        occupied: false,
        hostNickname: "",
        seatedPlayers: 0,
        inviteOnly: false,
        inMatch: false,
        season: "",
        teamCount: 0,
        replayDays: 0,
        mode: RoomMode.CASUAL,
        moduleId: "counter",
        gameId: BigInt(0),
        gameName: "Đếm",
        archetype: "state",
        rulesVersion: 1,
        availability: RoomAvailability.ONLINE,
        onlinePlayers: 0,
        notice: "",
      },
    ],
  });
  const shell = new AppShell(
    { gatewayUrls: [GW_A, GW_B], games: [{ name: "Đếm", id: "counter" }], version: 1, expiresAtMs: Date.now() + 60000 },
    {
      getToken: async () => "jwt:42",
      environment: "test",
      clientVersion: "it",
      platform: "vitest",
      storage: rig.storage,
      socketFactory: rig.net.socketFactory,
      random: () => delays.shift() ?? 0.5,
    },
  );
  const start = shell.start();
  await tick();
  await start;
  const [a, b] = await Promise.all([shell.enter(id), shell.enter(id)]);
  expect(a).toBe(b);
  const receive = watch.mock.calls.find(([room]) => room === id)?.[1];
  expect(receive).toBeDefined();
  receive?.(message(4n, true));
  receive?.(message(4n));
  expect(a.messages.get().some((m) => m.messageId === 4n)).toBe(false);
  receive?.(message(3n));
  receive?.(message(2n));
  receive?.(message(3n));
  expect(a.messages.get().map((m) => m.messageId)).toEqual([1n, 2n, 3n]);
  expect(rig.a.received.filter((r) => r.op === SystemOp.ROOM_JOIN)).toHaveLength(1);
  const off = vi.fn();
  a.subscribe(() => off);
  rig.b.unavailableRooms.set(id, SystemOp.ROOM_SNAPSHOT);
  rig.a.abort();
  await tick(5000);
  expect(a.active).toBe(true);
  expect(off).not.toHaveBeenCalled();
  expect(a.messages.get()).toEqual([]);
  rig.b.unavailableRooms.clear();
  await tick(8000);
  if (extraMs > 0) {
    expect(a.active).toBe(true);
    expect(off).not.toHaveBeenCalled();
    expect(a.messages.get()).toEqual([]);
    expect(history.mock.calls.filter(([room]) => room === id)).toHaveLength(1);
    await tick(extraMs);
  }
  expect(shell.rooms.get()).toEqual([a]);
  expect(a.messages.get()).toEqual([message(1n)]);
  expect(history.mock.calls.filter(([room]) => room === id)).toHaveLength(2);
  if (idle) {
    rig.b.removeMember(id, 42n, "IDLE");
    await tick();
  } else {
    rig.a.up = true;
    rig.a.failNext(SystemOp.ROOM_JOIN, { kind: "error", code: ErrorCode.PERMISSION_DENIED });
    rig.b.abort();
    await tick(5000);
  }
  expect(off).toHaveBeenCalledOnce();
  expect(shell.rooms.get()).toHaveLength(0);
  receive?.(message(5n));
  expect(a.messages.get()).toEqual([]);
  await expect(a.chat("test")).rejects.toThrow();
  shell.close();
}

it("chỉ hiện hũ của trò trong sảnh, xoá ảnh cũ và huỷ đăng ký khi đóng", async () => {
  vi.useFakeTimers();
  const rig = makeRig();
  const unwatch = vi.fn();
  const watch = vi.spyOn(Lobby.prototype, "watchJackpots").mockReturnValue(unwatch);
  vi.spyOn(Lobby.prototype, "list").mockResolvedValue({
    onlinePlayers: 1,
    rooms: [
      {
        $typeName: "bzn.client.v1alpha1.LobbyRoom",
        roomId: 45n,
        jackpotId: 7n,
        feeCode: "",
        completedRounds: 0n,
        cancelledRounds: 0n,
        seatCapacity: 0,
        hosted: false,
        occupied: false,
        hostNickname: "",
        seatedPlayers: 0,
        inviteOnly: false,
        inMatch: false,
        season: "",
        teamCount: 0,
        replayDays: 0,
        mode: RoomMode.WALLET,
        moduleId: "quick",
        gameId: 7n,
        gameName: "Lượt",
        archetype: "instant",
        rulesVersion: 1,
        availability: RoomAvailability.ONLINE,
        onlinePlayers: 0,
        notice: "",
      },
    ],
  });
  const shell = new AppShell(
    { gatewayUrls: [GW_A], games: [{ name: "Lượt", id: "quick" }], version: 1, expiresAtMs: Date.now() + 60000 },
    {
      getToken: async () => "jwt:42",
      environment: "test",
      clientVersion: "it",
      platform: "vitest",
      storage: rig.storage,
      socketFactory: rig.net.socketFactory,
    },
  );
  const start = shell.start();
  await tick();
  await start;
  const publish = () =>
    watch.mock.calls[0]?.[0]({
      $typeName: "bzn.client.v1alpha1.JackpotSnapshot",
      serverTimeMs: BigInt(Math.floor(shell.serverNow())),
      pots: [7n, 8n].map((gameId) => ({
        $typeName: "bzn.client.v1alpha1.JackpotBalance",
        gameId,
        jackpotId: gameId + 33n,
        stake: 10n,
        currency: Currency.VIN,
        amount: 500n,
        epoch: 1n,
        version: 3n,
      })),
    });
  publish();
  expect(shell.jackpots.get().map((p) => p.jackpotId)).toEqual([40n]);
  await tick(2500);
  publish();
  await tick(2000);
  expect(shell.jackpots.get()).toHaveLength(1);
  await tick(2010);
  expect(shell.jackpots.get()).toEqual([]);
  publish();
  rig.a.dropConnections();
  await tick();
  expect(shell.jackpots.get()).toEqual([]);
  shell.close();
  expect(unwatch).toHaveBeenCalledOnce();
});

it("thay danh mục và quay về nhãn cũ không thay số dư hoặc phiên bản", async () => {
  vi.useFakeTimers();
  const rig = makeRig();
  const base = { rooms: [], onlinePlayers: 1 };
  const list = vi.spyOn(Lobby.prototype, "list").mockResolvedValue(base);
  rig.net.world.set(42n, Currency.VIN, 990, false);
  rig.net.world.set(42n, Currency.XU, 80, false);
  const shell = new AppShell(
    { gatewayUrls: [GW_A, GW_B], games: [], version: 1, expiresAtMs: Date.now() + 60000 },
    {
      getToken: async () => "jwt:42",
      environment: "labels",
      clientVersion: "it",
      platform: "vitest",
      storage: rig.storage,
      socketFactory: rig.net.socketFactory,
    },
  );
  const opening = shell.start();
  await tick();
  await opening;
  const snapshot = () => [shell.balances.current(Currency.VIN), shell.balances.current(Currency.XU)];
  const before = snapshot();
  expect(before.map((v) => v?.amount)).toEqual([990n, 80n]);
  const currencies = [
    { currency: Currency.VIN, nameVi: "Vàng", nameEn: "Gold", symbol: "G", icon: "🪙" },
    { currency: Currency.XU, nameVi: "Ngọc", nameEn: "Gems", symbol: "N", icon: "💎" },
  ];
  list.mockResolvedValueOnce({ ...base, currencies });
  await shell.refresh();
  expect(shell.currencies.get()).toEqual(currencies);
  expect(snapshot()).toEqual(before);
  await shell.refresh();
  expect(shell.currencies.get()).toEqual([]);
  expect(snapshot()).toEqual(before);
  shell.close();
});
