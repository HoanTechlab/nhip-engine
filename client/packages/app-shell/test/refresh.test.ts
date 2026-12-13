import { Lobby } from "@bzn/net";
import { Currency } from "@bzn/protocol";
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
