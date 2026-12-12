import { ErrorCode } from "@bzn/protocol";
import { expect, it } from "vitest";
import { type Connection, StateRoom } from "../src/index.js";
import { actionId, client, forward, moveRoom, registerPlayer, sql, until } from "./support/two-cells.js";

const room = 6n;

function read(bytes: Uint8Array, offset = 0) {
  return new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength).getBigInt64(offset);
}

it.runIf(process.env.BZN_ENGINE_MODULES === "1")(
  "phòng trạng thái giữ biên nhận riêng và không phát sinh lệnh ví khi chuyển cụm",
  async () => {
    const cleanup: (() => void)[] = [];
    const connections: Connection[] = [];
    try {
      const [idA, idB, gatewayA, gatewayB] = await Promise.all([
        forward("a", "identity", 18081, cleanup),
        forward("b", "identity", 18081, cleanup),
        forward("a", "gateway", 18082, cleanup),
        forward("b", "gateway", 18082, cleanup),
      ]);
      await moveRoom(room, "a");
      const sender = await registerPlayer(idA, idB);
      const viewer = await registerPlayer(idA, idB);
      const a = client([`ws://127.0.0.1:${gatewayA}/ws`], () => sender.token);
      const b = client([`ws://127.0.0.1:${gatewayB}/ws`], () => viewer.token);
      connections.push(a, b);
      a.start();
      b.start();
      await Promise.all([a.whenReady(), b.whenReady()]);
      const left = new StateRoom(a, room);
      const right = new StateRoom(b, room);
      const step = Uint8Array.of(3);
      await expect(left.command(actionId(), 0n, 1, step)).rejects.toMatchObject({ code: ErrorCode.PERMISSION_DENIED });
      const seen: { version: bigint; state: Uint8Array }[] = [];
      cleanup.push(right.watch(({ version, state }) => seen.push({ version, state })));
      const [initial, other, balances] = await Promise.all([left.join(), right.join(), a.getBalances()]);
      expect(initial).toEqual(other);
      expect(initial.state).toHaveLength(8);
      const base = read(initial.state);
      const first = actionId();
      const receipt = await left.command(first, initial.version, 1, step);
      expect(receipt.payload).toHaveLength(16);
      expect(read(receipt.payload)).toBe(BigInt(sender.user));
      expect(read(receipt.payload, 8)).toBe(base + 3n);
      const published = await until(
        "nhận trạng thái công khai ở cụm B",
        async () => seen.find((s) => s.version === receipt.version),
        (s) => s !== undefined,
      );
      expect(published?.state).toHaveLength(8);
      expect(read(published?.state ?? new Uint8Array())).toBe(base + 3n);
      await moveRoom(room, "b");
      expect(await left.command(first, initial.version, 1, step)).toEqual(receipt);
      await expect(right.command(first, initial.version, 1, step)).rejects.toMatchObject({
        code: ErrorCode.DUPLICATE_ACTION_MISMATCH,
      });
      await expect(left.command(first, initial.version, 1, Uint8Array.of(2))).rejects.toMatchObject({
        code: ErrorCode.DUPLICATE_ACTION_MISMATCH,
      });
      await expect(right.command(actionId(), initial.version, 1, step)).rejects.toMatchObject({
        code: ErrorCode.STALE_STATE,
      });
      await expect(right.command(actionId(), receipt.version, 2, step)).rejects.toMatchObject({
        code: ErrorCode.INVALID_ARGUMENT,
      });
      const second = actionId();
      const next = await right.command(second, receipt.version, 1, step);
      expect(read(next.payload)).toBe(BigInt(viewer.user));
      expect(read(next.payload, 8)).toBe(base + 6n);
      expect(await left.command(first, initial.version, 1, step)).toEqual(receipt);
      const latest = await left.state();
      expect(latest.version).toBe(next.version);
      expect(read(latest.state)).toBe(base + 6n);
      expect(seen.filter((s) => s.version === receipt.version)).toHaveLength(1);
      expect(await a.getBalances()).toEqual(balances);
      expect(
        await sql(
          "journal",
          `SELECT count(*) FROM room_journal WHERE room_id=${room} AND kind=15 AND seq>${initial.version}`,
        ),
      ).toBe("2");
      expect(
        await sql("ledger", `SELECT count(*) FROM action_registry WHERE action_id IN ('${first}', '${second}')`),
      ).toBe("0");
    } finally {
      for (const connection of connections) connection.stop();
      for (const stop of cleanup) stop();
      await moveRoom(room, "a");
    }
  },
);
