import { writeFile } from "node:fs/promises";
import { fromBinary } from "@bufbuild/protobuf";
import { Currency, RoundStateSchema } from "@bzn/protocol";
import { expect, it } from "vitest";
import type { Connection, ResyncedEvent } from "../src/index.js";
import {
  accessClaims,
  actionId,
  type Cell,
  client,
  command,
  forward,
  identityPost,
  registerPlayer,
  room,
  roomOwner,
  sql,
  transfer,
  until,
  walletOwners,
} from "./support/two-cells.js";

const evidence = new URL("../../../../local/two-cells/acceptance.json", import.meta.url);

it.runIf(process.env.BZN_TWO_CELL === "1")(
  "giữ nhất quán phiên, phòng và ví khi tắt cả ô sở hữu",
  async () => {
    const cleanup: (() => void)[] = [];
    const started: Connection[] = [];
    let stoppedCell: Cell | undefined;
    let scaled = false;
    try {
      await walletOwners(2);
      const owner = await until("phòng có chủ", roomOwner, (head) => head.node.startsWith("room-"));
      const sourceCell: Cell = owner.node.startsWith("room-a-") ? "a" : "b";
      const otherCell: Cell = sourceCell === "a" ? "b" : "a";
      const [idA, idB, gwA, gwB] = await Promise.all([
        forward("a", "identity", 18081, cleanup),
        forward("b", "identity", 18081, cleanup),
        forward("a", "gateway", 18082, cleanup),
        forward("b", "gateway", 18082, cleanup),
      ]);
      const login = await registerPlayer(idA, idB);
      const { user, refreshCookie } = login;
      let token = login.token;

      const url = (port: number) => `ws://127.0.0.1:${port}/ws`;
      const source = url(sourceCell === "a" ? gwA : gwB);
      const target = url(sourceCell === "a" ? gwB : gwA);
      const player = client([source, target], () => token);
      const peer = client([target], () => token);
      started.push(player, peer);
      const available = new Map<Connection, bigint>();
      const syncs: ResyncedEvent[] = [];
      player.on("resynced", (event) => syncs.push(event));
      for (const conn of started) {
        conn.on("balance", ({ balance }) => {
          if (balance.currency === Currency.VIN) available.set(conn, balance.amount);
        });
        conn.start();
      }
      await Promise.all(started.map((conn) => conn.whenReady()));
      expect(player.currentUrl).toBe(source);
      const snapshots = await Promise.all(started.map((conn) => conn.joinRoom(room)));
      for (const snapshot of snapshots) {
        expect(fromBinary(RoundStateSchema, snapshot.state)).toMatchObject({ round: 1n, betsOpen: true });
      }

      const first = actionId();
      const firstTransfer = await transfer(player, first, 120n);
      await until(
        "cả hai gateway nhận số dư 880",
        async () => available,
        (amounts) => amounts.get(player) === 880n && amounts.get(peer) === 880n,
      );
      scaled = true;
      await command("kube", "a", "scale", "deployment/wallet", "--replicas=2");
      const duringScale = actionId();
      const secondTransfer = await transfer(peer, duringScale, 20n);
      const three = await walletOwners(3);
      await command("kube", "a", "scale", "deployment/wallet", "--replicas=1");
      await walletOwners(2);
      scaled = false;
      expect(await transfer(peer, duringScale, 20n)).toBe(secondTransfer);

      const before = await roomOwner();
      expect(before).toEqual(owner);
      stoppedCell = sourceCell;
      const failedAt = performance.now();
      await command("kill", sourceCell);
      const pending = transfer(player, actionId(), 50n);
      const actionRecovery = pending.then((id) => ({ id, ms: performance.now() - failedAt }));
      const walletRecovery = walletOwners(1, otherCell).then(() => performance.now() - failedAt);
      const roomRecovery = until(
        "phòng chuyển chủ",
        roomOwner,
        (head) => head.epoch > before.epoch && head.node.startsWith(`room-${otherCell}-`),
      ).then((head) => ({ head, ms: performance.now() - failedAt }));
      const [walletMs, recovered, action] = await Promise.all([walletRecovery, roomRecovery, actionRecovery]);
      const thirdTransfer = action.id;
      expect(recovered.head.epoch).toBe(before.epoch + 1);
      expect(recovered.ms).toBeLessThan(10_000);
      expect(walletMs).toBeLessThan(10_000);
      expect(action.ms).toBeLessThan(15_000);
      expect(player.currentUrl).toBe(target);
      expect(player.joinedRooms).toEqual([room]);
      expect(syncs.at(-1)).toMatchObject({ reason: "gateway-switch", failedRooms: [] });
      expect(syncs.at(-1)?.snapshots.map((snapshot) => snapshot.roomId)).toEqual([room]);
      expect(await transfer(player, first, 120n)).toBe(firstTransfer);
      expect(new Set([firstTransfer, secondTransfer, thirdTransfer]).size).toBe(3);

      const idSurvivor = otherCell === "a" ? idA : idB;
      token = ((await (await identityPost(idSurvivor, "refresh", {}, refreshCookie)).json()) as { accessToken: string })
        .accessToken;
      expect(accessClaims(token).sub).toBe(user);

      await command("start", sourceCell);
      stoppedCell = undefined;
      const returned = await walletOwners(2, undefined, 45_000);
      expect(await roomOwner()).toEqual(recovered.head);
      const restoredPort = await forward(sourceCell, "gateway", 18082, cleanup);
      const restored = client([url(restoredPort)], () => token);
      started.push(restored);
      restored.start();
      await until(
        "gateway của ô vừa bật lại",
        async () => restored.state,
        (state) => state === "ready",
      );
      const snapshot = await peer.getBalances();
      expect(snapshot.find((balance) => balance.currency === Currency.VIN)?.amount).toBe(810n);
      expect(await player.getBalances()).toEqual(snapshot);
      expect(await restored.getBalances()).toEqual(snapshot);
      expect(
        await sql(
          "ledger",
          "SELECT count(*), sum(amount) FROM tx_registry WHERE state = 1 AND debit_account = bzn_wallet_account_id(1, " +
            user +
            ", 1)",
        ),
      ).toBe("3|190");
      expect(
        await sql(
          "journal",
          "SELECT count(*) FROM room_journal WHERE room_id = 1 AND kind = 2 AND substring(payload from 2 for 16) IN (uuid_send('" +
            firstTransfer +
            "'), uuid_send('" +
            secondTransfer +
            "'), uuid_send('" +
            thirdTransfer +
            "'))",
        ),
      ).toBe("3");
      await writeFile(
        evidence,
        `${JSON.stringify(
          {
            lost: sourceCell,
            walletMs: Math.round(walletMs),
            roomMs: Math.round(recovered.ms),
            actionMs: Math.round(action.ms),
            scaled: three.map((entry) => entry.partitions),
            returned: returned.map((entry) => entry.partitions),
            holds: 3,
            balance: 810,
          },
          null,
          2,
        )}\n`,
        { mode: 0o600 },
      );
    } finally {
      for (const conn of started) conn.stop();
      for (const stop of cleanup) stop();
      if (stoppedCell) await command("start", stoppedCell);
      if (scaled) await command("kube", "a", "scale", "deployment/wallet", "--replicas=1");
    }
  },
  180_000,
);
