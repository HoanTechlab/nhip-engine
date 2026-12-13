import { Currency } from "@bzn/protocol";
import { BalanceStore, bindConnection, RoomStore } from "@bzn/state";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import {
  AccountChangedError,
  type ActionSettled,
  ClosedError,
  type KeyValueStorage,
  NotConnectedError,
  PendingActionStore,
  type PendingOwner,
  PersistError,
  pendingActionsKey,
} from "../src/index.js";
import { betBody, OP_PLACE_BET } from "./support/fake-gateway.js";
import { makeRig, tick } from "./support/rig.js";

// T-ACCOUNT (C0, ENGINE-1.0-PLAN): kho lệnh chờ tách theo môi trường + tài khoản đã xác thực. Hai tài khoản trên
// cùng máy dùng chung một storage; người sau không thấy, không gửi lệnh của người trước; người trước quay lại thì nhận
// đúng biên nhận gốc; số dư VIN/XU đúng tới từng đơn vị kể cả khi lớn hơn 2^53.

const A = BigInt(42);
const B = BigInt(43);
const ROOM = BigInt(7);
const OWNER_A: PendingOwner = { environment: "test", userId: A };
const KEY_A = pendingActionsKey("bzn.pending", OWNER_A);
const KEY_B = pendingActionsKey("bzn.pending", { environment: "test", userId: B });
const dec = new TextDecoder();

/** Số không biểu diễn đúng bằng Number: nếu đâu đó đi qua Number thì kết quả lệch. */
const A_VIN = BigInt("27021597764222979"); // 3·2^53 + 3
const A_BET = BigInt("9007199254740993"); // 2^53 + 1
const A_VIN_AFTER = BigInt("18014398509481986"); // 2^54 + 2
const A_XU = BigInt("9007199254740995"); // 2^53 + 3

beforeEach(() => {
  vi.useFakeTimers();
});
afterEach(() => {
  vi.useRealTimers();
});

function idOf(body: Uint8Array): string {
  return dec.decode(body).split("|")[0] ?? "";
}

function storedIds(storage: KeyValueStorage, key: string): string[] {
  const raw = storage.getItem(key);
  if (!raw) return [];
  return (JSON.parse(raw) as { actions: { id: string }[] }).actions.map((a) => a.id);
}

function hex(bytes: Uint8Array): string {
  return [...bytes].map((b) => b.toString(16).padStart(2, "0")).join("");
}

describe("T-ACCOUNT: hai tài khoản trên cùng máy", () => {
  it("A mất phản hồi rồi tắt app; B đăng nhập cùng máy không thấy, không gửi lệnh của A; A quay lại nhận biên nhận gốc", async () => {
    const r = makeRig();
    const world = r.net.world;
    world.set(A, Currency.VIN, A_VIN, false);
    world.set(A, Currency.XU, A_XU, false);
    world.set(B, Currency.VIN, BigInt(500), false);
    world.set(B, Currency.XU, BigInt(7), false);
    // Một kho hiển thị dùng chung qua ba lần đăng nhập: kiểm cả trường hợp app giữ kho trong bộ nhớ.
    const balances = new BalanceStore();

    // --- A đặt cược; server đã trừ tiền nhưng phản hồi mất trên đường về; app bị tắt.
    const appA = r.make();
    bindConnection(appA, { balances });
    appA.start();
    await tick();
    expect(appA.state).toBe("ready");
    expect(balances.current(Currency.VIN)?.amount).toBe(A_VIN);
    r.a.failNext(OP_PLACE_BET, { kind: "executeThenSilent" });
    const lost = appA.sendAction(OP_PLACE_BET, ROOM, betBody("bet-a", A_BET), "bet-a");
    const lostAssertion = expect(lost).rejects.toBeInstanceOf(ClosedError);
    await tick(10);
    expect(world.executions.get("bet-a")).toBe(1);
    expect(appA.pendingActionCount).toBe(1);
    expect(balances.current(Currency.VIN)?.amount).toBe(A_VIN_AFTER); // sự kiện số dư đã tới, biên nhận thì chưa
    appA.stop();
    await lostAssertion;
    expect(storedIds(r.storage, KEY_A)).toEqual(["bet-a"]);

    // --- B đăng nhập trên cùng máy, cùng storage.
    const appB = r.make({ getToken: async () => "jwt:43" });
    bindConnection(appB, { balances });
    const settledB: ActionSettled[] = [];
    appB.on("actionSettled", (e) => settledB.push(e));
    expect(appB.pendingActionCount).toBe(0); // chưa xác thực: chưa biết là ai, không đọc kho của ai
    appB.start();
    await tick(2000);
    expect(appB.state).toBe("ready");
    expect(appB.pendingOwner).toEqual({ environment: "test", userId: B });
    expect(appB.pendingActionCount).toBe(0);
    expect(appB.pendingActions()).toEqual([]);
    expect(settledB).toEqual([]);
    // B thấy số dư của B (ảnh chụp version 1 không bị coi là cũ so với version 2 của A).
    expect(balances.account).toBe(B);
    expect(balances.current(Currency.VIN)).toMatchObject({ amount: BigInt(500), needsSync: false });
    expect(balances.current(Currency.XU)).toMatchObject({ amount: BigInt(7), needsSync: false });
    // B đặt cược của mình: vào kho của B, chạy trên phiên của B.
    const replyB = appB.sendAction(OP_PLACE_BET, ROOM, betBody("bet-b", 100), "bet-b");
    await tick(10);
    expect(dec.decode((await replyB).body)).toBe("OK:bet-b");
    expect(balances.current(Currency.VIN)?.amount).toBe(BigInt(400));
    expect(storedIds(r.storage, KEY_A)).toEqual(["bet-a"]); // kho của A không bị đụng
    expect(r.storage.getItem(KEY_B)).toBeNull();
    appB.stop();

    // --- A quay lại: lệnh cũ được gửi lại đúng actionId, server chống trùng, A nhận biên nhận gốc.
    const appA2 = r.make();
    bindConnection(appA2, { balances });
    const settledA: ActionSettled[] = [];
    appA2.on("actionSettled", (e) => settledA.push(e));
    appA2.start();
    await tick(2000);
    expect(appA2.pendingOwner).toEqual(OWNER_A);
    expect(settledA).toHaveLength(1);
    expect(settledA[0]).toMatchObject({ actionId: "bet-a", ok: true });
    expect(settledA[0]?.reply?.body).toEqual(world.results.get("bet-a"));
    expect(dec.decode(settledA[0]?.reply?.body ?? new Uint8Array())).toBe("OK:bet-a");
    expect(world.executions.get("bet-a")).toBe(1);
    expect(appA2.pendingActionCount).toBe(0);
    expect(r.storage.getItem(KEY_A)).toBeNull();
    expect(balances.account).toBe(A);
    expect(balances.current(Currency.VIN)).toMatchObject({ amount: A_VIN_AFTER, needsSync: false });
    expect(balances.current(Currency.XU)).toMatchObject({ amount: A_XU, needsSync: false });
    expect(world.balance(A, Currency.VIN)?.amount).toBe(A_VIN_AFTER);
    expect(world.balance(B, Currency.VIN)?.amount).toBe(BigInt(400));

    // Mỗi lệnh chỉ đi trên phiên của chủ nó: bet-a hai lần (gốc + gửi lại) trên phiên A, bet-b một lần trên phiên B.
    const sent = world.commandLog.map((c) => `${idOf(c.body)}@${c.user}`);
    expect(sent).toEqual(["bet-a@42", "bet-b@43", "bet-a@42"]);
    appA2.stop();
  });

  it("đổi người dùng trên cùng Connection bằng signOut: phản hồi muộn của phiên A không chạm kho của B, A quay lại vẫn nhận biên nhận", async () => {
    const r = makeRig();
    const world = r.net.world;
    world.set(A, Currency.VIN, 1000, false);
    world.set(B, Currency.VIN, 500, false);
    let token = "jwt:42";
    const conn = r.make({ getToken: async () => token });
    const balances = new BalanceStore();
    const rooms = new RoomStore<Uint8Array>((body) => ({ version: BigInt(body[0] ?? 0), event: body }));
    bindConnection(conn, { balances, rooms });
    const settled: ActionSettled[] = [];
    conn.on("actionSettled", (e) => settled.push(e));
    const signedOut: (bigint | undefined)[] = [];
    conn.on("signedOut", (e) => signedOut.push(e.userId));
    conn.start();
    await tick();
    await conn.joinRoom(ROOM);
    expect(rooms.current(ROOM)).toBeDefined();

    // Từ đây mỗi khung đi mất 200 ms: lệnh của A tới server và chạy, phản hồi còn trên đường thì A đăng xuất.
    r.net.latencyMs = 200;
    const pA = conn.sendAction(OP_PLACE_BET, ROOM, betBody("bet-a", 100), "bet-a");
    const pAAssertion = expect(pA).rejects.toBeInstanceOf(AccountChangedError);
    await tick(250);
    expect(world.executions.get("bet-a")).toBe(1);
    conn.signOut();
    token = "jwt:43";
    await pAAssertion;
    expect(signedOut).toEqual([A]);
    expect(conn.state).toBe("stopped");
    expect(conn.pendingOwner).toBeUndefined();
    expect(conn.pendingActionCount).toBe(0);
    expect(conn.joinedRooms).toEqual([]);
    expect(balances.account).toBeUndefined();
    expect(balances.current(Currency.VIN)).toBeUndefined();
    expect(rooms.current(ROOM)).toBeUndefined();
    await expect(conn.sendAction(OP_PLACE_BET, ROOM, betBody("bet-x", 1), "bet-x")).rejects.toBeInstanceOf(ClosedError);

    // B đăng nhập: AUTH mới (không RESUME phiên của A); trước khi xác thực xong không nhận lệnh nào.
    const resumesBefore = r.a.resumeAttempts + r.b.resumeAttempts;
    conn.start();
    await expect(conn.sendAction(OP_PLACE_BET, ROOM, betBody("bet-x", 1), "bet-x")).rejects.toBeInstanceOf(
      NotConnectedError,
    );
    await tick(5000); // phản hồi muộn của bet-a tới socket cũ đã đóng: bị bỏ
    expect(conn.state).toBe("ready");
    expect(r.a.resumeAttempts + r.b.resumeAttempts).toBe(resumesBefore);
    expect(conn.pendingOwner).toEqual({ environment: "test", userId: B });
    expect(settled).toEqual([]);
    expect(storedIds(r.storage, KEY_A)).toEqual(["bet-a"]);
    expect(r.storage.getItem(KEY_B)).toBeNull();
    expect(conn.joinedRooms).toEqual([]); // không vào lại phòng của A bằng tài khoản B
    expect(balances.account).toBe(B);
    expect(balances.current(Currency.VIN)?.amount).toBe(BigInt(500));
    expect(world.commandLog.map((c) => `${idOf(c.body)}@${c.user}`)).toEqual(["bet-a@42"]);

    // A đăng nhập lại trên cùng Connection: bet-a được gửi lại, server chống trùng, A nhận biên nhận gốc.
    conn.signOut();
    token = "jwt:42";
    conn.start();
    await tick(5000);
    expect(conn.pendingOwner).toEqual(OWNER_A);
    expect(settled).toHaveLength(1);
    expect(settled[0]).toMatchObject({ actionId: "bet-a", ok: true });
    expect(dec.decode(settled[0]?.reply?.body ?? new Uint8Array())).toBe("OK:bet-a");
    expect(world.executions.get("bet-a")).toBe(1);
    expect(r.storage.getItem(KEY_A)).toBeNull();
    expect(balances.current(Currency.VIN)?.amount).toBe(BigInt(900));
    expect(signedOut).toEqual([A, B]);
    conn.stop();
  });

  it("token đổi sang B mà app không gọi signOut: khi phiên A mất và AUTH ra B, lệnh của A bị từ chối AccountChangedError và ở lại kho A", async () => {
    const r = makeRig();
    const world = r.net.world;
    world.set(A, Currency.VIN, 1000, false);
    world.set(B, Currency.VIN, 500, false);
    let token = "jwt:42";
    const conn = r.make({ getToken: async () => token });
    const balances = new BalanceStore();
    bindConnection(conn, { balances });
    conn.start();
    await tick();
    await conn.joinRoom(ROOM);
    r.a.failNext(OP_PLACE_BET, { kind: "silent" });
    const pA = conn.sendAction(OP_PLACE_BET, ROOM, betBody("bet-a", 100), "bet-a");
    const pAAssertion = expect(pA).rejects.toBeInstanceOf(AccountChangedError);
    await tick(10);
    token = "jwt:43";
    // Gateway khởi động lại: phiên A mất, RESUME hỏng, AUTH bằng token hiện có (của B).
    r.a.abort();
    r.a.restart();
    await tick(5000);
    await pAAssertion;
    expect(conn.state).toBe("ready");
    expect(conn.pendingOwner).toEqual({ environment: "test", userId: B });
    expect(conn.pendingActionCount).toBe(0);
    expect(conn.joinedRooms).toEqual([]);
    expect(storedIds(r.storage, KEY_A)).toEqual(["bet-a"]);
    expect(world.commandLog.filter((c) => c.user === B)).toEqual([]);
    expect(balances.account).toBe(B);
    expect(balances.current(Currency.VIN)?.amount).toBe(BigInt(500));
    conn.stop();
  });

  it("B hết dung lượng kho: lệnh của B bị từ chối PersistError và không gửi; lệnh của A nguyên vẹn", async () => {
    const r = makeRig();
    const world = r.net.world;
    world.set(B, Currency.VIN, 500, false);
    // A để lại một lệnh chờ từ lần trước.
    const seeded = new PendingActionStore(r.storage, KEY_A, OWNER_A);
    seeded.add({ actionId: "bet-a", op: OP_PLACE_BET, room: ROOM, body: betBody("bet-a", 100), createdAt: 1 });
    const rawA = r.storage.getItem(KEY_A);
    let full = false;
    const storage: KeyValueStorage = {
      getItem: (k) => r.storage.getItem(k),
      setItem: (k, v) => {
        if (full) throw new Error("QuotaExceededError");
        r.storage.setItem(k, v);
      },
      removeItem: (k) => r.storage.removeItem(k),
    };
    const appB = r.make({ storage, getToken: async () => "jwt:43" });
    appB.start();
    await tick();
    expect(appB.state).toBe("ready");
    full = true;
    await expect(appB.sendAction(OP_PLACE_BET, ROOM, betBody("bet-b", 1), "bet-b")).rejects.toBeInstanceOf(
      PersistError,
    );
    await tick(5000);
    expect(world.commandLog).toEqual([]);
    expect(appB.pendingActionCount).toBe(0);
    expect(r.storage.getItem(KEY_B)).toBeNull();
    expect(r.storage.getItem(KEY_A)).toBe(rawA);
    appB.stop();
  });

  it("cùng userId nhưng khác môi trường: lệnh chờ của môi trường kia không được gửi", async () => {
    const r = makeRig();
    const world = r.net.world;
    world.set(A, Currency.VIN, 1000, false);
    const staging = r.make({ environment: "staging" });
    staging.start();
    await tick();
    r.a.failNext(OP_PLACE_BET, { kind: "silent" });
    staging.sendAction(OP_PLACE_BET, ROOM, betBody("bet-staging", 100), "bet-staging").catch(() => {});
    await tick(10);
    staging.stop();
    const stagingKey = pendingActionsKey("bzn.pending", { environment: "staging", userId: A });
    expect(storedIds(r.storage, stagingKey)).toEqual(["bet-staging"]);

    const prod = r.make({ environment: "prod" });
    prod.start();
    await tick(2000);
    expect(prod.state).toBe("ready");
    expect(prod.pendingOwner).toEqual({ environment: "prod", userId: A });
    expect(prod.pendingActionCount).toBe(0);
    expect(world.commandLog).toHaveLength(1); // chỉ lần gửi gốc ở staging
    expect(storedIds(r.storage, stagingKey)).toEqual(["bet-staging"]);
    prod.stop();
  });

  it("sendAction trước lần xác thực đầu tiên: từ chối NotConnectedError, không lưu, không gửi", async () => {
    const r = makeRig();
    r.a.up = false;
    r.b.up = false;
    const conn = r.make();
    conn.start();
    await tick(100);
    await expect(conn.sendAction(OP_PLACE_BET, ROOM, betBody("bet-a", 1), "bet-a")).rejects.toBeInstanceOf(
      NotConnectedError,
    );
    expect(r.storage.getItem(KEY_A)).toBeNull();
    r.net.world.set(A, Currency.VIN, 1000, false);
    r.a.restart();
    r.b.restart();
    await tick(3000);
    expect(conn.state).toBe("ready");
    expect(r.net.world.commandLog).toEqual([]);
    expect(conn.pendingActionCount).toBe(0);
    conn.stop();
  });
});

describe("dữ liệu không chứng minh được chủ", () => {
  it("khoá cũ bzn.pending-actions (định dạng 1) bị cách ly ngay khi tạo Connection và không bao giờ được gửi", async () => {
    const r = makeRig();
    const raw = JSON.stringify({
      v: 1,
      actions: [{ id: "legacy-1", op: OP_PLACE_BET, room: "7", body: hex(betBody("legacy-1", 1)), at: 1 }],
    });
    r.storage.setItem("bzn.pending-actions", raw);
    const conn = r.make();
    const errors: string[] = [];
    conn.on("error", (e) => errors.push(e.where));
    expect(r.storage.getItem("bzn.pending-actions")).toBeNull();
    expect(JSON.parse(r.storage.getItem("bzn.pending-actions.corrupt") ?? "[]")[0].raw).toBe(raw);
    await tick();
    expect(errors).toEqual(["pending-actions"]); // báo sau khi app kịp đăng ký
    r.net.world.set(A, Currency.VIN, 1000, false);
    conn.start();
    await tick(2000);
    expect(conn.state).toBe("ready");
    expect(conn.pendingActionCount).toBe(0);
    expect(r.net.world.commandLog).toEqual([]);
    conn.stop();
  });

  it("khoá của A mà dữ liệu ghi chủ khác (sao chép, sửa tay): cách ly khi gắn tài khoản, báo lỗi, không gửi", async () => {
    const r = makeRig();
    const raw = JSON.stringify({
      v: 2,
      env: "prod",
      user: "42",
      actions: [{ id: "other", op: OP_PLACE_BET, room: "7", body: hex(betBody("other", 1)), at: 1 }],
    });
    r.storage.setItem(KEY_A, raw);
    r.net.world.set(A, Currency.VIN, 1000, false);
    const conn = r.make();
    const errors: string[] = [];
    conn.on("error", (e) => errors.push(e.where));
    conn.start();
    await tick(2000);
    expect(conn.state).toBe("ready");
    expect(errors).toEqual(["pending-actions"]);
    expect(conn.pendingActionCount).toBe(0);
    expect(r.storage.getItem(KEY_A)).toBeNull();
    expect(JSON.parse(r.storage.getItem(`${KEY_A}.corrupt`) ?? "[]")[0].raw).toBe(raw);
    expect(r.net.world.commandLog).toEqual([]);
    conn.stop();
  });

  it("environment rỗng: không tạo được Connection", () => {
    const r = makeRig();
    expect(() => r.make({ environment: " " })).toThrow(/environment/);
    expect(() => r.make({ environment: undefined as unknown as string })).toThrow(/environment/);
    expect(() => r.make({ environment: "prod\uD800" })).toThrow(/environment/);
  });
});
