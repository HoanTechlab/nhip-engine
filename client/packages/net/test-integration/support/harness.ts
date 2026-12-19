import { type ChildProcess, execFileSync, spawn } from "node:child_process";
import { fileURLToPath } from "node:url";
import {
  Connection,
  type ConnectionOptions,
  defaultSocketFactory,
  MemoryStorage,
  type SocketFactory,
  type SocketLike,
} from "../../src/index.js";

const REPO_ROOT = fileURLToPath(new URL("../../../../../", import.meta.url));

export interface HarnessPorts {
  gatewayA: number;
  gatewayB: number;
  control: number;
  nats: number;
  runId: string;
}

/**
 * Chạy `bzn.gateway.dev.DevHarness` qua Gradle (NATS thật + hai gateway Java thật + ví/phòng giả), đọc dòng
 * `DEV_HARNESS_READY`, và dừng bằng cách đóng stdin. Cần `JAVA_HOME` trỏ tới JDK 21 để chạy Gradle, Docker và
 * toolchain Java 25 của dự án.
 */
export class Harness {
  private constructor(
    private readonly proc: ChildProcess,
    readonly ports: HarnessPorts,
  ) {}

  static async start(
    mode: "standard" | "round" | "journal" = "standard",
    players = 3,
    rooms = 0,
    lanes = 1,
    nodes = 1,
    clockRooms = 0,
    spyRooms = 0,
    sample?: { jar: string; moduleId: string; capacity: number },
  ): Promise<Harness> {
    if (!Number.isInteger(players) || players < 3 || players > (rooms ? 1024 : 64))
      throw new RangeError("Số người thử sai");
    if (!Number.isInteger(rooms) || rooms < 0 || rooms > Math.min(players, 256) || (rooms && mode !== "journal")) {
      throw new RangeError("Cấu hình phòng thử sai");
    }
    if (!Number.isInteger(lanes) || lanes < 1 || lanes > 8) throw new RangeError("Số làn thử sai");
    if (nodes !== 1 && nodes !== 2) throw new RangeError("Số nút thử sai");
    const args = ["-q", "--console=plain", ":server:services:gateway:devHarness"];
    if (mode === "round") args.push("-ProundHarness");
    if (mode === "journal") args.push("-PjournalHarness");
    if (mode !== "standard" && players !== 3) args.push(`-ProundPlayers=${players}`);
    if (rooms) args.push(`-PloadRooms=${rooms}`, `-PloadLanes=${lanes}`, `-PloadNodes=${nodes}`);
    if (sample)
      args.push(
        `-PsampleJar=${sample.jar}`,
        `-PsampleModule=${sample.moduleId}`,
        `-PsampleCapacity=${sample.capacity}`,
      );
    if (spyRooms) args.push(`-PspyRooms=${spyRooms}`);
    if (clockRooms) args.push(`-PclockRooms=${clockRooms}`);
    const proc = spawn("./gradlew", args, {
      cwd: REPO_ROOT,
      stdio: ["pipe", "pipe", "pipe"],
      detached: true,
    });
    const lines: string[] = [];
    let ports: HarnessPorts | undefined;
    let early: ((e: Error) => void) | undefined;
    const ready = new Promise<HarnessPorts>((resolve, reject) => {
      early = reject;
      let buf = "";
      proc.stdout?.on("data", (d: Buffer) => {
        buf += d.toString("utf8");
        for (let i = buf.indexOf("\n"); i >= 0; i = buf.indexOf("\n")) {
          const line = buf.slice(0, i).trim();
          buf = buf.slice(i + 1);
          if (lines.length >= 300) lines.shift();
          lines.push(line);
          if (line.startsWith("DEV_HARNESS_READY ")) {
            ports = JSON.parse(line.slice("DEV_HARNESS_READY ".length)) as HarnessPorts;
            resolve(ports);
          }
        }
      });
      proc.stderr?.on("data", (d: Buffer) => {
        if (lines.length >= 300) lines.shift();
        lines.push(`[stderr] ${d.toString("utf8").trimEnd()}`);
      });
      proc.on("exit", (code) => reject(new Error(`harness thoát sớm (mã ${code}):\n${lines.join("\n")}`)));
    });
    const timer = setTimeout(
      () => early?.(new Error(`harness không sẵn sàng sau 240 giây:\n${lines.join("\n")}`)),
      240_000,
    );
    try {
      const live = await ready;
      const harness = new Harness(proc, live);
      if (!live.runId || testContainers(live.runId).length !== (mode === "standard" ? 1 : 2)) {
        await harness.stop();
        throw new Error("Không xác định được container của phiên kiểm thử");
      }
      if ((clockRooms || spyRooms || sample) && (await harness.call("/health")) !== "ok") {
        await harness.stop();
        throw new Error("Máy chủ điều khiển chưa sẵn sàng");
      }
      return harness;
    } catch (e) {
      killTree(proc);
      throw e;
    } finally {
      clearTimeout(timer);
    }
  }

  url(gateway: "A" | "B"): string {
    return `ws://127.0.0.1:${gateway === "A" ? this.ports.gatewayA : this.ports.gatewayB}/ws`;
  }

  private async call(path: string, query: Record<string, string | number | boolean> = {}): Promise<string> {
    const qs = new URLSearchParams(Object.entries(query).map(([k, v]) => [k, String(v)])).toString();
    const res = await fetch(`http://127.0.0.1:${this.ports.control}${path}${qs ? `?${qs}` : ""}`, { method: "POST" });
    const text = await res.text();
    if (!res.ok) throw new Error(`${path}: ${res.status} ${text}`);
    return text;
  }

  token(user: number | bigint): Promise<string> {
    return this.call("/token", { user: user.toString() });
  }

  /** Đổi số dư trong ví giả; `publish` = có phát sự kiện hay không. Trả `{amount, epoch, version}` dạng chuỗi. */
  async setBalance(
    user: number,
    currency: "VIN" | "XU",
    amount: number,
    publish: boolean,
  ): Promise<{ currency: string; amount: string; epoch: string; version: string }> {
    return JSON.parse(await this.call("/balance", { user, currency, amount, publish }));
  }

  /** Chỉ phát một sự kiện số dư (kể cả cũ), không đổi ví. */
  async publishRawBalance(user: number, currency: "VIN" | "XU", amount: number, epoch: number, version: number) {
    await this.call("/balance/raw", { user, currency, amount, epoch, version });
  }

  async roomEvent(room: number, payload: string): Promise<number> {
    return Number(await this.call("/room/event", { room, payload }));
  }

  abortGateway(g: "A" | "B"): Promise<string> {
    return this.call(`/gateway/${g}/abort`);
  }

  drainGateway(g: "A" | "B"): Promise<string> {
    return this.call(`/gateway/${g}/drain`);
  }

  async state(): Promise<Record<string, { sessions: number; connections: number }>> {
    return JSON.parse(await this.call("/state"));
  }

  async roundRoom(): Promise<bigint> {
    return BigInt(await this.call("/round/room"));
  }

  async handoffRound(): Promise<void> {
    await this.call("/round/handoff");
  }

  async suspendClockPlayer() {
    await this.call("/round/suspend-clock-player");
  }

  async loseClockOwner(room: bigint) {
    await this.call("/round/lose-clock-owner", { room: room.toString() });
  }

  async clocks(enabled: boolean) {
    await this.call("/round/clocks", { enabled: String(enabled) });
  }

  async enableHosted() {
    await this.call("/round/hosted");
  }

  async teams(enabled: boolean) {
    await this.call("/round/teams", { enabled });
  }

  async startSeason() {
    await this.call("/round/season");
  }

  async idle(room: bigint, user: number) {
    await this.call("/round/idle", { room: room.toString(), user });
  }

  async pauseTable() {
    await this.call("/round/pause-table");
  }

  async recoverTable() {
    await this.call("/round/recover-table");
  }

  async soakRoom(room: bigint): Promise<{
    empty: boolean;
    members: number;
    seats: number;
    actions: number;
    heapBytes: number;
    walletBacklog: number;
  }> {
    return JSON.parse(await this.call("/round/soak-room", { room: room.toString() }));
  }

  async traffic(): Promise<{
    rooms: number;
    intents: number;
    resolved: number;
    broken: number;
    min: number;
    max: number;
    submitted: number;
    finished: number;
    overloaded: number;
    walletBatches: number;
    fallbacks: number;
    pageRequests: number;
    pageQueries: number;
    accessRequests: number;
    accessQueries: number;
    rejected: number;
    owners: number;
    forwarded: number;
    roomErrors: number;
  }> {
    return JSON.parse(await this.call("/round/traffic"));
  }

  async walletAudit(): Promise<{
    actions: number;
    spins: number;
    unfinishedOrRefused: number;
    entries: number;
    pot: number;
    players: number;
    held: number;
    unbalanced: boolean;
    bytes: number;
    errors: number;
    replayMs: number;
    online: number;
    drainMs: number;
    rows: number;
    batches: number;
    backlog: number;
  }> {
    return JSON.parse(await this.call("/round/wallet-audit"));
  }

  async tableLedger(): Promise<{
    hands: number;
    fees: number;
    discrepancies: number;
    pending: number;
    imbalances: number;
    escrow: number;
  }> {
    return JSON.parse(await this.call("/round/table-ledger"));
  }

  async pauseRoundHold(): Promise<void> {
    await this.call("/round/pause-hold");
  }

  async roundLedger(): Promise<{
    intents: number;
    confirmed: number;
    holds: number;
    held: number;
    transfers: string[];
    ownerEpoch: number;
    errors: number;
  }> {
    return JSON.parse(await this.call("/round/ledger"));
  }

  /** Đóng stdin để harness tự dừng, chờ thoát, rồi kiểm riêng mọi container của phiên này. */
  async stop(): Promise<void> {
    if (this.proc.exitCode === null && this.proc.signalCode === null) {
      const exited = new Promise<void>((resolve) => this.proc.once("exit", () => resolve()));
      const timeout = setTimeout(() => killTree(this.proc), 90_000);
      this.proc.stdin?.end();
      try {
        await exited;
      } finally {
        clearTimeout(timeout);
      }
    }
    assertNoContainersLeft(this.ports.runId);
  }
}

function killTree(proc: ChildProcess): void {
  try {
    if (proc.pid) process.kill(-proc.pid, "SIGTERM");
  } catch {
    // đã thoát
  }
}

function testContainers(runId?: string) {
  const args = ["ps", "-a", "--filter", "label=bzn.testcontainers=true", "-q"];
  if (runId) args.push("--filter", `label=bzn.test.run=${runId}`);
  const ids = execFileSync("docker", args, { encoding: "utf8" }).trim();
  return ids ? ids.split("\n") : [];
}

export function assertNoContainersLeft(runId?: string): void {
  const remaining = testContainers(runId);
  if (remaining.length) throw new Error(`Container sót lại ${remaining.join(", ")}`);
}

/** Cổng giả lập mạng chập chờn trên socket THẬT: chặn nối tới một URL, hoặc đóng socket hiện tại từ phía client. */
export class SocketGate {
  private readonly blocked = new Set<string>();
  private current: SocketLike | undefined;
  readonly factory: SocketFactory = (url) => {
    if (this.blocked.has(url)) return failingSocket();
    const sock = defaultSocketFactory(url);
    this.current = sock;
    return sock;
  };

  block(...urls: string[]): void {
    for (const u of urls) this.blocked.add(u);
  }

  unblock(...urls: string[]): void {
    for (const u of urls) this.blocked.delete(u);
  }

  /** Đóng socket thật hiện tại (như rớt wifi); gateway thấy TCP đóng và giữ phiên để resume. */
  dropCurrent(): void {
    this.current?.close(1000);
  }
}

function failingSocket(): SocketLike {
  const sock: SocketLike = {
    binaryType: "arraybuffer",
    send() {
      throw new Error("không nối được");
    },
    close() {},
    onopen: null,
    onmessage: null,
    onclose: null,
    onerror: null,
  };
  setTimeout(() => {
    sock.onerror?.({});
    sock.onclose?.({ code: 1006 });
  }, 5);
  return sock;
}

export async function waitFor(what: string, cond: () => boolean, timeoutMs = 20_000): Promise<void> {
  const start = Date.now();
  while (!cond()) {
    if (Date.now() - start > timeoutMs) throw new Error(`hết giờ chờ: ${what}`);
    await new Promise((r) => setTimeout(r, 20));
  }
}

export interface ClientKit {
  conn: Connection;
  gate: SocketGate;
  storage: MemoryStorage;
}

/** Tạo Connection thật (WebSocket thật của Node) tới harness; token lấy từ máy chủ điều khiển. */
export function makeClient(
  h: Harness,
  user: number,
  urls: string[],
  overrides: Partial<ConnectionOptions> = {},
  shared?: { gate?: SocketGate; storage?: MemoryStorage },
): ClientKit {
  const gate = shared?.gate ?? new SocketGate();
  const storage = shared?.storage ?? new MemoryStorage();
  const conn = new Connection({
    urls,
    getToken: () => h.token(user),
    clientVersion: "it-1",
    platform: "node-vitest",
    environment: "it-harness",
    socketFactory: gate.factory,
    storage,
    backoffBaseMs: 40,
    backoffCapMs: 400,
    requestTimeoutMs: 5000,
    onHandlerError: (e) => {
      throw e;
    },
    ...overrides,
  });
  return { conn, gate, storage };
}
