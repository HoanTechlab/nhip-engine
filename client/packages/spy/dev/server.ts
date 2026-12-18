import { execFileSync } from "node:child_process";
import { randomBytes } from "node:crypto";
import { readFileSync } from "node:fs";
import { createServer } from "node:http";
import { fileURLToPath } from "node:url";
import { Harness } from "../../net/test-integration/support/harness.js";
import { TrialBots } from "./bots.js";

const count = 16;
const root = fileURLToPath(new URL("./dist/", import.meta.url));
const types: Record<string, string> = {
  html: "text/html; charset=utf-8",
  js: "text/javascript",
  css: "text/css",
  svg: "image/svg+xml",
  woff2: "font/woff2",
  txt: "text/plain; charset=utf-8",
};
const ports = () => execFileSync("ss", ["-ltnpH"], { encoding: "utf8" });

export async function serve() {
  ports();
  const h = await Harness.start("round", 5, 0, 1, 1, 0, count);
  const bots = new TrialBots(h);
  const sessions = new Map<string, number>();
  let next = 21;
  const server = createServer(async (req, res) => {
    const path = (req.url ?? "/").split("?")[0] ?? "/";
    const host = `127.0.0.1:${req.socket.localPort}`;
    res.setHeader("Cache-Control", "no-store");
    res.setHeader("X-Content-Type-Options", "nosniff");
    res.setHeader("Permissions-Policy", "microphone=(self), camera=(), display-capture=()");
    res.setHeader("Referrer-Policy", "no-referrer");
    res.setHeader(
      "Content-Security-Policy",
      `default-src 'self'; connect-src 'self' ${h.url("A")} ${h.url("B")}; style-src 'self'; img-src 'self' data:; frame-ancestors 'none'; base-uri 'none'`,
    );
    if (req.headers.host !== host) {
      res.writeHead(403).end();
      return;
    }
    if (req.method === "GET") {
      const rel = path === "/" ? "index.html" : path.slice(1);
      if (rel === "health") {
        try {
          const state = await h.state();
          res.writeHead(state.A && state.B ? 200 : 503).end(state.A && state.B ? "ok" : "unavailable");
        } catch {
          res.writeHead(503).end("unavailable");
        }
        return;
      }
      if (rel !== "Roboto-OFL.txt" && !/^(index\.html|assets\/[A-Za-z0-9._-]+)$/.test(rel)) {
        res.writeHead(404).end();
        return;
      }
      try {
        const body = readFileSync(root + rel);
        res
          .writeHead(200, { "content-type": types[rel.split(".").at(-1) ?? ""] ?? "application/octet-stream" })
          .end(body);
      } catch {
        res.writeHead(404).end();
      }
      return;
    }
    if (req.method !== "POST" || req.headers.origin !== `http://${host}`) {
      res.writeHead(403).end();
      return;
    }
    const key = String(req.headers["x-trial-key"] ?? "");
    let id = sessions.get(key);
    try {
      if (path === "/session") {
        let secret = key;
        if (!id) {
          if (sessions.size >= 512) {
            res.writeHead(429).end();
            return;
          }
          id = next++;
          secret = randomBytes(32).toString("base64url");
          sessions.set(secret, id);
        }
        const token = await h.token(id);
        res.writeHead(200, { "content-type": "application/json" }).end(
          JSON.stringify({
            id,
            key: secret,
            token,
            urls: [h.url(id % 2 ? "A" : "B"), h.url(id % 2 ? "B" : "A")],
            rooms: count,
          }),
        );
      } else if (path === "/bot" && id) {
        const room = Number(req.headers["x-room"]);
        if (!Number.isInteger(room) || room < 6100 || room >= 6100 + count) {
          res.writeHead(400).end();
          return;
        }
        await bots.add({
          roomId: BigInt(room),
          invitationId: String(req.headers["x-invitation"]),
          key: String(req.headers["x-invite-key"]),
        });
        res.writeHead(204).end();
      } else res.writeHead(404).end();
    } catch {
      res.writeHead(409).end();
    }
  });
  const close = async () => {
    server.close();
    server.closeAllConnections();
    bots.stop();
    await h.stop();
  };
  try {
    const port = Number(process.env.BZN_SPY_PORT ?? 0);
    if (!Number.isInteger(port) || port < 0 || port > 65535 || (port > 0 && port < 1024))
      throw new Error("Cổng thử không hợp lệ");
    if (
      ports()
        .split("\n")
        .some((row) => row.split(/\s+/)[3]?.endsWith(`:${port}`))
    )
      throw new Error("Cổng thử đang được dùng");
    await new Promise<void>((resolve, reject) => {
      server.once("error", reject);
      server.listen(port, "127.0.0.1", resolve);
    });
    const addr = server.address();
    if (!addr || typeof addr === "string") throw new Error("Chưa mở được cổng thử");
    const origin = `http://127.0.0.1:${addr.port}`;
    const inventory = ports().split("\n");
    for (const port of [addr.port, h.ports.control, h.ports.gatewayA, h.ports.gatewayB]) {
      const owner = inventory.find(
        (row) => row.includes(`127.0.0.1:${port} `) || row.includes(`[::ffff:127.0.0.1]:${port} `),
      );
      if (!owner) throw new Error(`Chưa xác nhận được cổng ${port}`);
      console.log(owner);
    }
    if ((await (await fetch(`${origin}/health`)).text()) !== "ok" || !(await fetch(origin)).ok)
      throw new Error("Chưa phục vụ được trang thử");
    return { origin, close };
  } catch (error) {
    await close();
    throw error;
  }
}
