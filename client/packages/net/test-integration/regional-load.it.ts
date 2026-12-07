import { writeFile } from "node:fs/promises";
import { setTimeout as delay } from "node:timers/promises";
import { Currency } from "@bzn/protocol";
import { expect, it } from "vitest";
import type { Connection } from "../src/index.js";
import {
  actionId,
  type Cell,
  client,
  command,
  forward,
  registerPlayer,
  room,
  sql,
  transfer,
  until,
} from "./support/two-cells.js";

const USERS = 32;
const ORDERS = 10;
const RATE = Number(process.env.BZN_REGION_RATE ?? "48");

function snapshotLatency(conn: Connection, expected: bigint) {
  return new Promise<number>((resolve, reject) => {
    const unsubscribe = conn.on("balance", ({ balance }) => {
      if (balance.currency === Currency.VIN && balance.amount === expected) {
        clearTimeout(timer);
        unsubscribe();
        resolve(performance.now());
      }
    });
    const timer = setTimeout(() => {
      unsubscribe();
      reject(new Error("Chưa cập nhật số dư trong cửa sổ đo"));
    }, 5_000);
  });
}

function p95(samples: number[]) {
  const ordered = samples.toSorted((a, b) => a - b);
  return Math.round((ordered[Math.ceil(samples.length * 0.95) - 1] ?? Number.POSITIVE_INFINITY) * 100) / 100;
}

async function writeEvidence(kind: string, result: object) {
  await writeFile(
    new URL(`../../../../local/two-cells/region-${kind}.json`, import.meta.url),
    JSON.stringify(result, null, 2),
    { mode: 0o600 },
  );
}

it.runIf(process.env.BZN_REGION_LOAD === "1")(
  "đo số dư trong và khác ô theo lịch gửi",
  async () => {
    const cleanup: (() => void)[] = [];
    const sockets: Connection[] = [];
    expect(Number.isSafeInteger(RATE) && RATE > 0).toBe(true);
    try {
      const [idA, idB, gwA, gwB] = await Promise.all([
        forward("a", "identity", 18081, cleanup),
        forward("b", "identity", 18081, cleanup),
        forward("a", "gateway", 18082, cleanup),
        forward("b", "gateway", 18082, cleanup),
      ]);
      const roomLayout = await until(
        "hai phòng tải có chủ còn lease",
        () =>
          sql(
            "journal",
            "SELECT p.room_id, p.active_cell FROM room_placement p JOIN room_head h USING (room_id) JOIN node_lease l ON l.node_id=h.owner_node AND l.cell=p.active_cell WHERE p.room_id IN (2,3) AND l.expires_at > clock_timestamp() ORDER BY p.room_id",
          ),
        (v) => /^2\|[ab]\n3\|[ab]$/.test(v),
      );
      const assignments = roomLayout.split("\n").map((row) => {
        const [id, cell] = row.split("|");
        return { roomId: BigInt(id ?? ""), cell: cell as Cell };
      });
      const ports = { a: gwA, b: gwB };
      const players = [];
      for (let i = 0; i < USERS; i++) {
        const { token, user } = await registerPlayer(idA, idB);
        const assignment = assignments[i % assignments.length];
        if (!assignment) throw new Error("Chưa có phòng cho người chơi thử");
        const { roomId, cell } = assignment;
        const local = ports[cell];
        const remote = ports[cell === "a" ? "b" : "a"];
        const connections = [local, local, remote].map((port) => client([`ws://127.0.0.1:${port}/ws`], () => token));
        const [player, sameCell, otherCell] = connections as [Connection, Connection, Connection];
        sockets.push(...connections);
        for (const conn of connections) conn.start();
        players.push({ user, roomId, player, sameCell, otherCell });
      }
      await until(
        "mọi phiên WebSocket sẵn sàng",
        async () => sockets.every((conn) => conn.state === "ready"),
        Boolean,
        20_000,
      );
      await Promise.all(players.map(({ player, roomId }) => player.joinRoom(roomId)));

      const start = performance.now() + 300;
      const measurements = await Promise.all(
        players.map(async ({ player, sameCell, otherCell, roomId }, index) => {
          const values: { local: number; cross: number; lateness: number; sent: number }[] = [];
          for (let i = 0; i < ORDERS; i++) {
            const scheduled = start + (1000 * (i * USERS + index)) / RATE;
            await delay(Math.max(0, scheduled - performance.now()));
            const amount = 1000n - BigInt(i + 1);
            const local = snapshotLatency(sameCell, amount);
            const cross = snapshotLatency(otherCell, amount);
            const sent = performance.now();
            const [, localAt, crossAt] = await Promise.all([transfer(player, actionId(), 1n, roomId), local, cross]);
            values.push({ local: localAt - sent, cross: crossAt - sent, lateness: sent - scheduled, sent });
          }
          return values;
        }),
      );
      const flat = measurements.flat();
      expect(flat).toHaveLength(USERS * ORDERS);
      const withinP95 = p95(flat.map((v) => v.local));
      const crossP95 = p95(flat.map((v) => v.cross));
      const ids = players.map(({ user }) => user);
      expect(ids.every((id) => /^\d+$/.test(id))).toBe(true);
      const actual = flat.map((v) => v.sent);
      const fixedRate = Math.round((1000 * (flat.length - 1)) / (Math.max(...actual) - Math.min(...actual)));
      const scheduleP95 = p95(flat.map((v) => v.lateness));
      const holds = await sql(
        "ledger",
        `SELECT count(*), sum(amount) FROM tx_registry WHERE state = 1 AND debit_account IN
        (SELECT account_id FROM account WHERE kind=1 AND currency=1 AND owner_ref::bigint IN (${ids.join(",")}))`,
      );
      expect(holds).toBe(`${flat.length}|${flat.length}`);
      for (const { sameCell, otherCell } of players) {
        const balance = await sameCell.getBalances();
        expect(balance.find((v) => v.currency === Currency.VIN)?.amount).toBe(1000n - BigInt(ORDERS));
        expect(await otherCell.getBalances()).toEqual(balance);
      }
      await writeEvidence("load", {
        rooms: assignments.map(({ roomId, cell }) => [Number(roomId), cell]),
        players: USERS,
        sockets: sockets.length,
        commands: flat.length,
        configuredPerSecond: RATE,
        sentPerSecond: fixedRate,
        p95ScheduleLagMs: scheduleP95,
        withinP95,
        crossP95,
      });
      expect(withinP95).toBeLessThan(200);
      expect(crossP95).toBeLessThan(300);
      expect(fixedRate).toBeGreaterThanOrEqual(RATE * 0.95);
      expect(scheduleP95).toBeLessThan(100);
    } finally {
      for (const conn of sockets) conn.stop();
      for (const stop of cleanup) stop();
    }
  },
  120_000,
);

it.runIf(Boolean(process.env.BZN_REGION_PREVIOUS_GATEWAY))(
  "gửi vé trong lúc gateway A cập nhật cuốn chiếu",
  async () => {
    const cleanup: (() => void)[] = [];
    const sockets: Connection[] = [];
    const current = await command(
      "kube",
      "a",
      "get",
      "deployment/gateway",
      "-o",
      "jsonpath={.spec.template.spec.containers[0].image}",
    );
    const previous = process.env.BZN_REGION_PREVIOUS_GATEWAY ?? "";
    expect(previous).not.toBe(current);
    const roll = async (image: string) => {
      await command("kube", "a", "set", "image", "deployment/gateway", `gateway=${image}`);
      await command("kube", "a", "rollout", "status", "deployment/gateway", "--timeout=55s");
    };
    try {
      await command("load-image", "a", previous);
      await roll(previous);
      const [idA, idB, oldPort, peerPort] = await Promise.all([
        forward("a", "identity", 18081, cleanup),
        forward("b", "identity", 18081, cleanup),
        forward("a", "gateway", 18082, cleanup),
        forward("b", "gateway", 18082, cleanup),
      ]);
      const { token, user } = await registerPlayer(idA, idB);
      const url = (port: number) => `ws://127.0.0.1:${port}/ws`;
      const player = client([url(oldPort), url(peerPort)], () => token);
      sockets.push(player);
      player.start();
      await until(
        "gateway phiên bản cũ sẵn sàng",
        async () => player.state,
        (state) => state === "ready",
      );
      await player.joinRoom(room);
      const first = actionId();
      const receipt = await transfer(player, first, 10n);
      const start = performance.now();
      const updating = roll(current);
      const traffic = (async () => {
        for (let i = 0; i < 28; i++) {
          await transfer(player, actionId(), 1n);
          await delay(120);
        }
      })();
      await Promise.all([updating, traffic]);
      expect(player.currentUrl).toBe(url(peerPort));
      expect(await transfer(player, first, 10n)).toBe(receipt);
      const port = await forward("a", "gateway", 18082, cleanup);
      const updated = client([url(port)], () => token);
      sockets.push(updated);
      updated.start();
      await until(
        "gateway đã cập nhật",
        async () => updated.state,
        (state) => state === "ready",
      );
      const balance = await updated.getBalances();
      expect(balance.find((v) => v.currency === Currency.VIN)?.amount).toBe(962n);
      expect(await player.getBalances()).toEqual(balance);
      expect(
        await sql(
          "ledger",
          `SELECT count(*), sum(amount) FROM tx_registry WHERE state=1 AND debit_account=bzn_wallet_account_id(1, ${user}, 1)`,
        ),
      ).toBe("29|38");
      await writeEvidence("rolling", {
        previous,
        current,
        commands: 29,
        ms: Math.round(performance.now() - start),
        balance: 962,
      });
    } finally {
      for (const conn of sockets) conn.stop();
      for (const stop of cleanup) stop();
      await roll(current);
    }
  },
  120_000,
);
