import { describe, expect, it } from "vitest";
import { BalanceStore, compareVersion, watch } from "../src/index.js";

const VIN = 1;
const XU = 2;
const bal = (currency: number, amount: number, version: number, epoch = 1) => ({
  currency,
  amount: BigInt(amount),
  epoch: BigInt(epoch),
  version: BigInt(version),
});

describe("BalanceStore: quy tắc (epoch, version)", () => {
  it("so sánh từ điển: epoch trước, rồi version", () => {
    const B = BigInt;
    expect(compareVersion(B(1), B(5), B(1), B(5))).toBe(0);
    expect(compareVersion(B(1), B(5), B(1), B(6))).toBeLessThan(0);
    expect(compareVersion(B(2), B(1), B(1), B(999))).toBeGreaterThan(0);
  });

  it("nhận khi (epoch, version) lớn hơn hoặc bằng; bỏ khi nhỏ hơn", () => {
    const s = new BalanceStore();
    expect(s.applyEvent(bal(VIN, 100, 5))).toBe(true);
    expect(s.applyEvent(bal(VIN, 90, 4))).toBe(false); // cũ
    expect(s.current(VIN)?.amount).toBe(BigInt(100));
    expect(s.applyEvent(bal(VIN, 100, 5))).toBe(true); // bằng: nhận (idempotent)
    expect(s.applyEvent(bal(VIN, 120, 6))).toBe(true);
    expect(s.current(VIN)).toMatchObject({ amount: BigInt(120), version: BigInt(6) });
  });

  it("epoch lớn hơn thắng dù version nhỏ hơn; epoch nhỏ hơn bị bỏ dù version lớn hơn", () => {
    const s = new BalanceStore();
    s.applyEvent(bal(VIN, 100, 50, 1));
    expect(s.applyEvent(bal(VIN, 7, 1, 2))).toBe(true); // đổi nguồn phát version
    expect(s.current(VIN)).toMatchObject({ amount: BigInt(7), epoch: BigInt(2), version: BigInt(1) });
    expect(s.applyEvent(bal(VIN, 999, 999, 1))).toBe(false);
    expect(s.current(VIN)?.amount).toBe(BigInt(7));
  });

  it("MỖI loại tiền một dãy version riêng: VIN version 10 không chặn XU version 2", () => {
    const s = new BalanceStore();
    s.applyEvent(bal(VIN, 100, 10));
    expect(s.applyEvent(bal(XU, 5, 2))).toBe(true);
    expect(s.applyEvent(bal(XU, 6, 1))).toBe(false);
    expect(s.current(VIN)).toMatchObject({ amount: BigInt(100), version: BigInt(10) });
    expect(s.current(XU)).toMatchObject({ amount: BigInt(5), version: BigInt(2) });
    expect(s.all.get().map((e) => e.currency)).toEqual([VIN, XU]);
  });

  it("bỏ loại tiền không xác định (0) và số không nguyên", () => {
    const s = new BalanceStore();
    expect(s.applyEvent(bal(0, 1, 1))).toBe(false);
    expect(s.applyEvent(bal(1.5, 1, 1))).toBe(false);
    expect(s.all.get()).toEqual([]);
  });

  it("nhận giá trị int64 dạng chuỗi (protobuf-es khi thiếu BigInt đầy đủ) và số vượt 2^53 không mất chính xác", () => {
    const s = new BalanceStore();
    s.applyEvent({ currency: VIN, amount: "9223372036854775807", epoch: "1", version: "3" });
    expect(s.current(VIN)?.amount).toBe(BigInt("9223372036854775807"));
    expect(typeof s.current(VIN)?.version).toBe("bigint");
  });
});

describe("BalanceStore: needsSync", () => {
  it("markNeedsSync đánh dấu mọi mục (và cờ cấp kho khi chưa có mục); sự kiện không xoá cờ; ảnh chụp xoá", () => {
    const s = new BalanceStore();
    expect(s.needsSync.get()).toBe(false);
    s.markNeedsSync();
    expect(s.needsSync.get()).toBe(true); // chưa có mục nào vẫn cần đồng bộ
    s.applySnapshot([bal(VIN, 100, 5), bal(XU, 3, 2)]);
    expect(s.needsSync.get()).toBe(false);
    s.markNeedsSync();
    expect(s.all.get().every((e) => e.needsSync)).toBe(true);
    s.applyEvent(bal(VIN, 110, 6));
    expect(s.current(VIN)?.needsSync).toBe(true); // sự kiện chưa chứng tỏ không lỡ gì
    s.applySnapshot([bal(VIN, 110, 6), bal(XU, 3, 2)]);
    expect(s.all.get().some((e) => e.needsSync)).toBe(false);
    expect(s.needsSync.get()).toBe(false);
  });

  it("ảnh chụp tới muộn không làm lùi số dư mới hơn đã nhận từ sự kiện, nhưng vẫn xoá cờ", () => {
    const s = new BalanceStore();
    s.applySnapshot([bal(VIN, 100, 5)]);
    s.markNeedsSync();
    s.applyEvent(bal(VIN, 150, 7)); // sự kiện mới hơn tới trước ảnh chụp
    s.applySnapshot([bal(VIN, 120, 6)]);
    expect(s.current(VIN)).toMatchObject({ amount: BigInt(150), version: BigInt(7), needsSync: false });
  });

  it("ảnh chụp chỉ xoá cờ của loại tiền có trong ảnh chụp", () => {
    const s = new BalanceStore();
    s.applySnapshot([bal(VIN, 1, 1), bal(XU, 1, 1)]);
    s.markNeedsSync();
    s.applySnapshot([bal(VIN, 2, 2)]);
    expect(s.current(VIN)?.needsSync).toBe(false);
    expect(s.current(XU)?.needsSync).toBe(true);
    expect(s.needsSync.get()).toBe(true);
  });

  it("clearNeedsSync (resume thành công) xoá mọi cờ", () => {
    const s = new BalanceStore();
    s.applySnapshot([bal(VIN, 1, 1)]);
    s.markNeedsSync();
    s.clearNeedsSync();
    expect(s.needsSync.get()).toBe(false);
  });

  it("signal của từng loại tiền chỉ báo khi chính nó đổi", () => {
    const s = new BalanceStore();
    const vin: number[] = [];
    const xu: number[] = [];
    watch(s.balance(VIN), (e) => vin.push(Number(e?.amount)));
    watch(s.balance(XU), (e) => xu.push(Number(e?.amount)));
    s.applyEvent(bal(VIN, 1, 1));
    s.applyEvent(bal(XU, 2, 1));
    s.applyEvent(bal(VIN, 3, 2));
    s.applyEvent(bal(VIN, 99, 1)); // cũ: không báo
    expect(vin).toEqual([1, 3]);
    expect(xu).toEqual([2]);
  });

  it("cùng (epoch, version) mà khác số tiền: giữ bản cũ, đánh dấu cần đồng bộ lại", () => {
    const store = new BalanceStore();
    store.applySnapshot([{ currency: 1, amount: BigInt(100), epoch: BigInt(1), version: BigInt(3) }]);
    expect(store.applyEvent({ currency: 1, amount: BigInt(999), epoch: BigInt(1), version: BigInt(3) })).toBe(false);
    expect(store.current(1)).toMatchObject({ amount: BigInt(100), needsSync: true });
    // Bản mới hơn thật sự vẫn được nhận.
    expect(
      store.applySnapshot([{ currency: 1, amount: BigInt(90), epoch: BigInt(1), version: BigInt(4) }]),
    ).toBeUndefined();
    expect(store.current(1)).toMatchObject({ amount: BigInt(90), needsSync: false });
  });
});

describe("BalanceStore: theo tài khoản", () => {
  it("đổi tài khoản thì bỏ số dư của người trước; ảnh chụp version nhỏ hơn của người sau vẫn được nhận", () => {
    const s = new BalanceStore();
    expect(s.useAccount(BigInt(42))).toBe(false); // lần gắn đầu, kho trống: không có gì để bỏ
    s.applySnapshot([bal(VIN, 1000, 9), bal(XU, 5, 3)]);
    expect(s.useAccount(BigInt(42))).toBe(false); // cùng tài khoản: giữ nguyên
    expect(s.current(VIN)?.amount).toBe(BigInt(1000));

    const all: number[] = [];
    watch(s.all, (list) => all.push(list.length));
    expect(s.useAccount(BigInt(43))).toBe(true);
    expect(s.account).toBe(BigInt(43));
    expect(s.current(VIN)).toBeUndefined();
    expect(s.current(XU)).toBeUndefined();
    expect(s.all.get()).toEqual([]);
    expect(s.needsSync.get()).toBe(true); // chưa có số dư của người mới
    expect(all).toEqual([0]);

    s.applySnapshot([bal(VIN, 500, 1)]); // version 1 < 9 của người trước: vẫn nhận
    expect(s.current(VIN)).toMatchObject({ amount: BigInt(500), version: BigInt(1), needsSync: false });
    expect(s.needsSync.get()).toBe(false);
  });

  it("đăng xuất (undefined) bỏ hết; lần gắn đầu mà kho đã có số dư không rõ của ai cũng bỏ", () => {
    const s = new BalanceStore();
    s.applySnapshot([bal(VIN, 7, 1)]); // áp trước khi biết tài khoản
    expect(s.useAccount(BigInt(42))).toBe(true);
    expect(s.current(VIN)).toBeUndefined();
    s.applySnapshot([bal(VIN, 8, 2)]);
    expect(s.useAccount(undefined)).toBe(true);
    expect(s.account).toBeUndefined();
    expect(s.current(VIN)).toBeUndefined();
    expect(s.useAccount(undefined)).toBe(false);
    // Số dư lớn hơn 2^53 giữ nguyên từng đơn vị qua gắn tài khoản mới.
    expect(s.useAccount("43")).toBe(false);
    s.applySnapshot([{ currency: VIN, amount: "9007199254740993", epoch: "1", version: "1" }]);
    expect(s.current(VIN)?.amount).toBe(BigInt("9007199254740993"));
  });
});
