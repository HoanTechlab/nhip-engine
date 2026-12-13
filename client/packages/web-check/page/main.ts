// Trang chạy MÃ CLIENT THẬT (Connection + các kho @bzn/state) trong trình duyệt. Trang không gọi harness: token do
// phía Node của test cấp qua hàm `bznGetToken` (page.exposeFunction), test đọc trạng thái qua `window.bzn.snapshot()`.

import { Connection, defaultSocketFactory, MemoryStorage, type SocketLike } from "@bzn/net";
import { Currency } from "@bzn/protocol";
import { BalanceStore, bindConnection, RoomStore, SessionStore } from "@bzn/state";

declare global {
  interface Window {
    bznGetToken(user: number): Promise<string>;
    bzn: BznApi;
  }
}

const dec = new TextDecoder();

interface BalanceSnap {
  amount: string;
  version: string;
  epoch: string;
  needsSync: boolean;
}

export interface Snapshot {
  state: string;
  url: string | undefined;
  online: boolean;
  balancesNeedSync: boolean;
  roomsNeedSync: boolean;
  VIN: BalanceSnap | null;
  XU: BalanceSnap | null;
  roomVersions: Record<string, string>;
  log: string[];
  balanceEvents: number;
  engine: string;
}

class BznApi {
  private conn: Connection | undefined;
  private balances = new BalanceStore();
  private rooms = new RoomStore<string>(() => ({ version: 0n, event: "" }));
  private session = new SessionStore();
  private current: SocketLike | undefined;
  private readonly blocked = new Set<string>();
  private readonly roomIds = new Set<number>();
  private log: string[] = [];
  private balanceEvents = 0;

  /** Dựng client: socket là WebSocket của chính trình duyệt; `block` mô phỏng mất mạng tới một URL. */
  create(user: number, urls: string[], tryResumeOnOtherGateway: boolean): void {
    this.rooms = new RoomStore<string>((body) => {
      const [v, text] = dec.decode(body).split("|") as [string, string];
      return { version: BigInt(v), event: text };
    });
    const conn = new Connection({
      urls,
      getToken: () => window.bznGetToken(user),
      clientVersion: "web-1",
      platform: "web",
      environment: "web-check",
      socketFactory: (url) => {
        if (this.blocked.has(url)) return failingSocket();
        const sock = defaultSocketFactory(url);
        this.current = sock;
        return sock;
      },
      storage: new MemoryStorage(),
      backoffBaseMs: 40,
      backoffCapMs: 400,
      requestTimeoutMs: 5000,
      tryResumeOnOtherGateway,
      onHandlerError: (e) => {
        this.log.push(`handlerError:${String(e)}`);
      },
    });
    bindConnection(conn, { balances: this.balances, session: this.session, rooms: this.rooms, roomEventOps: [2101] });
    conn.on("resumeFailed", (e) => this.log.push(`resumeFailed:${e.reason}`));
    conn.on("resynced", (e) => this.log.push(`resynced:${e.reason}`));
    conn.on("resumed", () => this.log.push("resumed"));
    conn.on("disconnected", (e) => this.log.push(`disconnected:${e.reason}`));
    conn.on("balance", () => this.balanceEvents++);
    this.conn = conn;
  }

  private c(): Connection {
    if (!this.conn) throw new Error("chưa create()");
    return this.conn;
  }

  async startAndWait(): Promise<void> {
    this.c().start();
    await this.c().whenReady();
  }

  async joinRoom(room: number): Promise<void> {
    await this.c().joinRoom(room);
    this.roomIds.add(room);
  }

  resetBalanceEvents(): void {
    this.balanceEvents = 0;
  }

  async onForeground(): Promise<void> {
    await this.c().onForeground();
  }

  block(...urls: string[]): void {
    for (const u of urls) this.blocked.add(u);
  }

  unblock(...urls: string[]): void {
    for (const u of urls) this.blocked.delete(u);
  }

  dropCurrent(): void {
    this.current?.close(1000);
  }

  stop(): void {
    this.conn?.stop();
  }

  snapshot(): Snapshot {
    const snap = (c: Currency): BalanceSnap | null => {
      const b = this.balances.current(c);
      return b
        ? { amount: String(b.amount), version: String(b.version), epoch: String(b.epoch), needsSync: b.needsSync }
        : null;
    };
    const roomVersions: Record<string, string> = {};
    for (const id of this.roomIds) roomVersions[String(id)] = String(this.rooms.current(id)?.version ?? "");
    return {
      state: this.c().state,
      url: this.c().currentUrl,
      online: this.session.online.get(),
      balancesNeedSync: this.balances.needsSync.get(),
      roomsNeedSync: this.rooms.needsSync.get(),
      VIN: snap(Currency.VIN),
      XU: snap(Currency.XU),
      roomVersions,
      log: [...this.log],
      balanceEvents: this.balanceEvents,
      engine: navigator.userAgent,
    };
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

window.bzn = new BznApi();
