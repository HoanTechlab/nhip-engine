import { execFile, spawn } from "node:child_process";
import { randomBytes } from "node:crypto";
import { writeFile } from "node:fs/promises";
import { setTimeout as delay } from "node:timers/promises";
import { fileURLToPath } from "node:url";
import { promisify } from "node:util";
import { create, fromBinary, toBinary } from "@bufbuild/protobuf";
import { Currency, RoundBetRequestSchema, RoundBetResponseSchema, RoundOp, RoundStateSchema } from "@bzn/protocol";
import { expect, it } from "vitest";
import { Connection, type ResyncedEvent } from "../src/index.js";

type Cell = "a" | "b";
const lab = fileURLToPath(new URL("../../../../deploy/multi-cell/lab.sh", import.meta.url));
const evidence = new URL("../../../../local/two-cells/acceptance.json", import.meta.url);
const run = promisify(execFile);
const room = 1n;

async function command(...args: string[]) {
  const { stdout } = await run(lab, args, { timeout: 110_000 });
  return stdout.trim();
}

function sql(db: "ledger" | "journal", query: string) {
  return command("sql", db, "-Atc", query);
}

async function until<T>(description: string, read: () => Promise<T>, accept: (value: T) => boolean, ms = 15_000) {
  const deadline = performance.now() + ms;
  do {
    const value = await read();
    if (accept(value)) return value;
    await delay(100);
  } while (performance.now() < deadline);
  throw new Error(`Hết giờ chờ ${description}`);
}

async function forward(cell: Cell, app: "gateway" | "identity", port: number, cleanup: (() => void)[]) {
  const proc = spawn(lab, ["kube", cell, "port-forward", "--address", "127.0.0.1", `deployment/${app}`, `:${port}`], {
    stdio: ["ignore", "pipe", "pipe"],
    detached: true,
  });
  cleanup.push(() => {
    // Dừng cả shell gọi kubectl và tiến trình chuyển tiếp, kể cả khi ca kiểm lỗi.
    if (proc.pid && proc.exitCode === null && proc.signalCode === null) process.kill(-proc.pid, "SIGTERM");
  });
  return new Promise<number>((resolve, reject) => {
    const timer = setTimeout(() => reject(new Error(`Hết giờ chờ chuyển tiếp ${app}`)), 10_000);
    proc.once("error", reject);
    proc.once("exit", (code) => reject(new Error(`Cổng ${app} đóng với mã ${code}`)));
    proc.stdout.setEncoding("utf8");
    proc.stderr.resume();
    let lines = "";
    proc.stdout.on("data", (data) => {
      lines += data;
      const match = /Forwarding from 127\.0\.0\.1:(\d+)/.exec(lines);
      if (match) {
        clearTimeout(timer);
        resolve(Number(match[1]));
      }
    });
    proc.once("close", () => clearTimeout(timer));
  });
}

async function identityPost(port: number, operation: string, body: object, cookie?: string) {
  const response = await fetch(`http://127.0.0.1:${port}/identity/${operation}`, {
    method: "POST",
    headers: { "Content-Type": "application/json", ...(cookie ? { Cookie: cookie } : {}) },
    body: JSON.stringify(body),
    signal: AbortSignal.timeout(5000),
  });
  if (!response.ok) throw new Error(`Identity ${operation} trả HTTP ${response.status}`);
  return response;
}

function accessClaims(token: string): { sub: string } {
  return JSON.parse(Buffer.from(token.split(".")[1] ?? "", "base64url").toString("utf8"));
}

function client(urls: string[], getToken: () => string) {
  return new Connection({
    urls,
    getToken: async () => getToken(),
    clientVersion: "multi-cell",
    platform: "node-vitest",
    backoffBaseMs: 40,
    backoffCapMs: 400,
    requestTimeoutMs: 2500,
  });
}

function actionId() {
  const time = Date.now().toString(16).padStart(12, "0");
  const random = randomBytes(10).toString("hex");
  return [
    time.slice(0, 8),
    time.slice(8),
    `7${random.slice(0, 3)}`,
    `8${random.slice(3, 6)}`,
    random.slice(6, 18),
  ].join("-");
}

async function transfer(conn: Connection, id: string, amount: bigint) {
  const bet = create(RoundBetRequestSchema, { actionId: id, round: 1n, amount, currency: Currency.VIN });
  const reply = await conn.sendAction(RoundOp.BET, room, toBinary(RoundBetRequestSchema, bet), id);
  const { transferId } = fromBinary(RoundBetResponseSchema, reply.body);
  expect(transferId).toMatch(/^[0-9a-f]{8}-[0-9a-f]{4}-7[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/);
  return transferId;
}

async function walletOwners(totalWorkers: number, survivor?: Cell, timeoutMs = 15_000) {
  return until(
    "phân công đủ 1.024 phân vùng",
    async () => {
      const rows = await sql(
        "ledger",
        `SELECT h.owner_node, count(*)
           FROM partition_head h
           JOIN wallet_worker w ON w.node_id = h.owner_node
           JOIN wallet_placement p ON p.singleton AND w.node_id = ANY(p.members)
           WHERE w.expires_at > statement_timestamp()
           GROUP BY h.owner_node ORDER BY h.owner_node`,
      );
      return rows
        ? rows.split("\n").map((row) => {
            const [node, n] = row.split("|");
            return { node: node ?? "", partitions: Number(n) };
          })
        : [];
    },
    (rows) =>
      rows.length === totalWorkers &&
      rows.reduce((n, row) => n + row.partitions, 0) === 1024 &&
      (!survivor || rows.every((row) => row.node.startsWith(`wallet-${survivor}-`))),
    timeoutMs,
  );
}

async function roomOwner() {
  const [node, epoch] = (await sql("journal", "SELECT owner_node, owner_epoch FROM room_head WHERE room_id = 1")).split(
    "|",
  );
  return { node: node ?? "", epoch: Number(epoch) };
}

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
      const registration = await identityPost(idA, "register", {
        username: `mc-${randomBytes(8).toString("hex")}`,
        password: randomBytes(24).toString("hex"),
      });
      const { challengeId } = (await registration.json()) as { challengeId: string };
      if (!/^[0-9a-f-]{36}$/.test(challengeId)) throw new Error("Mã thử thách OTP sai định dạng");
      const code = (
        await command("kube", "a", "exec", "deployment/identity", "--", "cat", `/otp/inbox/${challengeId}.otp`)
      ).split("\n")[1];
      const verification = await identityPost(idB, "verify", { challengeId, code });
      const verified = (await verification.json()) as { accessToken: string };
      const cookie = verification.headers.get("Set-Cookie")?.split(";")[0];
      if (!cookie) throw new Error("Identity thiếu cookie phiên");
      const refreshed = await identityPost(idA, "refresh", {}, cookie);
      let token = ((await refreshed.json()) as { accessToken: string }).accessToken;
      const refreshCookie = refreshed.headers.get("Set-Cookie")?.split(";")[0];
      if (!refreshCookie) throw new Error("Identity thiếu cookie làm mới");
      const user = accessClaims(token).sub;
      expect(user).toMatch(/^\d+$/);
      expect(user).toBe(accessClaims(verified.accessToken).sub);
      await sql(
        "ledger",
        "SELECT bzn_wallet_open_aggregate(2, 1, 1, true), bzn_wallet_open_aggregate(6, 1, 1, true); " +
          "SELECT bzn_wallet_open_players(" +
          user +
          ", " +
          user +
          ", 1, 1000, bzn_wallet_account_id(6, 1, 1));",
      );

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
