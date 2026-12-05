import { create } from "@bufbuild/protobuf";
import { BalanceSchema, Currency } from "@bzn/protocol";
import { BalanceStore, bindConnection, RoomStore, SessionStore } from "@bzn/state";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { OP_ROOM_EVENT } from "./support/fake-gateway.js";
import { makeRig, tick } from "./support/rig.js";

// T-S4-1 và T-S4-2 trên gateway giả bằng TypeScript (mô phỏng gateway Java). Bản chạy trên gateway Java THẬT
// nằm ở test-integration/.

const USER = BigInt(42);
const ROOM = BigInt(7);
const dec = new TextDecoder();

beforeEach(() => {
  vi.useFakeTimers();
});
afterEach(() => {
  vi.useRealTimers();
});

function stores() {
  const balances = new BalanceStore();
  const session = new SessionStore();
  const rooms = new RoomStore<string>((body) => {
    const [v, text] = dec.decode(body).split("|") as [string, string];
    return { version: BigInt(v), event: text };
  });
  return { balances, session, rooms };
}

describe("T-S4-1: mất khả năng phát lại ở sảnh, không giao dịch thêm, nối lại thì số dư đúng", () => {
  it.each([
    { name: "đổi gateway, đi thẳng AUTH", tryResumeOnOtherGateway: false },
    { name: "đổi gateway, thử RESUME bị RESUME_FAILED rồi AUTH trên cùng socket", tryResumeOnOtherGateway: true },
  ])("$name", async ({ tryResumeOnOtherGateway }) => {
    const r = makeRig();
    r.net.world.set(USER, Currency.VIN, 1000, false);
    r.net.world.set(USER, Currency.XU, 50, false);
    const conn = r.make({ tryResumeOnOtherGateway });
    const s = stores();
    bindConnection(conn, { ...s, roomEventOps: [OP_ROOM_EVENT] });
    let balanceEventsAfterOutage = 0;
    conn.start();
    await tick();
    await conn.joinRoom(ROOM);
    r.net.world.publishRoomEvent(ROOM, "x");
    r.net.world.set(USER, Currency.VIN, 1100); // sự kiện tới bình thường
    await tick();
    expect(s.balances.current(Currency.VIN)).toMatchObject({
      amount: BigInt(1100),
      version: BigInt(2),
      needsSync: false,
    });
    expect(s.session.online.get()).toBe(true);

    // Gateway A chết. Trong lúc mất kết nối số dư đổi hai lần: lần 1 có sự kiện nhưng không ai nghe, lần 2 KHÔNG có sự kiện.
    r.a.abort();
    await tick(1);
    expect(s.session.status.get()).toBe("backoff");
    expect(s.balances.needsSync.get()).toBe(true);
    expect(s.balances.current(Currency.VIN)?.amount).toBe(BigInt(1100)); // vẫn hiện giá trị cũ, đánh dấu cần đồng bộ
    r.net.world.set(USER, Currency.VIN, 1300, true);
    r.net.world.set(USER, Currency.VIN, 1500, false);
    r.net.world.set(USER, Currency.XU, 9, false);
    r.net.world.publishRoomEvent(ROOM, "lỡ-1");
    r.net.world.publishRoomEvent(ROOM, "lỡ-2");
    conn.on("balance", () => balanceEventsAfterOutage++);

    // Từ đây không còn giao dịch nào nữa. Client nối lại (A chết nên sang B).
    await tick(3000);
    expect(conn.state).toBe("ready");
    expect(conn.currentUrl).toBe("ws://gw-b.test/ws");
    expect(r.b.resumeAttempts).toBe(tryResumeOnOtherGateway ? 1 : 0);
    expect(balanceEventsAfterOutage).toBe(0); // không sự kiện nào, thuần nhờ đồng bộ lại
    expect(s.balances.current(Currency.VIN)).toMatchObject({
      amount: BigInt(1500),
      version: BigInt(4),
      needsSync: false,
    });
    expect(s.balances.current(Currency.XU)).toMatchObject({ amount: BigInt(9), version: BigInt(2), needsSync: false });
    expect(s.balances.needsSync.get()).toBe(false);
    expect(s.rooms.current(ROOM)?.version).toBe(BigInt(3));
    expect(s.rooms.needsSync.get()).toBe(false);
    expect(s.session.online.get()).toBe(true);
    conn.stop();
  });

  it("rớt rồi nối lại cùng gateway và RESUME thành công: giữ nguyên, cờ cần đồng bộ được xoá, không lấy lại số dư", async () => {
    const r = makeRig();
    r.net.world.set(USER, Currency.VIN, 1000, false);
    const conn = r.make();
    const s = stores();
    bindConnection(conn, { ...s });
    conn.start();
    await tick();
    r.a.dropConnections();
    await tick(1);
    expect(s.balances.needsSync.get()).toBe(true);
    r.net.world.set(USER, Currency.VIN, 1234, true); // gateway giữ sự kiện trong bộ đệm resume
    await tick(1000);
    expect(s.balances.current(Currency.VIN)).toMatchObject({ amount: BigInt(1234), needsSync: false });
    expect(r.a.received.filter((x) => x.op === 1000)).toHaveLength(1); // BALANCES_GET chỉ lúc đầu
    conn.stop();
  });
});

describe("T-S4-2: VIN và XU xen kẽ trên cùng tài khoản, hai kho không lẫn nhau", () => {
  it("version độc lập, sự kiện cũ của một loại tới sau sự kiện mới của loại kia, ảnh chụp xen giữa", async () => {
    const r = makeRig();
    const conn = r.make();
    const s = stores();
    bindConnection(conn, { ...s });
    conn.start();
    await tick();
    const w = r.net.world;
    // Dãy version độc lập: VIN chạy tới 5 trong khi XU mới tới 2.
    w.set(USER, Currency.VIN, 100); // VIN v1
    w.set(USER, Currency.VIN, 110); // VIN v2
    w.set(USER, Currency.XU, 10); // XU v1
    w.set(USER, Currency.VIN, 120); // VIN v3
    w.set(USER, Currency.VIN, 130); // VIN v4
    w.set(USER, Currency.XU, 20); // XU v2
    w.set(USER, Currency.VIN, 140); // VIN v5
    await tick();
    expect(s.balances.current(Currency.VIN)).toMatchObject({ amount: BigInt(140), version: BigInt(5) });
    expect(s.balances.current(Currency.XU)).toMatchObject({ amount: BigInt(20), version: BigInt(2) });

    // Sự kiện cũ của XU (v1) tới SAU sự kiện mới của VIN (v5) và sau XU v2: bị bỏ, VIN không bị ảnh hưởng.
    w.publishBalance(
      USER,
      create(BalanceSchema, { currency: Currency.XU, amount: BigInt(10), epoch: BigInt(1), version: BigInt(1) }),
    );
    // Sự kiện cũ của VIN (v3) tới sau XU v2: bị bỏ.
    w.publishBalance(
      USER,
      create(BalanceSchema, { currency: Currency.VIN, amount: BigInt(120), epoch: BigInt(1), version: BigInt(3) }),
    );
    // Version XU (1) nhỏ hơn version VIN (5) nhưng vẫn là sự kiện MỚI nhất của XU nếu lớn hơn v2: nhận.
    w.set(USER, Currency.XU, 30); // XU v3
    await tick();
    expect(s.balances.current(Currency.VIN)).toMatchObject({ amount: BigInt(140), version: BigInt(5) });
    expect(s.balances.current(Currency.XU)).toMatchObject({ amount: BigInt(30), version: BigInt(3) });

    // Ảnh chụp xen kẽ (trở lại tiền cảnh) có cả hai loại: không lẫn, không lùi.
    w.set(USER, Currency.VIN, 150, false); // VIN v6 (không sự kiện)
    await conn.onForeground();
    expect(s.balances.current(Currency.VIN)).toMatchObject({ amount: BigInt(150), version: BigInt(6) });
    expect(s.balances.current(Currency.XU)).toMatchObject({ amount: BigInt(30), version: BigInt(3) });
    expect(s.balances.all.get().map((e) => [e.currency, e.amount])).toEqual([
      [Currency.VIN, BigInt(150)],
      [Currency.XU, BigInt(30)],
    ]);
    expect(s.balances.needsSync.get()).toBe(false);
    conn.stop();
  });
});
