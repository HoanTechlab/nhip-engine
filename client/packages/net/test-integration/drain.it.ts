import { Currency } from "@bzn/protocol";
import { BalanceStore, bindConnection } from "@bzn/state";
import { afterAll, beforeAll, describe, expect, it } from "vitest";
import { Harness, makeClient, waitFor } from "./support/harness.js";

let h: Harness;
beforeAll(async () => {
  h = await Harness.start();
}, 300_000);
afterAll(async () => {
  await h?.stop();
}, 120_000);

describe("rút êm trên gateway thật", () => {
  it("SERVER_DRAINING: client chuyển sang gateway B, đi thẳng AUTH + đồng bộ lại, số dư đúng", async () => {
    const user = 4206;
    await h.setBalance(user, "VIN", 500, false);
    const { conn } = makeClient(h, user, [h.url("A"), h.url("B")]);
    const balances = new BalanceStore();
    bindConnection(conn, { balances });
    const log: string[] = [];
    conn.on("draining", () => log.push("draining"));
    conn.on("resynced", (e) => log.push(`resynced:${e.reason}`));
    conn.start();
    await conn.whenReady();
    await conn.joinRoom(14);
    expect(conn.currentUrl).toBe(h.url("A"));
    await h.setBalance(user, "VIN", 600, false); // lỡ trong lúc rút êm
    await h.drainGateway("A");
    await waitFor(
      "sang B",
      () => conn.state === "ready" && conn.currentUrl === h.url("B") && !balances.needsSync.get(),
    );
    expect(log).toEqual(["resynced:connect", "draining", "resynced:gateway-switch"]);
    expect(balances.current(Currency.VIN)).toMatchObject({ amount: BigInt(600), version: BigInt(2) });
    conn.stop();
  });
});
