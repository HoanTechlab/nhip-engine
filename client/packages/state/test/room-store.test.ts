import { describe, expect, it } from "vitest";
import { RoomStore } from "../src/index.js";

const dec = new TextDecoder();
const enc = new TextEncoder();
// Game giả: thân sự kiện là "phiên bản|nội dung".
const decode = (body: Uint8Array) => {
  const [v, text] = dec.decode(body).split("|") as [string, string];
  return { version: BigInt(v), event: text };
};
const ev = (v: number, text: string) => enc.encode(`${v}|${text}`);
const snap = (room: number, version: number) => ({
  roomId: BigInt(room),
  version: BigInt(version),
  state: enc.encode(`state-${version}`),
});

describe("RoomStore", () => {
  it("bỏ sự kiện có phiên bản <= ảnh chụp (đã nằm trong ảnh chụp), nhận sự kiện mới hơn", () => {
    const s = new RoomStore<string>(decode);
    const got: string[] = [];
    s.onEvent((e) => got.push(`${e.version}:${e.event}`));
    expect(s.applySnapshot(snap(7, 10))).toBe(true);
    expect(s.applyEvent(7, ev(9, "old"))).toBe(false);
    expect(s.applyEvent(7, ev(10, "same"))).toBe(false);
    expect(s.applyEvent(7, ev(11, "new"))).toBe(true);
    expect(got).toEqual(["11:new"]);
    expect(s.current(7)?.version).toBe(BigInt(11));
    expect(s.dropped.get()).toBe(2);
  });

  it("sự kiện tới trước ảnh chụp đầu tiên được giữ rồi phát theo thứ tự sau khi lọc theo phiên bản", () => {
    const s = new RoomStore<string>(decode);
    const got: string[] = [];
    s.onEvent((e) => got.push(`${e.version}`));
    s.applyEvent(7, ev(12, "c"));
    s.applyEvent(7, ev(9, "a")); // sẽ bị loại bởi ảnh chụp 10
    s.applyEvent(7, ev(11, "b"));
    expect(got).toEqual([]);
    s.applySnapshot(snap(7, 10));
    expect(got).toEqual(["11", "12"]);
    expect(s.current(7)?.version).toBe(BigInt(12));
    expect(s.dropped.get()).toBe(1);
  });

  it("từ chối ảnh chụp cũ hơn phiên bản đã biết", () => {
    const s = new RoomStore<string>(decode);
    s.applySnapshot(snap(7, 10));
    s.applyEvent(7, ev(12, "x"));
    expect(s.applySnapshot(snap(7, 11))).toBe(false);
    expect(s.current(7)?.snapshotVersion).toBe(BigInt(10));
  });

  it("needsSync theo phòng; ảnh chụp mới xoá", () => {
    const s = new RoomStore<string>(decode);
    s.applySnapshot(snap(7, 1));
    s.applySnapshot(snap(8, 1));
    s.markNeedsSync();
    expect(s.needsSync.get()).toBe(true);
    s.applySnapshot(snap(7, 2));
    expect(s.needsSync.get()).toBe(true); // phòng 8 vẫn cần
    s.applySnapshot(snap(8, 2));
    expect(s.needsSync.get()).toBe(false);
  });

  it("hai phòng độc lập", () => {
    const s = new RoomStore<string>(decode);
    s.applySnapshot(snap(7, 10));
    s.applySnapshot(snap(8, 3));
    expect(s.applyEvent(8, ev(4, "ok"))).toBe(true);
    expect(s.applyEvent(7, ev(4, "cũ với phòng 7"))).toBe(false);
  });
});

describe("RoomStore: theo tài khoản", () => {
  it("đổi tài khoản hoặc đăng xuất thì bỏ mọi phòng và sự kiện đang giữ của người trước", () => {
    const s = new RoomStore<string>(decode);
    expect(s.useAccount(BigInt(42))).toBe(false);
    s.applySnapshot(snap(7, 10));
    s.applyEvent(8, ev(1, "chờ ảnh chụp")); // phòng 8 chưa có ảnh chụp: sự kiện được giữ
    expect(s.useAccount(BigInt(42))).toBe(false);
    expect(s.current(7)?.version).toBe(BigInt(10));

    const got: string[] = [];
    s.onEvent((e) => got.push(`${e.roomId}:${e.version}:${e.event}`));
    expect(s.useAccount(BigInt(43))).toBe(true);
    expect(s.account).toBe(BigInt(43));
    expect(s.current(7)).toBeUndefined();
    expect(s.needsSync.get()).toBe(false);
    // Sự kiện giữ cho người trước không được phát cho người sau khi ảnh chụp của họ tới.
    s.applySnapshot(snap(8, 0));
    expect(got).toEqual([]);
    // Ảnh chụp phòng 7 của người sau (phiên bản nhỏ hơn) vẫn được nhận.
    expect(s.applySnapshot(snap(7, 3))).toBe(true);

    expect(s.useAccount(undefined)).toBe(true);
    expect(s.current(7)).toBeUndefined();
    expect(s.useAccount(undefined)).toBe(false);
  });
});
