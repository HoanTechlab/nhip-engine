import { describe, expect, it } from "vitest";
import { batch, computed, effect, signal, watch } from "../src/index.js";

describe("signal", () => {
  it("computed tính lười, nhớ kết quả và chỉ tính lại khi phụ thuộc đổi", () => {
    const a = signal(1);
    const b = signal(2);
    let runs = 0;
    const sum = computed(() => {
      runs++;
      return a.get() + b.get();
    });
    expect(runs).toBe(0);
    expect(sum.get()).toBe(3);
    expect(sum.get()).toBe(3);
    expect(runs).toBe(1);
    a.set(10);
    expect(sum.get()).toBe(12);
    expect(runs).toBe(2);
  });

  it("effect chạy ngay và chạy lại khi đổi; huỷ thì ngừng", () => {
    const a = signal(1);
    const seen: number[] = [];
    const stop = effect(() => {
      seen.push(a.get());
    });
    a.set(2);
    a.set(2); // không đổi
    stop();
    a.set(3);
    expect(seen).toEqual([1, 2]);
  });

  it("batch gộp nhiều lần ghi thành một lần chạy effect", () => {
    const a = signal(1);
    const b = signal(1);
    const seen: number[] = [];
    effect(() => {
      seen.push(a.get() + b.get());
    });
    batch(() => {
      a.set(2);
      b.set(3);
    });
    expect(seen).toEqual([2, 5]);
  });

  it("effect theo computed nhiều tầng", () => {
    const a = signal(1);
    const double = computed(() => a.get() * 2);
    const label = computed(() => `x${double.get()}`);
    const seen: string[] = [];
    effect(() => {
      seen.push(label.get());
    });
    a.set(5);
    expect(seen).toEqual(["x2", "x10"]);
  });

  it("watch không gọi lần đầu, truyền giá trị cũ, phụ thuộc động", () => {
    const flag = signal(true);
    const a = signal(1);
    const b = signal(100);
    const pick = computed(() => (flag.get() ? a.get() : b.get()));
    const seen: [number, number][] = [];
    const stop = watch(pick, (v, prev) => seen.push([v, prev]));
    b.set(101); // chưa phụ thuộc b
    a.set(2);
    flag.set(false);
    b.set(102);
    a.set(3); // không còn phụ thuộc a
    stop();
    b.set(103);
    expect(seen).toEqual([
      [2, 1],
      [101, 2],
      [102, 101],
    ]);
  });
});
