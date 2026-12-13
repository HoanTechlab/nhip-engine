import { vi } from "vitest";
import { Connection, type ConnectionOptions, MemoryStorage } from "../../src/index.js";
import { FakeNetwork } from "./fake-gateway.js";

export const GW_A = "ws://gw-a.test/ws";
export const GW_B = "ws://gw-b.test/ws";

/** Cho microtask và timer giả chạy; `ms` = 0 chỉ xả hàng đợi. */
export async function tick(ms = 0): Promise<void> {
  await vi.advanceTimersByTimeAsync(ms);
}

export interface Rig {
  net: FakeNetwork;
  a: ReturnType<FakeNetwork["addGateway"]>;
  b: ReturnType<FakeNetwork["addGateway"]>;
  storage: MemoryStorage;
  states: string[];
  make(overrides?: Partial<ConnectionOptions>): Connection;
}

export function makeRig(opts: { heartbeatMs?: number } = {}): Rig {
  const net = new FakeNetwork();
  const a = net.addGateway(GW_A, { heartbeatMs: opts.heartbeatMs ?? 1000 });
  const b = net.addGateway(GW_B, { heartbeatMs: opts.heartbeatMs ?? 1000 });
  const storage = new MemoryStorage();
  const states: string[] = [];
  return {
    net,
    a,
    b,
    storage,
    states,
    make(overrides = {}) {
      const conn = new Connection({
        urls: [GW_A, GW_B],
        getToken: async () => "jwt:42",
        clientVersion: "test-1",
        platform: "vitest",
        environment: "test",
        socketFactory: net.socketFactory,
        storage,
        random: () => 0.5,
        onHandlerError: (e) => {
          throw e;
        },
        ...overrides,
      });
      conn.on("state", (e) => states.push(e.state));
      return conn;
    },
  };
}
