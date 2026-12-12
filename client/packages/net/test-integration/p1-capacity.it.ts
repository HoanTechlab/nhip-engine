import { spawn } from "node:child_process";
import { createPrivateKey, sign, type webcrypto } from "node:crypto";
import { readFile, writeFile } from "node:fs/promises";
import { type AddressInfo, createServer } from "node:net";
import { setTimeout as delay } from "node:timers/promises";
import { fileURLToPath } from "node:url";
import { expect, it } from "vitest";
import { BauCuaRoom, BznNetError, type Connection } from "../src/index.js";
import { type Cell, client, until } from "./support/two-cells.js";

function base64(value: object) {
  return Buffer.from(JSON.stringify(value)).toString("base64url");
}

async function signer() {
  const file = new URL("../../../../local/two-cells/keys.json", import.meta.url);
  const { keys } = JSON.parse(await readFile(file, "utf8")) as { keys: (webcrypto.JsonWebKey & { kid: string })[] };
  const jwk = keys.find((key) => key.kid === "multi-cell-local");
  if (!jwk) throw new Error("Chưa có khoá Identity của lab hai ô");
  const key = createPrivateKey({ key: jwk, format: "jwk" });
  const header = base64({ alg: "ES256", kid: jwk.kid });
  const expire = Math.floor(Date.now() / 1000) + 600;
  return (user: number) => {
    // Dải người dùng đo tải chỉ mở kết nối và đọc ảnh chụp, không phát sinh lệnh tiền.
    const payload = base64({ iss: "bzn-auth", aud: "bzn-gateway", sub: String(user), exp: expire });
    const data = `${header}.${payload}`;
    const signature = sign("sha256", Buffer.from(data), { key, dsaEncoding: "ieee-p1363" }).toString("base64url");
    return `${data}.${signature}`;
  };
}

const vm = fileURLToPath(new URL("../../../../deploy/multi-cell/vm.sh", import.meta.url));

function relayCommand(args: string[], cleanup: (() => void)[]) {
  const process = spawn(vm, args, { stdio: ["pipe", "pipe", "inherit"] });
  cleanup.push(() => process.stdin.end());
  process.stdout.setEncoding("utf8");
  return new Promise<string>((ok, fail) => {
    const timer = setTimeout(() => {
      process.stdin.end();
      fail(new Error(`Hết giờ mở tunnel gateway ô ${args[1]}`));
    }, 12_000);
    let buffer = "";
    process.stdout.on("data", (chunk: string) => {
      buffer += chunk;
      const ready = /BZN_FORWARD_READY([^\n]*)\n/.exec(buffer);
      if (ready) {
        clearTimeout(timer);
        ok(ready[1]?.trim() ?? "");
      }
    });
    process.once("error", (e) => {
      clearTimeout(timer);
      fail(e);
    });
    process.once("close", (code) => {
      clearTimeout(timer);
      fail(new Error(`Tunnel gateway ô ${args[1]} dừng với mã ${code}`));
    });
  });
}

async function gatewayTunnel(cell: Cell, socket: string, cleanup: (() => void)[]) {
  const reservation = createServer();
  await new Promise<void>((ok, fail) => {
    reservation.once("error", fail);
    reservation.listen(0, "127.0.0.1", ok);
  });
  const { port } = reservation.address() as AddressInfo;
  await new Promise<void>((ok, fail) => reservation.close((error) => (error ? fail(error) : ok())));
  await relayCommand(["gateway-forward", cell, String(port), socket], cleanup);
  return port;
}

async function gauge(port: number) {
  const response = await fetch(`http://127.0.0.1:${port}/metrics`, { signal: AbortSignal.timeout(4000) });
  expect(response.ok).toBe(true);
  const body = await response.text();
  return Object.fromEntries(
    body
      .trim()
      .split("\n")
      .map((line) => {
        const [name, value] = line.split(" ");
        return [name, Number(value)];
      }),
  );
}

it.runIf(process.env.BZN_P1_CCU !== undefined)(
  "giữ đồng thời các phiên đã xác thực và đọc ảnh chụp số dư",
  async () => {
    const target = Number(process.env.BZN_P1_CCU);
    expect(Number.isSafeInteger(target) && target > 0).toBe(true);
    const selected = process.env.BZN_P1_CCU_CELL;
    const fanout = process.env.BZN_P1_CCU_FANOUT === "1";
    expect(selected === undefined || selected === "a" || selected === "b").toBe(true);
    const cells: Cell[] = selected === "a" || selected === "b" ? [selected] : ["a", "b"];
    const cleanup: (() => void)[] = [];
    const sockets: Connection[] = [];
    const seen = new Map<number, bigint>();
    let stopped = false;
    try {
      const token = await signer();
      // Limit open sockets on each ssh process. The gateway itself receives every connection.
      const tunnelsPerCell = Math.ceil(target / (400 * cells.length));
      const relaySockets = await Promise.all(cells.map((cell) => relayCommand(["gateway-relay", cell], cleanup)));
      const ports: number[] = [];
      for (let i = 0; i < tunnelsPerCell; i++) {
        ports.push(
          ...(await Promise.all(cells.map((cell, index) => gatewayTunnel(cell, relaySockets[index] ?? "", cleanup)))),
        );
      }
      const samplePorts = ports.slice(0, cells.length);
      const pre = await Promise.all(samplePorts.map(gauge));
      const opened = performance.now();
      // Limiting concurrent handshakes keeps the connection ramp independent of the steady-state count.
      const lanes = Array.from({ length: Math.min(target, fanout ? 24 : 64) }, () => 0);
      let joinRetries = 0;
      let next = 0;
      await Promise.all(
        lanes.map(async () => {
          while (!stopped && next < target) {
            const i = next++;
            const port = ports[i % ports.length];
            const access = token(8_000_000_000 + i);
            const connection = client([`ws://127.0.0.1:${port}/ws`], () => access);
            sockets.push(connection);
            connection.start();
            await until(
              `phiên tải ${i} sẵn sàng`,
              async () => {
                if (stopped) throw new Error("Đã kết thúc ca tải");
                return connection.state;
              },
              (state) => state === "ready",
              30_000,
            );
            if (fanout) {
              const game = new BauCuaRoom(connection, 4n);
              game.watch((state) => seen.set(i, state.resultRound));
              await until(
                `phiên tải ${i} vào phòng Bầu cua`,
                async () => {
                  if (stopped) throw new Error("Đã kết thúc ca tải");
                  if (connection.state !== "ready") return false;
                  try {
                    await game.join();
                    return true;
                  } catch (error) {
                    if (!(error instanceof BznNetError) || (!error.retryable && !error.outcomeUnknown)) throw error;
                    joinRetries++;
                    return false;
                  }
                },
                Boolean,
                60_000,
              );
            }
          }
        }),
      );
      const rampMs = Math.round(performance.now() - opened);
      const initialRounds = new Map(seen);
      const samples: number[] = [];
      const serverSockets: number[][] = [];
      for (let second = 0; second <= 20; second++) {
        const ready = sockets.filter((connection) => connection.state === "ready").length;
        samples.push(ready);
        if (second % 5 === 0) {
          const m = await Promise.all(samplePorts.map(gauge));
          serverSockets.push(m.map((point) => point.bzn_gateway_sessions ?? 0));
        }
        if (second < 20) await delay(1_000);
      }
      const result = {
        target,
        rampMs,
        minReady: Math.min(...samples),
        serverSockets,
        baseline: pre.map((m) => m.bzn_gateway_sessions),
        tunnelsPerCell,
        cells,
        joinRetries,
        roomViewers: fanout ? [...seen].filter(([index, round]) => round > (initialRounds.get(index) ?? 0n)).length : 0,
      };
      await writeFile(
        new URL(
          `../../../../local/two-cells/p1-ccu${selected ? `-${selected}` : ""}${fanout ? "-fanout" : ""}.json`,
          import.meta.url,
        ),
        JSON.stringify(result, null, 2),
        { mode: 0o600 },
      );
      expect(result.minReady).toBe(target);
      if (fanout) expect(result.roomViewers).toBe(target);
      expect(serverSockets.every((snapshot) => snapshot.reduce((sum, n) => sum + n, 0) >= target)).toBe(true);
    } finally {
      stopped = true;
      for (const stop of cleanup.reverse()) stop();
      for (const connection of sockets) connection.stop();
    }
  },
  450_000,
);
