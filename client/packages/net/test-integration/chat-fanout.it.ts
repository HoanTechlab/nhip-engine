import { ChatAction, ErrorCode, RoomChatEventSchema, SystemOp } from "@bzn/protocol";
import { expect, it } from "vitest";
import { Lobby } from "../src/index.js";
import { Harness, makeClient, waitFor } from "./support/harness.js";

// Gateway thật. Tài khoản ngoài ba ví của bộ thử chỉ xác thực và trò chuyện.
it("tách 56 phiên qua hai cổng, hai phòng, một sảnh và giới hạn 50 tin", async () => {
  const h = await Harness.start("round");
  const clients = Array.from({ length: 56 }, (_, i) => makeClient(h, 21 + i, [h.url(i % 2 === 0 ? "A" : "B")]).conn);
  const off: (() => void)[] = [];
  try {
    const first = await h.roundRoom();
    const second = first + 100n;
    const rooms = clients.map((_, i) => (i < 28 ? first : second));
    const lobby = clients.map(
      (conn) =>
        new Lobby(conn, {
          version: 1,
          expiresAtMs: Date.now() + 300000,
          gatewayUrls: [h.url("A"), h.url("B")],
          games: [
            { id: "manual", name: "Ván chung" },
            { id: "test-counter", name: "Bộ đếm" },
          ],
        }),
    );
    const hall = clients.map(() => new Set<string>());
    const table = clients.map(() => [] as string[]);
    const wrong: string[] = [];
    const duplicates: string[] = [];
    for (let i = 0; i < clients.length; i += 8) {
      await Promise.all(
        clients.slice(i, i + 8).map(async (c, j) => {
          const index = i + j;
          c.start();
          await c.whenReady();
          await lobby[index]?.list();
          const room = rooms[index] ?? first;
          await c.joinRoom(room);
          // Đọc trực tiếp khung để phát hiện cả tin lộ bị thư viện cấp cao bỏ qua.
          off.push(
            c.subscribeMessage(SystemOp.CHAT_EVENT, RoomChatEventSchema, (event, frame) => {
              const id = String(event.messageId);
              if (BigInt(frame.room) !== BigInt(event.roomId)) wrong.push("Sai khung");
              if (BigInt(event.roomId) === 0n) {
                if (event.removed) hall[index]?.delete(id);
                else {
                  if (hall[index]?.has(id)) duplicates.push(id);
                  hall[index]?.add(id);
                }
              } else {
                if (BigInt(event.roomId) !== rooms[index] || index === 1) wrong.push(id);
                table[index]?.push(event.text);
              }
            }),
          );
        }),
      );
    }
    const a = lobby[0],
      b = lobby[1],
      left = lobby[53],
      right = lobby[54];
    if (!a || !b || !left || !right) throw new Error("Thiếu tài khoản thử");
    await clients[1]?.leaveRoom(first);
    await expect(b.history(first)).rejects.toMatchObject({ code: ErrorCode.PERMISSION_DENIED });
    const start = performance.now();
    await Promise.all(lobby.slice(0, 52).map((l, i) => l.chat(0n, `tin sảnh ${i}`)));
    await waitFor("52 tin tới từng phiên", () => hall.every((items) => items.size === 52));
    const elapsed = performance.now() - start;
    const recent = await a.history(0n);
    expect(recent.messages).toHaveLength(50);
    expect(new Set(recent.messages.map((e) => e.messageId)).size).toBe(50);
    const messageId = BigInt(recent.messages[0]?.messageId ?? 0);
    await a.moderate(0n, { action: ChatAction.REMOVE, messageId, reason: "Kiểm tra phát rộng" });
    await waitFor("thu hồi tới từng phiên", () =>
      hall.every((items) => items.size === 51 && !items.has(String(messageId))),
    );
    // Hai người chưa gửi ở sảnh, một người đổi phòng.
    await clients[53]?.leaveRoom(second);
    await clients[53]?.joinRoom(first);
    rooms[53] = first;
    await Promise.all([left.chat(first, "một"), right.chat(second, "hai")]);
    await waitFor("mọi thành viên nhận tin phòng", () => table.every((list, i) => i === 1 || list.length >= 1));
    for (const [i, list] of table.entries()) expect(list).toEqual(i === 1 ? [] : [rooms[i] === first ? "một" : "hai"]);
    expect(wrong).toEqual([]);
    expect(duplicates).toEqual([]);
    expect((await b.history(0n)).messages).toHaveLength(49);
    expect((await h.roundLedger()).intents).toBe(0);
    console.log(`CHAT_FANOUT sessions=56 messages=52 delivered=2912 roomDeliveries=55 elapsedMs=${Math.ceil(elapsed)}`);
  } finally {
    for (const stop of off) stop();
    for (const c of clients) c.stop();
    await h.stop();
  }
});
