import { ErrorCode } from "@bzn/protocol";
import { expect } from "vitest";
import { type Connection, HostedRoom, publicRooms } from "../../src/index.js";
import { actionId } from "./two-cells.js";

const sequence = ["cây xanh", "xanh lá", "lá cây", "cây bút", "bút chì", "chì màu", "màu xanh"];
export const wordRoom = 6200n;
const profile = { moduleId: "word-chain", rulesVersion: 2, firstRoom: wordRoom, roomCount: 1 };

// Dùng lại một mã phòng. Ở mỗi cửa sổ, cùng tài khoản đầu vừa chơi vui vừa gửi lệnh thử có tiền.
export async function wordChainRound(people: Connection[], round: number, walletTurn: () => Promise<void>) {
  const started = performance.now();
  const players = round % 2 === 0 ? 2 : 4;
  const leader = people[0];
  if (!leader || people.length < players) throw new Error("Thiếu người chơi Nối Từ");
  const request = { ...profile, requestId: actionId(), nickname: "An" };
  const { room: host, snapshot } = await HostedRoom.open(leader, request);
  const repeated = await HostedRoom.open(leader, request);
  expect(repeated.snapshot.membershipId).toBe(snapshot.membershipId);
  expect(snapshot.wallet).toBe(false);
  const members = [host];
  for (const [index, person] of people.slice(1, players).entries()) {
    const { room, snapshot: joined } = await HostedRoom.open(person, {
      ...profile,
      roomId: host.roomId,
      requestId: actionId(),
      nickname: `Bạn ${index + 1}`,
    });
    expect(joined.wallet).toBe(false);
    await room.ready();
    members.push(room);
  }
  const first = await host.start(snapshot.lastMatch);
  const match = first.lastMatch;
  expect(first.current?.players).toHaveLength(players);
  let current = first.current;
  let moves = 0;
  for (const [i, word] of sequence.entries()) {
    const actor = members[i % players];
    if (!actor || !current) throw new Error("Thiếu ghế hoặc lượt Nối Từ");
    const before = current;
    expect(before.version).toBe(BigInt(i));
    expect(before.turn).toBe(BigInt(i + 1));
    const id = actionId();
    const send = () => actor.playTurn(before, id, 1, new TextEncoder().encode(word));
    const changed = await send();
    expect(changed.receipt?.version).toBe(BigInt(i + 1));
    expect(new TextDecoder().decode(changed.receipt?.payload)).toBe(word);
    moves++;
    if (i === 0) {
      const again = await send();
      expect(again.receipt).toEqual(changed.receipt);
      expect(again.current).toEqual(changed.current);
      // Dùng đúng lượt theo lịch của người này, không thêm giao dịch thứ hai.
      await walletTurn();
      expect((await host.view()).current).toEqual(changed.current);
    }
    current = changed.current;
  }
  expect(current).toBeUndefined();
  let frames = 0;
  for await (const frame of host.frames(match)) {
    expect(frame.version).toBe(BigInt(Math.min(frames, sequence.length)));
    expect(new TextDecoder().decode(frame.publicState)).toBe(sequence.slice(0, frames).join("\n"));
    frames++;
  }
  expect(frames).toBe(sequence.length + 2);
  const leaving = performance.now();
  for (const room of members.reverse()) await room.leave();
  await expect(HostedRoom.open(leader, request)).rejects.toMatchObject({ code: ErrorCode.STALE_STATE });
  expect(await publicRooms(leader, profile.moduleId)).toHaveLength(0);
  const cleanupMs = Math.ceil(performance.now() - leaving);
  return { players, moves, frames, cleanupMs, elapsedMs: Math.ceil(performance.now() - started) };
}
