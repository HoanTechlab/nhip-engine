import { describe, expect, it } from "vitest";
import { BalanceStore, type BindableConnection, bindConnection, RoomStore, SessionStore } from "../src/index.js";

/** Kết nối giả tối thiểu để thử việc nối kho; bản chạy thật với `Connection` nằm ở test của @bzn/net. */
class FakeConn implements BindableConnection {
  private readonly handlers = new Map<string, Set<(e: never) => void>>();
  private readonly subs = new Map<number, Set<(e: { room: bigint; body: Uint8Array }) => void>>();
  on(event: string, handler: (e: never) => void): () => void {
    const set = this.handlers.get(event) ?? new Set();
    this.handlers.set(event, set);
    set.add(handler);
    return () => set.delete(handler);
  }
  subscribe(op: number, handler: (e: { room: bigint; body: Uint8Array }) => void): () => void {
    const set = this.subs.get(op) ?? new Set();
    this.subs.set(op, set);
    set.add(handler);
    return () => set.delete(handler);
  }
  fire(event: string, payload: unknown): void {
    for (const h of this.handlers.get(event) ?? []) (h as (e: unknown) => void)(payload);
  }
  fireOp(op: number, room: bigint, body: Uint8Array): void {
    for (const h of this.subs.get(op) ?? []) h({ room, body });
  }
}

const b = (currency: number, amount: number, version: number) => ({
  currency,
  amount: BigInt(amount),
  epoch: BigInt(1),
  version: BigInt(version),
});

describe("bindConnection", () => {
  it("không xóa ví khi chỉ đồng bộ phòng và xóa giá trị cũ khi đổi người chơi", () => {
    const conn = new FakeConn();
    const balances = new BalanceStore();
    const off = bindConnection(conn as unknown as BindableConnection, { balances });
    conn.fire("authenticated", { userId: BigInt(42), sessionId: "s1" });
    conn.fire("balances", { balances: [b(1, 137, 2)] });
    conn.fire("disconnected", {});
    conn.fire("resynced", { balances: [], balancesSkipped: true, snapshots: [] });
    expect(balances.current(1)?.amount).toBe(BigInt(137));
    expect(balances.needsSync.get()).toBe(true);
    conn.fire("authenticated", { userId: BigInt(43), sessionId: "s2" });
    expect(balances.current(1)).toBeUndefined();
    off();
  });

  it("nối sự kiện, mất kết nối, resumed, resynced, balances và trạng thái vào kho", () => {
    const conn = new FakeConn();
    const balances = new BalanceStore();
    const session = new SessionStore();
    const rooms = new RoomStore<string>((body) => ({ version: BigInt(body[0] ?? 0), event: "e" }));
    const off = bindConnection(conn as unknown as BindableConnection, {
      balances,
      rooms,
      session,
      roomEventOps: [2101],
    });

    conn.fire("state", { state: "ready" });
    conn.fire("authenticated", { userId: BigInt(42), sessionId: "s1" });
    expect(session.online.get()).toBe(true);
    expect(session.userId.get()).toBe(BigInt(42));

    conn.fire("resynced", {
      balances: [b(1, 100, 1), b(2, 5, 1)],
      snapshots: [{ roomId: BigInt(7), version: BigInt(1), state: new Uint8Array() }],
    });
    conn.fire("balance", { balance: b(1, 90, 2) });
    expect(balances.current(1)?.amount).toBe(BigInt(90));

    conn.fire("disconnected", {});
    expect(balances.needsSync.get()).toBe(true);
    expect(rooms.needsSync.get()).toBe(true);
    conn.fire("resumed", {});
    expect(balances.needsSync.get()).toBe(false);
    expect(rooms.needsSync.get()).toBe(false);

    conn.fire("disconnected", {});
    conn.fire("balances", { balances: [b(1, 80, 3), b(2, 5, 1)] });
    expect(balances.needsSync.get()).toBe(false);

    // Phòng vẫn cần đồng bộ (BALANCES_GET không phải ảnh chụp phòng): sự kiện được giữ, không áp lên trạng thái cũ.
    conn.fireOp(2101, BigInt(7), new Uint8Array([5]));
    expect(rooms.current(7)?.version).toBe(BigInt(1));
    expect(rooms.needsSync.get()).toBe(true);
    // Ảnh chụp v3 tới (cũ hơn sự kiện đang giữ): nhận, rồi phát sự kiện v5 đang giữ.
    conn.fire("resynced", {
      balances: [b(1, 80, 3)],
      snapshots: [{ roomId: BigInt(7), version: BigInt(3), state: new Uint8Array() }],
    });
    expect(rooms.current(7)?.version).toBe(BigInt(5));
    expect(rooms.needsSync.get()).toBe(false);

    // Resume thành công nhưng còn nợ đồng bộ lại: chưa xoá cờ; `resynced` mới xoá.
    conn.fire("gap", {});
    expect(balances.needsSync.get()).toBe(true);
    conn.fire("resumed", { resyncPending: true });
    expect(balances.needsSync.get()).toBe(true);
    conn.fire("resynced", { balances: [b(1, 80, 3), b(2, 5, 1)], snapshots: [], failedRooms: [BigInt(7)] });
    expect(balances.needsSync.get()).toBe(false);
    expect(rooms.current(7)).toBeUndefined(); // không vào lại được: bỏ khỏi kho

    conn.fire("state", { state: "stopped" });
    expect(balances.needsSync.get()).toBe(true);

    off();
    conn.fire("balance", { balance: b(1, 1, 99) });
    expect(balances.current(1)?.amount).toBe(BigInt(80));
  });

  it("authenticated đổi tài khoản: bỏ số dư và phòng của người trước TRƯỚC ảnh chụp của người sau; signedOut bỏ hết", () => {
    const conn = new FakeConn();
    const balances = new BalanceStore();
    const session = new SessionStore();
    const rooms = new RoomStore<string>((body) => ({ version: BigInt(body[0] ?? 0), event: "e" }));
    bindConnection(conn as unknown as BindableConnection, { balances, rooms, session });

    conn.fire("authenticated", { userId: BigInt(42), sessionId: "s1" });
    conn.fire("resynced", {
      balances: [b(1, 1000, 9)],
      snapshots: [{ roomId: BigInt(7), version: BigInt(20), state: new Uint8Array() }],
    });
    expect(balances.current(1)?.amount).toBe(BigInt(1000));

    conn.fire("authenticated", { userId: BigInt(43), sessionId: "s2" });
    expect(balances.current(1)).toBeUndefined();
    expect(rooms.current(7)).toBeUndefined();
    conn.fire("resynced", { balances: [b(1, 500, 1)], snapshots: [] });
    expect(balances.current(1)).toMatchObject({ amount: BigInt(500), needsSync: false });
    expect(session.userId.get()).toBe(BigInt(43));

    conn.fire("signedOut", { userId: BigInt(43) });
    expect(balances.account).toBeUndefined();
    expect(balances.current(1)).toBeUndefined();
    expect(session.userId.get()).toBeUndefined();
  });
});
