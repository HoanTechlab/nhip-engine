import { describe, expect, it, vi } from "vitest";
import { GameSessions } from "../src/index.js";

const id = BigInt(7);
function client() {
  return { roomId: id, join: vi.fn(async () => 42), leave: vi.fn(async () => {}) };
}
describe("phiên cho mỗi phòng", () => {
  it("gộp hai lần vào, hủy đăng ký trước khi rời và mở lại với phiên mới", async () => {
    const manager = new GameSessions<{ leave: () => Promise<void> }>();
    const room = client();
    const detach = vi.fn();
    const enter = () =>
      manager.enter(room, (scope, initial) => {
        expect(initial).toBe(42);
        scope.subscribe(() => detach);
        return scope;
      });
    const [a, b] = await Promise.all([enter(), enter()]);
    expect(a).toBe(b);
    expect(room.join).toHaveBeenCalledTimes(1);
    await Promise.all([a.leave(), b.leave()]);
    expect(room.leave).toHaveBeenCalledTimes(1);
    expect(detach).toHaveBeenCalledBefore(room.leave);
    const c = await enter();
    expect(c).not.toBe(a);
    await a.leave();
    expect(detach).toHaveBeenCalledTimes(1);
    await manager.close();
    expect(detach).toHaveBeenCalledTimes(2);
    await expect(enter()).rejects.toThrow();
  });
  it("rời lúc đang vào thì chờ huỷ xong trước khi cho vào lại", async () => {
    const manager = new GameSessions<number>();
    const room = client();
    let finish!: (value: number) => void;
    const gate = {
      promise: new Promise<number>((resolve) => {
        finish = resolve;
      }),
      resolve: (v: number) => finish(v),
    };
    room.join.mockReturnValueOnce(gate.promise);
    const bind = vi.fn(() => 1);
    const first = manager.enter(room, bind);
    const rejected = expect(first).rejects.toThrow();
    const exit = manager.leave(id);
    const again = manager.enter(room, bind);
    expect(bind).not.toHaveBeenCalled();
    gate.resolve(10);
    await Promise.all([exit, rejected]);
    expect(await again).toBe(1);
    expect(room.leave).toHaveBeenCalledTimes(1);
    expect(bind).toHaveBeenCalledTimes(1);
    await manager.close();
  });
  it("lỗi khi đăng ký hoặc tải ảnh phải hoàn tác, không giữ chỗ đã hỏng", async () => {
    const manager = new GameSessions<number>();
    const a = client();
    const off = vi.fn();
    await expect(
      manager.enter(a, (scope) => {
        scope.subscribe(() => off);
        throw new Error("lỗi dựng phòng");
      }),
    ).rejects.toThrow("lỗi dựng phòng");
    expect(off).toHaveBeenCalledOnce();
    a.join.mockRejectedValueOnce(new Error("mất mạng"));
    await expect(manager.enter(a, () => 1)).rejects.toThrow("mất mạng");
    expect(a.leave).toHaveBeenCalledTimes(2);
    expect(await manager.enter(a, () => 2)).toBe(2);
    await manager.close();
  });
});
