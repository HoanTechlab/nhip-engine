import { protoInt64 } from "@bufbuild/protobuf";
import { Currency } from "@bzn/protocol";
import { BalanceStore, bindConnection } from "@bzn/state";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { betBody, OP_PLACE_BET, OP_ROOM_EVENT } from "./support/fake-gateway.js";
import { makeRig, tick } from "./support/rig.js";

// ADR-0015: protobuf-es chuyển int64 sang CHUỖI khi môi trường thiếu BigInt đầy đủ (ví dụ Safari 14), dù kiểu khai báo
// là bigint. File này chạy ở cả hai chế độ: mặc định (bigint thật) và `BUF_BIGINT_DISABLE=1` (giả lập chế độ chuỗi,
// script `test:int64-string`). Mọi khẳng định đi qua API của @bzn/net/@bzn/state, nên phải giống hệt nhau ở hai chế độ.

const USER = BigInt(42);
const ROOM = BigInt(7);

beforeEach(() => {
  vi.useFakeTimers();
});
afterEach(() => {
  vi.useRealTimers();
});

describe("int64 ở cả hai chế độ của protobuf-es", () => {
  it("chế độ chạy đúng như môi trường yêu cầu", () => {
    expect(protoInt64.supported).toBe(process.env.BUF_BIGINT_DISABLE !== "1");
  });

  it("kết nối, resync, sự kiện, seq, resume và lệnh đang chờ hoạt động như nhau", async () => {
    const r = makeRig();
    r.net.world.set(USER, Currency.VIN, 1000, false);
    r.net.world.set(USER, Currency.XU, 50, false);
    const conn = r.make();
    const balances = new BalanceStore();
    bindConnection(conn, { balances });
    const seqs: string[] = [];
    conn.subscribe(OP_ROOM_EVENT, (e) => seqs.push(String(e.seq)));
    conn.start();
    await tick();
    expect(balances.current(Currency.VIN)).toMatchObject({
      amount: BigInt(1000),
      version: BigInt(1),
      epoch: BigInt(1),
    });
    expect(balances.current(Currency.XU)?.amount).toBe(BigInt(50));

    await conn.joinRoom(ROOM);
    r.net.world.publishRoomEvent(ROOM, "a");
    r.net.world.publishRoomEvent(ROOM, "b");
    r.net.world.set(USER, Currency.VIN, 1200);
    await tick();
    expect(seqs).toEqual(["1", "2"]);
    expect(conn.lastSeqReceived).toBe(BigInt(3));
    expect(balances.current(Currency.VIN)?.amount).toBe(BigInt(1200));

    // Rớt kết nối, lỡ sự kiện, RESUME phát lại đúng phần lỡ.
    r.a.dropConnections();
    await tick(1);
    r.net.world.publishRoomEvent(ROOM, "c");
    r.net.world.set(USER, Currency.VIN, 1300);
    await tick(1000);
    expect(seqs).toEqual(["1", "2", "4"]); // seq 3 là sự kiện số dư
    expect(balances.current(Currency.VIN)).toMatchObject({ amount: BigInt(1300), needsSync: false });

    // Lệnh đang chờ: room 64 bit đi khứ hồi qua kho lưu bền.
    r.a.failNext(OP_PLACE_BET, { kind: "executeThenUnknown" });
    const reply = conn.sendAction(OP_PLACE_BET, ROOM, betBody("act-1", 100), "act-1");
    await tick(2000);
    expect(String((await reply).room)).toBe("7");
    expect(r.net.world.executions.get("act-1")).toBe(1);
    expect(balances.current(Currency.VIN)?.amount).toBe(BigInt(1200));

    // Mất khả năng phát lại: đồng bộ lại cho số dư đúng.
    r.a.abort();
    await tick(1);
    r.net.world.set(USER, Currency.VIN, 5000, false);
    r.a.restart();
    await tick(2000);
    expect(balances.current(Currency.VIN)).toMatchObject({ amount: BigInt(5000), needsSync: false });
    conn.stop();
  });

  it("số dư lớn hơn 2^53 không mất chính xác", () => {
    const store = new BalanceStore();
    const big = "9007199254740993"; // 2^53 + 1
    store.applyEvent({ currency: Currency.VIN, amount: big, epoch: "1", version: "1" });
    expect(store.current(Currency.VIN)?.amount).toBe(BigInt(big));
    expect(Number(big)).not.toBe(Number(BigInt(big) + BigInt(1))); // Number sẽ làm tròn: lý do chọn bigint
  });
});
