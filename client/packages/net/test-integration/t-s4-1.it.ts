import { Currency } from "@bzn/protocol";
import { BalanceStore, bindConnection, RoomStore, SessionStore } from "@bzn/state";
import { afterAll, beforeAll, describe, expect, it } from "vitest";
import { Harness, makeClient, waitFor } from "./support/harness.js";

// T-S4-1 trên gateway Java THẬT: ở sảnh, gateway chết, số dư đổi (một lần có sự kiện nhưng không ai nghe, một lần
// không có sự kiện), không giao dịch thêm; nối lại sang gateway kia, RESUME thất bại, đồng bộ lại, số dư đúng.

const USER = 4201;
const ROOM = 11;
const dec = new TextDecoder();

let h: Harness;
beforeAll(async () => {
  h = await Harness.start();
}, 300_000);
afterAll(async () => {
  await h?.stop();
}, 120_000);

describe("T-S4-1 trên gateway thật", () => {
  it("gateway A chết ở sảnh, số dư đổi khi mất kết nối (có và không có sự kiện), nối B: RESUME_FAILED rồi đồng bộ lại cho số dư đúng", async () => {
    await h.setBalance(USER, "VIN", 1000, false); // v1
    await h.setBalance(USER, "XU", 50, false); // v1
    const A = h.url("A");
    const B = h.url("B");
    const { conn, gate } = makeClient(h, USER, [A, B], { tryResumeOnOtherGateway: true });
    const balances = new BalanceStore();
    const session = new SessionStore();
    const rooms = new RoomStore<string>((body) => {
      const [v, text] = dec.decode(body).split("|") as [string, string];
      return { version: BigInt(v), event: text };
    });
    bindConnection(conn, { balances, session, rooms, roomEventOps: [2101] });
    const log: string[] = [];
    conn.on("resumeFailed", (e) => log.push(`resumeFailed:${e.reason}`));
    conn.on("resynced", (e) => log.push(`resynced:${e.reason}`));
    conn.on("disconnected", (e) => log.push(`disconnected:${e.reason}`));
    conn.start();
    await conn.whenReady();
    await conn.joinRoom(ROOM);
    await h.roomEvent(ROOM, "x"); // phòng v1
    await h.setBalance(USER, "VIN", 1100, true); // v2, có sự kiện
    await waitFor(
      "sự kiện tới",
      () => balances.current(Currency.VIN)?.amount === BigInt(1100) && rooms.current(ROOM)?.version === BigInt(1),
    );
    expect(conn.currentUrl).toBe(A);
    expect(log).toEqual(["resynced:connect"]);

    // Chặn B để client chưa nối được trong lúc ta đổi số dư; rồi giết A không báo.
    gate.block(B);
    await h.abortGateway("A");
    await waitFor("mất kết nối", () => balances.needsSync.get());
    expect(balances.current(Currency.VIN)?.amount).toBe(BigInt(1100)); // vẫn hiện giá trị cũ, đánh dấu cần đồng bộ
    await h.setBalance(USER, "VIN", 1300, true); // v3: có sự kiện nhưng không ai nghe
    await h.setBalance(USER, "VIN", 1500, false); // v4: KHÔNG có sự kiện
    await h.setBalance(USER, "XU", 9, false); // XU v2: không có sự kiện
    await h.roomEvent(ROOM, "lỡ-1"); // phòng v2
    await h.roomEvent(ROOM, "lỡ-2"); // phòng v3

    // Từ đây không còn giao dịch nào. Mở B; client nối lại.
    let eventsAfter = 0;
    conn.on("balance", () => eventsAfter++);
    gate.unblock(B);
    await waitFor("sẵn sàng ở B", () => conn.state === "ready" && conn.currentUrl === B && !balances.needsSync.get());

    expect(log).toContain("resumeFailed:rejected");
    expect(log.at(-1)).toBe("resynced:resume-failed");
    expect(eventsAfter).toBe(0); // số dư đúng thuần nhờ đồng bộ lại, không nhờ sự kiện
    expect(balances.current(Currency.VIN)).toMatchObject({
      amount: BigInt(1500),
      version: BigInt(4),
      epoch: BigInt(1),
      needsSync: false,
    });
    expect(balances.current(Currency.XU)).toMatchObject({ amount: BigInt(9), version: BigInt(2), needsSync: false });
    expect(rooms.current(ROOM)?.version).toBe(BigInt(3));
    expect(rooms.needsSync.get()).toBe(false);
    expect(session.online.get()).toBe(true);
    // Gateway B đã có đúng một phiên của user (AUTH trên cùng socket sau RESUME_FAILED).
    expect((await h.state()).B?.sessions).toBe(1);
    conn.stop();
  });
});
