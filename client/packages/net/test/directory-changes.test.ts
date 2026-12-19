import { afterEach, expect, it, vi } from "vitest";
import { groupDirectoryChanges } from "../src/index.js";

afterEach(() => {
  vi.useRealTimers();
});

it("tín hiệu sảnh đến dồn không đẩy lùi lần đọc đầu hoặc lần đọc kế", () => {
  vi.useFakeTimers();
  const read = vi.fn();
  const group = groupDirectoryChanges(read);
  group.changed();
  vi.advanceTimersByTime(99);
  group.changed();
  expect(read).not.toHaveBeenCalled();
  vi.advanceTimersByTime(1);
  expect(read).toHaveBeenCalledTimes(1);
  for (let i = 0; i < 20; i++) {
    group.changed();
    vi.advanceTimersByTime(99);
  }
  expect(read).toHaveBeenCalledTimes(1);
  vi.advanceTimersByTime(20);
  expect(read).toHaveBeenCalledTimes(2);
  vi.advanceTimersByTime(30000);
  expect(read).toHaveBeenCalledTimes(2);
  group.changed();
  vi.advanceTimersByTime(100);
  expect(read).toHaveBeenCalledTimes(3);
});

it("làm mới bằng tay hủy lượt thừa và chuyển nhóm không mang theo hạn cũ", () => {
  vi.useFakeTimers();
  const read = vi.fn();
  const group = groupDirectoryChanges(read);
  group.changed();
  vi.advanceTimersByTime(100);
  group.changed();
  group.cancel();
  vi.advanceTimersByTime(150);
  expect(read).toHaveBeenCalledTimes(1);
  group.changed();
  vi.advanceTimersByTime(130);
  expect(read).toHaveBeenCalledTimes(1);
  group.reset();
  group.changed();
  vi.advanceTimersByTime(100);
  expect(read).toHaveBeenCalledTimes(2);
  group.changed();
  group.reset();
  vi.runAllTimers();
  expect(read).toHaveBeenCalledTimes(2);
});
