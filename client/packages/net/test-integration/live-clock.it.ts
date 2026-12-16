import { ErrorCode, type LiveFrame, RoomRole, VoiceKind } from "@bzn/protocol";
import { afterAll, beforeAll, expect, it } from "vitest";
import { type Connection, HostedRoom } from "../src/index.js";
import { Harness, makeClient, waitFor } from "./support/harness.js";
import { actionId } from "./support/two-cells.js";

let h: Harness;
let a: Connection, b: Connection, spectator: Connection;
const delay = (ms: number) => new Promise((resolve) => setTimeout(resolve, ms));
const denied = { code: ErrorCode.PERMISSION_DENIED };
const stale = { code: ErrorCode.STALE_STATE };
const one = Uint8Array.of(1);

beforeAll(async () => {
  h = await Harness.start("journal", 4, 1, 1, 2, 2);
  const client = (id: number) => makeClient(h, id, [h.url(id % 2 ? "A" : "B")]).conn;
  a = client(21);
  b = client(22);
  spectator = client(23);
  for (const p of [a, b, spectator]) p.start();
  await Promise.all([a, b, spectator].map((p) => p.whenReady()));
});
afterAll(async () => {
  for (const p of [a, b, spectator]) p?.stop();
  await h?.stop();
});

async function open(id: bigint) {
  const host = new HostedRoom(a, id);
  const guest = new HostedRoom(b, id);
  const viewer = new HostedRoom(spectator, id);
  const view = await host.create("An");
  await guest.enter("Bình");
  await viewer.enter("Chi", RoomRole.OBSERVER);
  await host.takeSeat(0);
  await guest.takeSeat(1);
  await host.ready();
  await guest.ready();
  const call = { kind: VoiceKind.JOIN, callId: actionId(), muted: true };
  if (id === 5000n) {
    expect((await guest.view()).voicePlayers).toEqual([21n, 22n]);
    expect((await host.signalVoice(call)).players.sort()).toEqual([21n, 22n]);
    await expect(viewer.signalVoice(call)).rejects.toMatchObject(denied);
  } else {
    expect((await guest.view()).voicePlayers).toEqual([]);
    await expect(host.signalVoice(call)).rejects.toMatchObject({ code: ErrorCode.UNAVAILABLE });
  }
  const match = (await host.start(view.lastMatch)).current;
  if (!match) throw new Error("Thiếu trận");
  return { host, guest, viewer, match };
}

it("khóa lượt theo máy chủ, nhận đồng thời, giữ hạn gốc, tự chốt điểm và lịch mời ra đúng một lần", async () => {
  const { host, guest, viewer, match } = await open(5000n);
  try {
    expect(match).toMatchObject({ turn: 1n, turnPlayer: 21n, version: 0n });
    expect(host.remainingMs(match)).toBeGreaterThan(0);
    const presence = { kind: VoiceKind.PRESENCE, callId: actionId(), muted: true };
    expect((await host.view()).voicePlayers).toEqual([21n]);
    expect((await host.signalVoice(presence)).players).toEqual([21n]);
    await expect(guest.signalVoice(presence)).rejects.toMatchObject(denied);
    await expect(guest.playTurn(match, actionId(), 1, one)).rejects.toMatchObject(denied);
    await expect(host.play(match.match, 0n, actionId(), 1, one)).rejects.toMatchObject(stale);
    await expect(viewer.playTurn(match, actionId(), 1, one)).rejects.toMatchObject(denied);
    const shared = (await host.playTurn(match, actionId(), 1, one)).current;
    if (!shared) throw new Error("Thiếu lượt chung");
    expect((await host.view()).voicePlayers).toEqual([]);
    await expect(host.signalVoice(presence)).rejects.toMatchObject(denied);
    expect(shared).toMatchObject({ turn: 2n, turnPlayer: 0n, version: 1n });
    await expect(host.playTurn(match, actionId(), 1, one)).rejects.toMatchObject(stale);
    const id = actionId();
    const [first, second] = await Promise.all([
      host.playTurn(shared, id, 1, one),
      guest.playTurn(shared, actionId(), 1, one),
    ]);
    expect([first.receipt?.version, second.receipt?.version].sort()).toEqual([2n, 3n]);
    expect((await host.playTurn(shared, id, 1, one)).receipt).toEqual(first.receipt);
    await expect(guest.playTurn(shared, actionId(), 1, one)).rejects.toMatchObject(stale);
    const current = (await host.view()).current;
    expect(current?.turnDeadlineMs).toBe(shared.turnDeadlineMs);
    expect(current?.publicState).toEqual(Uint8Array.of(2, 2));
    await host.schedule(22n, match.match);
    await delay(Number(shared.turnDeadlineMs) - a.serverNow() + 300);
    await waitFor("mời ra sau hết giờ", () => !b.joinedRooms.includes(5000n));
    const ended = (await host.history()).history[0];
    expect(ended).toMatchObject({
      version: 4n,
      stage: "FINISHED",
      turnDeadlineMs: 0n,
      scores: [{ points: 2n }, { points: 2n }],
    });
    const frames = [];
    for await (const frame of host.frames(match.match)) frames.push(frame.stage);
    expect(frames).toEqual(["PLAYING", "PLAYING", "PLAYING", "PLAYING", "PLAYING", "FINISHED"]);
  } finally {
    for (const p of [host, guest, viewer]) await p.leave().catch(() => {});
  }
});

it("quá hạn vẫn chặn lệnh khi vòng chạy tạm ngừng, khôi phục đúng lượt và xóa đồng hồ khi biểu quyết", async () => {
  const { host, guest, viewer, match } = await open(5000n);
  try {
    await h.clocks(false);
    await delay(Number(match.turnDeadlineMs) - a.serverNow() + 120);
    expect(host.remainingMs(match)).toBe(0);
    await expect(host.propose(match.match, "STOP")).rejects.toMatchObject(stale);
    await expect(host.playTurn(match, actionId(), 1, one)).rejects.toMatchObject(stale);
    expect((await host.view()).current?.version).toBe(0n);
    await h.clocks(true);
    let current = (await host.view()).current;
    for (let i = 0; i < 15 && current?.turn === 1n; i++) {
      await delay(60);
      current = (await host.view()).current;
    }
    expect(current).toMatchObject({ turn: 2n, version: 1n });
    const vote = (await host.propose(match.match, "RESTART")).vote;
    if (!vote) throw new Error("Thiếu yêu cầu chơi lại");
    const fresh = (await guest.vote(match.match, vote.voteId, true)).current;
    expect(fresh).toMatchObject({ match: match.match + 1n, turn: 1n, version: 0n });
    if (!fresh) throw new Error("Thiếu trận mới");
    await expect(host.playTurn(match, actionId(), 1, one)).rejects.toMatchObject(denied);
    const stop = (await guest.propose(fresh.match, "STOP")).vote;
    if (!stop) throw new Error("Thiếu phiếu dừng");
    await host.vote(fresh.match, stop.voteId, true);
    await delay(2000);
    expect((await host.history()).history.slice(0, 2).map((m) => [m.stage, m.version])).toEqual([
      ["STOPPED", 0n],
      ["RESTARTED", 1n],
    ]);
  } finally {
    await h.clocks(true);
    for (const p of [host, guest, viewer]) await p.leave().catch(() => {});
  }
});

it("hai cổng cùng mô phỏng 60 Hz, xác nhận sau ghi, khán giả chỉ xem và phục hồi từ mốc bền", async () => {
  const { host, guest, viewer, match } = await open(5001n);
  const frames: LiveFrame[] = [];
  const off = viewer.watchLive(match.match, (f) => frames.push(f));
  try {
    expect(match.tickHz).toBe(60);
    await waitFor("ảnh trực tiếp", () => frames.length >= 3, 4000);
    await expect(viewer.input(match.match, 1n, one)).rejects.toMatchObject(denied);
    await expect(host.input(match.match + 1n, 1n, one)).rejects.toMatchObject(stale);
    await expect(host.play(match.match, 0n, actionId(), 1, one)).rejects.toMatchObject(denied);
    await expect(guest.input(match.match, 1n, Uint8Array.of(0))).rejects.toMatchObject({
      code: ErrorCode.INVALID_ARGUMENT,
    });
    const pair = await Promise.all([host.input(match.match, 1n, one), guest.input(match.match, 1n, one)]);
    expect(pair.every((r) => r.applied)).toBe(true);
    await expect(host.input(match.match, 1n, one)).rejects.toMatchObject(stale);
    await expect(guest.input(match.match, 9999n, one)).rejects.toMatchObject(stale);
    await delay(450);
    const before = (await host.view()).current;
    expect(before?.inputSequence).toBe(1n);
    expect((await viewer.view()).current?.inputSequence).toBe(0n);
    await h.clocks(false);
    // Khoá phòng khi lấy ảnh sau khi đã ngắt vòng chạy, không so với ảnh trước yêu cầu ngắt.
    const frozen = (await host.view()).current;
    await delay(350);
    expect((await host.view()).current?.tick).toBe(frozen?.tick);
    await h.clocks(true);
    const ack = await host.input(match.match, 2n, one);
    expect(ack.applied).toBe(true);
    const started = performance.now();
    await h.loseClockOwner(host.roomId);
    const resumed = await host.input(match.match, 3n, one);
    const recoveryMs = performance.now() - started;
    console.log("LIVE_RECOVERY_MS", Math.ceil(recoveryMs));
    expect(recoveryMs).toBeLessThanOrEqual(10_000);
    expect(resumed.tick).toBeGreaterThan(ack.tick);
    await expect(host.input(match.match, 2n, one)).rejects.toMatchObject(stale);
    await guest.input(match.match, 2n, one);
    await h.suspendClockPlayer();
    await expect(guest.input(match.match, 3n, one)).rejects.toMatchObject(denied);
    await host.input(match.match, 4n, Uint8Array.of(127));
    await waitFor("kết thúc", () => frames.at(-1)?.finished === true);
    expect(
      frames.every((f, i) => f.publicState.length === 8 && (i === 0 || f.tick > (frames[i - 1]?.tick ?? 0n))),
    ).toBe(true);
    expect(frames.at(-1)?.publicState.at(-1)).toBe(5);
    const replay = [];
    for await (const frame of host.frames(match.match)) replay.push(frame);
    expect(replay.at(-1)?.stage).toBe("FINISHED");
    expect(replay.at(-1)?.publicState).toEqual(frames.at(-1)?.publicState);
    expect(replay.length).toBeLessThan(frames.length);
    expect((await HostedRoom.replays(a)).items[0]?.frameCount).toBe(BigInt(replay.length));
  } finally {
    off();
    await h.clocks(true);
    for (const p of [host, guest, viewer]) await p.leave().catch(() => {});
  }
});
