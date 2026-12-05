import { Currency, ErrorCode } from "@bzn/protocol";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import {
  type ActionSettled,
  type Connection,
  InsufficientFundsError,
  type KeyValueStorage,
  MemoryStorage,
  PendingActionStore,
  PersistError,
} from "../src/index.js";
import { betBody, OP_PLACE_BET } from "./support/fake-gateway.js";
import { makeRig, tick } from "./support/rig.js";

const USER = BigInt(42);
const ROOM = BigInt(7);
const dec = new TextDecoder();

beforeEach(() => {
  vi.useFakeTimers();
});
afterEach(() => {
  vi.useRealTimers();
});

function bets(r: ReturnType<typeof makeRig>): number {
  return r.net.world.commandLog.filter((c) => c.op === OP_PLACE_BET).length;
}

async function ready(
  r: ReturnType<typeof makeRig>,
  overrides: Partial<ConstructorParameters<typeof Connection>[0]> = {},
) {
  r.net.world.set(USER, Currency.VIN, 1000, false);
  const conn = r.make(overrides);
  conn.start();
  await tick();
  expect(conn.state).toBe("ready");
  return conn;
}

describe("lệnh đang chờ (actionId lưu bền)", () => {
  it("lưu bền TRƯỚC khi gửi, xoá khi có trả lời dứt khoát, báo đúng một lần", async () => {
    const r = makeRig();
    const order: string[] = [];
    const backing = new MemoryStorage();
    const spy: KeyValueStorage = {
      getItem: (k) => backing.getItem(k),
      setItem: (k, v) => {
        order.push(`persist(bets-on-wire=${bets(r)})`);
        backing.setItem(k, v);
      },
      removeItem: (k) => {
        order.push("remove");
        backing.removeItem(k);
      },
    };
    const conn = await ready(r, { storage: spy });
    const settled: ActionSettled[] = [];
    conn.on("actionSettled", (e) => settled.push(e));
    const reply = await Promise.all([conn.sendAction(OP_PLACE_BET, ROOM, betBody("act-1", 100), "act-1"), tick()]).then(
      ([x]) => x,
    );
    expect(dec.decode(reply.body)).toBe("OK:act-1");
    expect(order).toEqual(["persist(bets-on-wire=0)", "remove"]);
    expect(conn.pendingActionCount).toBe(0);
    expect(settled).toHaveLength(1);
    expect(settled[0]).toMatchObject({ actionId: "act-1", ok: true });
    expect(r.net.world.executions.get("act-1")).toBe(1);
    conn.stop();
  });

  it("lưu bền thất bại thì KHÔNG gửi", async () => {
    const r = makeRig();
    const storage: KeyValueStorage = {
      getItem: () => null,
      setItem: () => {
        throw new Error("QuotaExceeded");
      },
      removeItem: () => {},
    };
    const conn = await ready(r, { storage });
    await expect(conn.sendAction(OP_PLACE_BET, ROOM, betBody("act-1", 1), "act-1")).rejects.toBeInstanceOf(
      PersistError,
    );
    await tick(5000);
    expect(bets(r)).toBe(0);
    expect(conn.pendingActionCount).toBe(0);
    conn.stop();
  });

  it("rớt kết nối khi lệnh đang bay: gửi lại đúng body + actionId, server chạy đúng một lần", async () => {
    const r = makeRig();
    const conn = await ready(r);
    // Lệnh tới server nhưng không có trả lời (mạng rớt giữa chừng).
    r.a.failNext(OP_PLACE_BET, { kind: "silent" });
    const p = conn.sendAction(OP_PLACE_BET, ROOM, betBody("act-1", 100), "act-1");
    await tick();
    expect(bets(r)).toBe(1);
    expect(conn.pendingActionCount).toBe(1);
    r.a.dropConnections();
    await tick(2000); // nối lại (RESUME), gửi lại
    const reply = await p;
    expect(dec.decode(reply.body)).toBe("OK:act-1");
    expect(bets(r)).toBe(2);
    expect(r.net.world.executions.get("act-1")).toBe(1);
    expect(conn.pendingActionCount).toBe(0);
    const [first, second] = r.net.world.commandLog.filter((c) => c.op === OP_PLACE_BET);
    expect([...(first?.body ?? [])]).toEqual([...(second?.body ?? [])]);
    conn.stop();
  });

  it("OUTCOME_UNKNOWN giữ lệnh và gửi lại cùng actionId; server đã chạy rồi nên dedupe", async () => {
    const r = makeRig();
    const conn = await ready(r);
    const settled: ActionSettled[] = [];
    conn.on("actionSettled", (e) => settled.push(e));
    r.a.failNext(OP_PLACE_BET, { kind: "executeThenUnknown" });
    const p = conn.sendAction(OP_PLACE_BET, ROOM, betBody("act-1", 100), "act-1");
    await tick();
    expect(conn.pendingActionCount).toBe(1);
    expect(settled).toHaveLength(0);
    await tick(1000);
    const reply = await p;
    expect(dec.decode(reply.body)).toBe("OK:act-1");
    expect(r.net.world.executions.get("act-1")).toBe(1);
    expect(r.net.world.balance(USER, Currency.VIN)?.amount).toBe(BigInt(900)); // trừ một lần, không hai
    expect(settled).toHaveLength(1);
    expect(conn.pendingActionCount).toBe(0);
    conn.stop();
  });

  it("UNAVAILABLE kèm retry_after_ms: chờ đúng hạn rồi mới gửi lại", async () => {
    const r = makeRig();
    const conn = await ready(r);
    r.a.failNext(OP_PLACE_BET, { kind: "error", code: ErrorCode.UNAVAILABLE, retryAfterMs: 3000 });
    const p = conn.sendAction(OP_PLACE_BET, ROOM, betBody("act-1", 100), "act-1");
    await tick();
    expect(bets(r)).toBe(1);
    await tick(2900);
    expect(bets(r)).toBe(1);
    await tick(200);
    expect(bets(r)).toBe(2);
    expect(dec.decode((await p).body)).toBe("OK:act-1");
    expect(r.net.world.executions.get("act-1")).toBe(1);
    conn.stop();
  });

  it("RATE_LIMITED được thử lại sau retry_after_ms", async () => {
    const r = makeRig();
    const conn = await ready(r);
    r.a.rateLimitNext = 2;
    const p = conn.sendAction(OP_PLACE_BET, ROOM, betBody("act-1", 100), "act-1");
    await tick(5000);
    expect(dec.decode((await p).body)).toBe("OK:act-1");
    expect(bets(r)).toBe(3);
    expect(r.net.world.executions.get("act-1")).toBe(1);
    conn.stop();
  });

  it("hết giờ phía client: giữ lệnh và gửi lại", async () => {
    const r = makeRig();
    const conn = await ready(r, { requestTimeoutMs: 2000 });
    r.a.failNext(OP_PLACE_BET, { kind: "silent" });
    const p = conn.sendAction(OP_PLACE_BET, ROOM, betBody("act-1", 100), "act-1");
    await tick(2100);
    expect(conn.pendingActionCount).toBe(1);
    await tick(3000);
    expect(dec.decode((await p).body)).toBe("OK:act-1");
    expect(bets(r)).toBe(2);
    conn.stop();
  });

  it("lỗi nghiệp vụ dứt khoát (thiếu tiền): xoá lệnh, từ chối promise, không gửi lại", async () => {
    const r = makeRig();
    const conn = await ready(r);
    const p = conn.sendAction(OP_PLACE_BET, ROOM, betBody("act-1", 5000), "act-1");
    const assertion = expect(p).rejects.toBeInstanceOf(InsufficientFundsError);
    await tick(5000);
    await assertion;
    expect(conn.pendingActionCount).toBe(0);
    expect(bets(r)).toBe(1);
    conn.stop();
  });

  it("gọi lại sendAction cùng actionId trả cùng một promise, không gửi hai lệnh", async () => {
    const r = makeRig();
    const conn = await ready(r);
    const a = conn.sendAction(OP_PLACE_BET, ROOM, betBody("act-1", 100), "act-1");
    const b = conn.sendAction(OP_PLACE_BET, ROOM, betBody("act-1", 100), "act-1");
    // Cùng actionId nhưng nội dung khác khi lệnh còn chờ: từ chối ngay.
    await expect(conn.sendAction(OP_PLACE_BET, ROOM, betBody("act-1", 999), "act-1")).rejects.toMatchObject({
      name: "ActionMismatchError",
    });
    await tick();
    expect(b).toBe(a);
    expect(bets(r)).toBe(1);
    conn.stop();
  });

  it("khởi động lại app: Connection mới cùng storage gửi lại lệnh chưa xong, kết quả ra qua actionSettled", async () => {
    const r = makeRig();
    r.a.up = false;
    r.b.up = false; // đang offline khi người chơi bấm
    const first = r.make();
    first.start();
    await tick(100);
    const lost = first.sendAction(OP_PLACE_BET, ROOM, betBody("act-1", 100), "act-1");
    const lostAssertion = expect(lost).rejects.toMatchObject({ name: "ClosedError" });
    await tick();
    expect(first.pendingActionCount).toBe(1);
    first.stop(); // app bị tắt
    await lostAssertion;

    r.a.restart();
    r.b.restart();
    r.net.world.set(USER, Currency.VIN, 1000, false);
    const second = r.make(); // app mở lại, cùng storage
    expect(second.pendingActionCount).toBe(1);
    const settled: ActionSettled[] = [];
    second.on("actionSettled", (e) => settled.push(e));
    second.start();
    await tick(2000);
    expect(settled).toHaveLength(1);
    expect(settled[0]).toMatchObject({ actionId: "act-1", ok: true });
    expect(r.net.world.executions.get("act-1")).toBe(1);
    expect(second.pendingActionCount).toBe(0);
    expect(r.storage.getItem("bzn.pending-actions")).toBeNull();

    // Lần mở sau nữa: không còn gì để gửi.
    const third = r.make();
    expect(third.pendingActionCount).toBe(0);
    second.stop();
  });

  it("app tắt giữa lúc lệnh đã tới server: mở lại gửi lại, server dedupe (chạy một lần)", async () => {
    const r = makeRig();
    const first = await ready(r);
    r.a.failNext(OP_PLACE_BET, { kind: "executeThenUnknown" });
    first.sendAction(OP_PLACE_BET, ROOM, betBody("act-1", 100), "act-1").catch(() => {});
    await tick(1); // lệnh đã chạy ở server, client chưa kịp nhận kết quả dứt khoát
    expect(r.net.world.executions.get("act-1")).toBe(1);
    first.stop();
    const second = r.make();
    second.start();
    await tick(2000);
    expect(second.pendingActionCount).toBe(0);
    expect(r.net.world.executions.get("act-1")).toBe(1);
    expect(r.net.world.balance(USER, Currency.VIN)?.amount).toBe(BigInt(900));
    second.stop();
  });

  it("gửi lại theo thứ tự tạo lệnh sau khi nối lại", async () => {
    const r = makeRig();
    r.a.up = false;
    r.b.up = false;
    const conn = r.make();
    conn.start();
    await tick(10);
    for (const id of ["a1", "a2", "a3"]) conn.sendAction(OP_PLACE_BET, ROOM, betBody(id, 1), id).catch(() => {});
    r.net.world.set(USER, Currency.VIN, 1000, false);
    r.a.restart();
    r.b.restart();
    await tick(3000);
    const ids = r.net.world.commandLog
      .filter((c) => c.op === OP_PLACE_BET)
      .map((c) => dec.decode(c.body).split("|")[0]);
    expect(ids).toEqual(["a1", "a2", "a3"]);
    expect(conn.pendingActionCount).toBe(0);
    conn.stop();
  });
});

describe("PendingActionStore", () => {
  it("dữ liệu hỏng được giữ lại ở khoá .corrupt, không mất lặng lẽ", () => {
    const storage = new MemoryStorage();
    storage.setItem("k", "{not json");
    const store = new PendingActionStore(storage, "k");
    expect(store.size).toBe(0);
    expect(store.loadError).toBeDefined();
    expect(storage.getItem("k.corrupt")).toBe("{not json");
  });

  it("khứ hồi qua storage giữ nguyên byte của thân, room 64 bit và thứ tự", () => {
    const storage = new MemoryStorage();
    const a = new PendingActionStore(storage, "k");
    const body = new Uint8Array([0, 1, 255, 128]);
    a.add({ actionId: "x", op: 2010, room: BigInt("18446744073709551615"), body, createdAt: 5 });
    a.add({ actionId: "y", op: 2011, room: BigInt(1), body: new Uint8Array(), createdAt: 6 });
    const b = new PendingActionStore(storage, "k");
    expect(b.list().map((x) => x.actionId)).toEqual(["x", "y"]);
    expect(b.get("x")?.room).toBe(BigInt("18446744073709551615"));
    expect([...(b.get("x")?.body ?? [])]).toEqual([0, 1, 255, 128]);
    expect(b.remove("x")).toBe(true);
    expect(b.remove("x")).toBe(false);
  });
});
