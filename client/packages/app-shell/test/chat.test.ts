import type { ChatHistory, RoomChatEvent } from "@bzn/protocol";
import { signal } from "@bzn/state";
import { expect, it, vi } from "vitest";
import { openChat } from "../src/chat.js";

function event(id: number, removed = false, room = 0n): RoomChatEvent {
  return {
    $typeName: "bzn.client.v1alpha1.RoomChatEvent",
    roomId: room,
    messageId: BigInt(id),
    userId: 42n,
    text: removed ? "" : String(id),
    removed,
  };
}

function page(messages: RoomChatEvent[], moderator = false): ChatHistory {
  return { $typeName: "bzn.client.v1alpha1.ChatHistory", messages, moderator, muted: false };
}

function rig() {
  const online = signal(false);
  const off = vi.fn();
  const watchChat = vi.fn((_room: bigint, _fn: (e: RoomChatEvent) => void) => off);
  const history = vi.fn<() => Promise<ChatHistory>>();
  const { channel, close } = openChat({ watchChat, history }, 0n, () => online.get());
  function push(e: RoomChatEvent) {
    const call = watchChat.mock.calls[0];
    if (!call) throw new Error("Thiếu đăng ký kênh");
    call[1](e);
  }
  return { channel, close, off, online, history, push };
}

it("hợp nhất lịch sử sảnh với tin đến muộn, chỉ hiện 50 tin và không hồi sinh tin đã gỡ", async () => {
  const { channel, close, off, online, history, push } = rig();
  expect(history).not.toHaveBeenCalled();
  history.mockResolvedValueOnce(page([event(1), event(2), event(3), event(6, false, 9n)], true));
  online.set(true);
  push(event(2, true));
  push(event(4));
  push(event(3));
  await Promise.resolve();
  expect(channel.moderator.get()).toBe(true);
  expect(channel.messages.get()).toEqual([event(1), event(3), event(4)]);
  for (let i = 5; i <= 160; i++) push(event(i));
  expect(channel.messages.get()).toHaveLength(50);
  push(event(160, true));
  push(event(2));
  push(event(110));
  push(event(160));
  push(event(200, false, 7n));
  expect(channel.messages.get()).toEqual(Array.from({ length: 49 }, (_, i) => event(111 + i)));
  close();
  push(event(202));
  expect(off).toHaveBeenCalledOnce();
  expect(channel.messages.get()).toEqual([]);
  expect(channel.moderator.get()).toBe(false);
});

it("bỏ kết quả và quyền kiểm duyệt của phiên đã mất kết nối kể cả khi đã vào lại", async () => {
  const { channel, close, online, history, push } = rig();
  let finish = (_value: ChatHistory) => {};
  history.mockReturnValueOnce(
    new Promise((resolve) => {
      finish = resolve;
    }),
  );
  online.set(true);
  push(event(1));
  online.set(false);
  push(event(2));
  expect(channel.messages.get()).toEqual([]);
  history.mockResolvedValueOnce(page([event(3)]));
  online.set(true);
  await Promise.resolve();
  finish(page([event(1)], true));
  await Promise.resolve();
  expect(channel.messages.get()).toEqual([event(3)]);
  expect(channel.moderator.get()).toBe(false);
  online.set(false);
  const failure = new Error("Chưa đọc được lịch sử");
  history.mockRejectedValueOnce(failure);
  online.set(true);
  await Promise.resolve();
  expect(channel.historyError.get()).toBe(failure);
  push(event(4));
  expect(channel.messages.get()).toEqual([event(4)]);
  close();
});
