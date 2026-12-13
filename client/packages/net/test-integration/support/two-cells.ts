import { execFile, spawn } from "node:child_process";
import { randomBytes } from "node:crypto";
import { type AddressInfo, createConnection, createServer, type Socket } from "node:net";
import { setTimeout as delay } from "node:timers/promises";
import { fileURLToPath } from "node:url";
import { promisify } from "node:util";
import { create, fromBinary, toBinary } from "@bufbuild/protobuf";
import { Currency, RoundBetRequestSchema, RoundBetResponseSchema, RoundOp } from "@bzn/protocol";
import { expect } from "vitest";
import { Connection } from "../../src/index.js";

export type Cell = "a" | "b";
const lab = fileURLToPath(new URL("../../../../../deploy/multi-cell/lab.sh", import.meta.url));
const run = promisify(execFile);
export const room = 1n;

export async function command(...args: string[]) {
  const { stdout } = await run(lab, args, { timeout: 110_000 });
  return stdout.trim();
}

export function sql(db: "ledger" | "journal", query: string) {
  return command("sql", db, "-Atc", query);
}

export async function until<T>(
  description: string,
  read: () => Promise<T>,
  accept: (value: T) => boolean,
  ms = 15_000,
) {
  const deadline = performance.now() + ms;
  do {
    const value = await read();
    if (accept(value)) return value;
    await delay(100);
  } while (performance.now() < deadline);
  throw new Error(`Hết giờ chờ ${description}`);
}

export async function forward(cell: Cell, app: "gateway" | "identity", port: number, cleanup: (() => void)[]) {
  const peers = new Set<Socket>();
  let stopForward: (() => void) | undefined;
  let backend: Promise<number> | undefined;
  let closed = false;

  function getBackend() {
    if (backend) return backend;
    if (closed) return Promise.reject(new Error("Cổng chuyển tiếp đã đóng"));

    const proc = spawn(lab, ["kube", cell, "port-forward", "--address", "127.0.0.1", `deployment/${app}`, `:${port}`], {
      stdio: ["ignore", "pipe", "pipe"],
      detached: true,
    });
    const stop = () => {
      if (!proc.pid || proc.exitCode !== null || proc.signalCode !== null) return;
      try {
        process.kill(-proc.pid, "SIGTERM");
      } catch (error) {
        if ((error as NodeJS.ErrnoException).code !== "ESRCH") throw error;
      }
    };
    stopForward = stop;

    proc.stdout.setEncoding("utf8");
    proc.stderr.resume();
    backend = new Promise<number>((resolve, reject) => {
      const timer = setTimeout(() => {
        reject(new Error(`Hết giờ chờ chuyển tiếp ${app} ở ô ${cell}`));
        stop();
      }, 8_000);
      proc.once("error", reject);
      proc.once("close", (code) => {
        clearTimeout(timer);
        if (stopForward === stop) {
          backend = undefined;
          stopForward = undefined;
        }
        reject(new Error(`Cổng ${app} đóng với mã ${code}`));
      });
      let lines = "";
      const parsePort = (chunk: string) => {
        lines += chunk;
        const match = /Forwarding from 127\.0\.0\.1:(\d+)/.exec(lines);
        if (match) {
          clearTimeout(timer);
          proc.stdout.off("data", parsePort);
          proc.stdout.resume();
          resolve(Number(match[1]));
        }
      };
      proc.stdout.on("data", parsePort);
    });
    return backend;
  }

  // Giữ một địa chỉ loopback cho SDK khi kubectl đổi pod hoặc tự thoát giữa sự cố.
  const listener = createServer({ pauseOnConnect: true }, (socket) => {
    peers.add(socket);
    socket.on("error", () => socket.destroy());
    socket.once("close", () => peers.delete(socket));
    void getBackend().then(
      (backendPort) => {
        if (socket.destroyed) return;
        const upstream = createConnection(backendPort, "127.0.0.1");
        upstream.on("error", () => socket.destroy());
        upstream.once("close", () => socket.destroy());
        socket.once("close", () => upstream.destroy());
        socket.pipe(upstream).pipe(socket);
        socket.resume();
      },
      () => socket.destroy(),
    );
  });
  cleanup.push(() => {
    closed = true;
    stopForward?.();
    for (const peer of peers) peer.destroy();
    listener.close();
  });

  await getBackend();
  if (closed) throw new Error("Cổng chuyển tiếp đã đóng");
  await new Promise<void>((resolve, reject) => {
    listener.once("error", reject);
    listener.listen(0, "127.0.0.1", resolve);
  });
  return (listener.address() as AddressInfo).port;
}

export async function identityPost(port: number, operation: string, body: object, cookie?: string) {
  const response = await fetch(`http://127.0.0.1:${port}/identity/${operation}`, {
    method: "POST",
    headers: { "Content-Type": "application/json", ...(cookie ? { Cookie: cookie } : {}) },
    body: JSON.stringify(body),
    signal: AbortSignal.timeout(5000),
  });
  if (!response.ok) throw new Error(`Identity ${operation} trả HTTP ${response.status}`);
  return response;
}

export function accessClaims(token: string): { sub: string } {
  return JSON.parse(Buffer.from(token.split(".")[1] ?? "", "base64url").toString("utf8"));
}

export function client(urls: string[], getToken: () => string) {
  return new Connection({
    urls,
    getToken: async () => getToken(),
    clientVersion: "multi-cell",
    platform: "node-vitest",
    environment: "multi-cell-lab",
    backoffBaseMs: 40,
    backoffCapMs: 400,
    requestTimeoutMs: 2500,
  });
}

export function actionId() {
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

export async function transfer(conn: Connection, id: string, amount: bigint, roomId = room) {
  const bet = create(RoundBetRequestSchema, { actionId: id, round: 1n, amount, currency: Currency.VIN });
  const reply = await conn.sendAction(RoundOp.BET, roomId, toBinary(RoundBetRequestSchema, bet), id);
  const { transferId } = fromBinary(RoundBetResponseSchema, reply.body);
  expect(transferId).toMatch(/^[0-9a-f]{8}-[0-9a-f]{4}-7[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/);
  return transferId;
}

export async function walletOwners(totalWorkers: number, survivor?: Cell, timeoutMs = 15_000) {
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

export async function roomOwner(roomId = room) {
  const [node, epoch] = (
    await sql("journal", `SELECT owner_node, owner_epoch FROM room_head WHERE room_id = ${roomId}`)
  ).split("|");
  return { node: node ?? "", epoch: Number(epoch) };
}

export async function moveRoom(roomId: bigint, cell: Cell) {
  await until(
    `node của ô ${cell} có lease`,
    () => sql("journal", `SELECT count(*) FROM node_lease WHERE cell='${cell}' AND expires_at > clock_timestamp()`),
    (count) => Number(count) > 0,
  );
  const epoch = await sql("journal", `SELECT placement_epoch FROM room_placement WHERE room_id=${roomId}`);
  const started = performance.now();
  await command("move-room", String(roomId), epoch, cell, cell === "a" ? "b" : "a");
  await until(
    `ô ${cell} nhận phòng ${roomId}`,
    () => roomOwner(roomId),
    (head) => head.node.startsWith(`room-${cell}-`),
  );
  return Math.round(performance.now() - started);
}

export async function registerPlayer(idA: number, idB: number) {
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
  const token = ((await refreshed.json()) as { accessToken: string }).accessToken;
  const refreshCookie = refreshed.headers.get("Set-Cookie")?.split(";")[0];
  if (!refreshCookie) throw new Error("Identity thiếu cookie làm mới");
  const user = accessClaims(token).sub;
  expect(user).toMatch(/^\d+$/);
  expect(user).toBe(accessClaims(verified.accessToken).sub);
  // Identity đã mở hai tài khoản rỗng. Chỉ nạp dữ liệu thử vào VIN bằng bút toán cân.
  expect(
    await sql(
      "ledger",
      `SELECT count(*) FROM account WHERE kind=1 AND owner_ref='${user}' AND currency IN (1,2) AND available=0 AND held=0`,
    ),
  ).toBe("2");
  await sql("ledger", "SELECT bzn_wallet_open_aggregate(2, 1, 1, true), bzn_wallet_open_aggregate(6, 1, 1, true)");
  const seed = actionId();
  expect(
    await sql(
      "ledger",
      `SELECT result FROM bzn_wallet_credit('${seed}', bzn_wallet_account_id(6,1,1), bzn_wallet_account_id(1,${user},1), 1000, sha256(convert_to('${seed}', 'UTF8')))`,
    ),
  ).toBe("0");
  return { token, user, refreshCookie };
}
