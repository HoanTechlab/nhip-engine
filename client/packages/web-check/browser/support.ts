import { readFileSync } from "node:fs";
import { createServer, type Server } from "node:http";
import { fileURLToPath } from "node:url";
import { expect, type Page } from "@playwright/test";
import { Harness } from "../../net/test-integration/support/harness.js";
import type { Snapshot } from "../page/main.js";

export { Harness };

const DIST = fileURLToPath(new URL("../dist/page/", import.meta.url));
const TYPES: Record<string, string> = {
  ".html": "text/html; charset=utf-8",
  ".js": "text/javascript; charset=utf-8",
  ".css": "text/css; charset=utf-8",
};

/** Máy chủ tĩnh tối thiểu cho thư mục dist/page, chỉ bind 127.0.0.1 trên cổng do hệ điều hành chọn (port 0). */
export async function serveDist(demo?: Harness, player: 21 | 22 = 21): Promise<{ origin: string; server: Server }> {
  const server = createServer((req, res) => {
    const path = new URL(req.url ?? "/", "http://x").pathname;
    if (path === "/demo-session" && demo) {
      const origin = `http://127.0.0.1:${req.socket.localPort}`;
      if (req.method !== "POST" || req.headers.origin !== origin || req.headers.host !== new URL(origin).host) {
        res.writeHead(403).end();
        return;
      }
      void demo
        .token(player)
        .then((token) => {
          res
            .writeHead(200, { "content-type": "application/json", "cache-control": "no-store" })
            .end(JSON.stringify({ token, urls: [demo.url("A"), demo.url("B")] }));
        })
        .catch(() => res.writeHead(503).end());
      return;
    }
    const rel = path === "/" ? "index.html" : path.slice(1);
    if (rel.includes("..")) {
      res.writeHead(400).end();
      return;
    }
    try {
      const body = readFileSync(DIST + rel);
      const ext = rel.slice(rel.lastIndexOf("."));
      res.writeHead(200, { "content-type": TYPES[ext] ?? "application/octet-stream" }).end(body);
    } catch {
      res.writeHead(404).end();
    }
  });
  await new Promise<void>((resolve) => server.listen(0, "127.0.0.1", resolve));
  const addr = server.address();
  if (addr === null || typeof addr === "string") throw new Error("không lấy được cổng");
  return { origin: `http://127.0.0.1:${addr.port}`, server };
}

/** Mở trang client; token do phía Node (Harness) cấp, trang không gọi harness. */
export async function openClient(page: Page, origin: string, h: Harness): Promise<void> {
  await page.exposeFunction("bznGetToken", (user: number) => h.token(user));
  await page.goto(`${origin}/`);
  await page.waitForFunction(() => typeof window.bzn === "object");
}

export const snap = (page: Page): Promise<Snapshot> => page.evaluate(() => window.bzn.snapshot());

/** Chờ điều kiện trên ảnh chụp trạng thái của trang (poll từ Node). */
export async function waitSnap(
  page: Page,
  what: string,
  cond: (s: Snapshot) => boolean,
  timeout = 20_000,
): Promise<Snapshot> {
  let last: Snapshot | undefined;
  await expect
    .poll(
      async () => {
        last = await snap(page);
        return cond(last);
      },
      { message: `hết giờ chờ: ${what}`, timeout, intervals: [20, 50, 100] },
    )
    .toBe(true);
  return last as Snapshot;
}
