import { Currency, ErrorCode } from "@bzn/protocol";
import { BalanceStore, bindConnection, SessionStore } from "@bzn/state";
import { afterAll, beforeAll, describe, expect, it } from "vitest";
import { InsufficientFundsError } from "../src/index.js";
import { Harness, makeClient, waitFor } from "./support/harness.js";

// Các test không phá gateway nên dùng chung một harness: T-S4-2, RESUME thành công, và vài kiểm tra lỗi có kiểu.

let h: Harness;
beforeAll(async () => {
  h = await Harness.start();
}, 300_000);
afterAll(async () => {
  await h?.stop();
}, 120_000);

describe("trên gateway thật", () => {
  it("T-S4-2: VIN và XU xen kẽ, version độc lập, sự kiện cũ của một loại tới sau sự kiện mới của loại kia", async () => {
    const user = 4202;
    const { conn } = makeClient(h, user, [h.url("A")]);
    const balances = new BalanceStore();
    bindConnection(conn, { balances });
    conn.start();
    await conn.whenReady();
    await h.setBalance(user, "VIN", 100, true); // VIN v1
    await h.setBalance(user, "VIN", 110, true); // v2
    await h.setBalance(user, "XU", 10, true); // XU v1
    await h.setBalance(user, "VIN", 120, true); // v3
    await h.setBalance(user, "VIN", 130, true); // v4
    await h.setBalance(user, "XU", 20, true); // XU v2
    await h.setBalance(user, "VIN", 140, true); // v5
    await waitFor(
      "sự kiện đủ",
      () =>
        balances.current(Currency.VIN)?.version === BigInt(5) && balances.current(Currency.XU)?.version === BigInt(2),
    );
    expect(balances.current(Currency.VIN)?.amount).toBe(BigInt(140));
    expect(balances.current(Currency.XU)?.amount).toBe(BigInt(20));

    // Sự kiện cũ (XU v1, VIN v3) tới sau sự kiện mới của loại kia: bị bỏ, không lẫn.
    await h.publishRawBalance(user, "XU", 10, 1, 1);
    await h.publishRawBalance(user, "VIN", 120, 1, 3);
    await h.setBalance(user, "XU", 30, true); // XU v3 (sự kiện mới nhất, đi sau hai sự kiện cũ)
    await waitFor("XU v3", () => balances.current(Currency.XU)?.version === BigInt(3));
    expect(balances.current(Currency.VIN)).toMatchObject({ amount: BigInt(140), version: BigInt(5) });
    expect(balances.current(Currency.XU)).toMatchObject({ amount: BigInt(30), version: BigInt(3) });

    // Ảnh chụp xen kẽ (trở lại tiền cảnh): VIN đổi không sự kiện, cả hai loại về đúng.
    await h.setBalance(user, "VIN", 150, false);
    await conn.onForeground();
    expect(balances.current(Currency.VIN)).toMatchObject({ amount: BigInt(150), version: BigInt(6) });
    expect(balances.current(Currency.XU)).toMatchObject({ amount: BigInt(30), version: BigInt(3) });
    expect(balances.all.get().map((e) => e.currency)).toEqual([Currency.VIN, Currency.XU]);
    conn.stop();
  });

  it("RESUME thành công: rớt socket ngắn, nhận đúng các sự kiện lỡ theo thứ tự, không trùng, không đồng bộ lại", async () => {
    const user = 4203;
    const room = 12;
    await h.setBalance(user, "VIN", 1000, false);
    const { conn, gate } = makeClient(h, user, [h.url("A")]);
    const balances = new BalanceStore();
    const session = new SessionStore();
    bindConnection(conn, { balances, session });
    const log: string[] = [];
    const seqs: bigint[] = [];
    conn.on("resynced", (e) => log.push(`resynced:${e.reason}`));
    conn.on("resumed", () => log.push("resumed"));
    conn.on("resumeFailed", () => log.push("resumeFailed"));
    const amounts: string[] = [];
    conn.on("balance", (e) => amounts.push(`${e.balance.currency}:${e.balance.amount}:${e.balance.version}`));
    conn.subscribe(2101, (e) => seqs.push(e.seq));
    conn.start();
    await conn.whenReady();
    await conn.joinRoom(room);
    await h.setBalance(user, "VIN", 1100, true);
    await h.roomEvent(room, "a");
    await waitFor("sự kiện đầu", () => seqs.length === 1 && amounts.length === 1);
    const sessionBefore = conn.sessionId;

    // Rớt socket (gateway và phiên vẫn sống). Giữ client ngoài một lúc để sự kiện đi vào bộ đệm resume.
    gate.block(h.url("A"));
    gate.dropCurrent();
    await waitFor("mất kết nối", () => balances.needsSync.get());
    await h.setBalance(user, "VIN", 1200, true);
    await h.setBalance(user, "XU", 7, true);
    await h.roomEvent(room, "b");
    await h.roomEvent(room, "c");
    await h.setBalance(user, "VIN", 1300, true);
    gate.unblock(h.url("A"));
    await waitFor("nối lại", () => conn.state === "ready" && !balances.needsSync.get());
    await h.roomEvent(room, "d"); // sự kiện mới sau resume, tiếp nối seq
    await waitFor("sự kiện sau resume", () => seqs.length === 4);

    expect(log).toEqual(["resynced:connect", "resumed"]); // không đồng bộ lại, không RESUME_FAILED
    expect(conn.sessionId).toBe(sessionBefore); // cùng phiên
    expect(amounts).toEqual(["1:1100:2", "1:1200:3", "2:7:1", "1:1300:4"]); // đúng và đủ, theo thứ tự, không trùng
    expect(seqs.map(Number)).toEqual([2, 5, 6, 8]); // seq phiên liên tục: 1=VIN, 2=a, 3=VIN, 4=XU, 5=b, 6=c, 7=VIN, 8=d
    expect(balances.current(Currency.VIN)).toMatchObject({
      amount: BigInt(1300),
      version: BigInt(4),
      needsSync: false,
    });
    expect(balances.current(Currency.XU)).toMatchObject({ amount: BigInt(7), version: BigInt(1), needsSync: false });
    conn.stop();
  });

  it("lỗi nghiệp vụ có kiểu qua gateway thật; hết giờ lệnh đổi trạng thái là OUTCOME_UNKNOWN và lệnh vẫn nằm trong kho lưu bền", async () => {
    const user = 4204;
    const room = 13;
    const { conn, storage } = makeClient(h, user, [h.url("A")]);
    conn.start();
    await conn.whenReady();
    await conn.joinRoom(room);
    // FakeRoom op 2002: INSUFFICIENT_FUNDS.
    const err = await conn.request(2002, new Uint8Array(), { room }).catch((e) => e);
    expect(err).toBeInstanceOf(InsufficientFundsError);
    expect(err.code).toBe(ErrorCode.INSUFFICIENT_FUNDS);
    // FakeRoom op 2999 không trả lời: gateway hết giờ (1,5 giây) và trả OUTCOME_UNKNOWN; lệnh phải ở lại trong kho.
    const settled: string[] = [];
    conn.on("actionSettled", (e) => settled.push(e.actionId));
    conn.sendAction(2999, room, new TextEncoder().encode("act-silent"), "act-silent").catch(() => {});
    await new Promise((r) => setTimeout(r, 2500));
    expect(settled).toEqual([]);
    expect(conn.pendingActionCount).toBe(1);
    // Kho tách theo môi trường + tài khoản đã xác thực (C0): khoá `bzn.pending.<môi trường>.<userId>`.
    expect(storage.getItem(`bzn.pending.it-harness.${user}`)).toContain("act-silent");
    conn.stop();
    // Khởi động lại app: Connection mới cùng storage thấy lại lệnh sau khi xác thực (trước đó chưa biết tài khoản).
    const again = makeClient(h, user, [h.url("A")], {}, { storage });
    expect(again.conn.pendingActionCount).toBe(0);
    again.conn.start();
    await again.conn.whenReady();
    expect(again.conn.pendingActionCount).toBe(1);
    again.conn.stop();
  });

  it("đồng hồ server: độ lệch ước lượng so với Date.now của máy (cùng máy nên xấp xỉ 0)", async () => {
    const { conn } = makeClient(h, 4205, [h.url("A")]);
    conn.start();
    await conn.whenReady();
    expect(Math.abs(conn.clockOffsetMs)).toBeLessThan(50);
    expect(conn.clockRttMs).toBeDefined();
    conn.stop();
  });
});
