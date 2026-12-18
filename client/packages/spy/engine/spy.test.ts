import { ChatClient, createActionId, HostedRoom } from "@bzn/net";
import {
  ErrorCode,
  LobbyListRequestSchema,
  LobbyListResponseSchema,
  type RoomMatch,
  RoomRole,
  SystemOp,
  VoiceKind,
  type VoiceSignal,
} from "@bzn/protocol";
import { afterAll, beforeAll, expect, it } from "vitest";
import { Harness, makeClient } from "../../net/test-integration/support/harness.js";
import { boardOf, handOf, move, Outcome, Phase } from "../src/game.js";

let h: Harness;
async function waitForTally(room: HostedRoom, ballot: RoomMatch) {
  const current = (await room.view()).current;
  if (!current) throw new Error("Ván đã chốt trước khi hết giờ");
  expect(current.turn).toBe(ballot.turn);
  expect(current.turnDeadlineMs).toBe(ballot.turnDeadlineMs);
  expect(boardOf(current).submitted).toBe(boardOf(ballot).active.length);
  await new Promise((resolve) => setTimeout(resolve, room.remainingMs(current)));
  await expect.poll(async () => (await room.view()).current?.turn, { timeout: 6000 }).not.toBe(ballot.turn);
}
beforeAll(async () => {
  h = await Harness.start("round", 5, 0, 1, 1, 0, 2);
});
afterAll(async () => {
  await h?.stop();
});

it("máy chủ ẩn phòng riêng khỏi danh mục, mã phòng không thay lời mời, khán giả không chiếm ghế", async () => {
  const a = makeClient(h, 42, [h.url("A")], { autoSyncBalances: false }).conn;
  const b = makeClient(h, 43, [h.url("B")], { autoSyncBalances: false }).conn;
  const host = new HostedRoom(a, 6100n),
    guest = new HostedRoom(b, 6100n);
  a.start();
  b.start();
  const listed = async () =>
    (
      await b.requestMessage(
        SystemOp.LOBBY_LIST,
        LobbyListRequestSchema,
        { afterRoomId: 6099n },
        LobbyListResponseSchema,
      )
    ).rooms.find((r) => r.roomId === 6100n);
  try {
    await Promise.all([a.whenReady(), b.whenReady()]);
    await host.create("Ẩn", true);
    expect(await listed()).toBeUndefined();
    await expect(guest.enter("Khách")).rejects.toMatchObject({ code: ErrorCode.PERMISSION_DENIED });
    await expect(guest.enter("Xem", RoomRole.OBSERVER)).rejects.toMatchObject({ code: ErrorCode.PERMISSION_DENIED });
    await host.leave();
    await host.create("Mai");
    await host.takeSeat(0);
    await guest.enter("Xem", RoomRole.OBSERVER);
    expect(await listed()).toMatchObject({
      occupied: true,
      hostNickname: "Mai",
      seatedPlayers: 1,
      seatCapacity: 12,
      inMatch: false,
    });
    await guest.leave();
    const chat = new ChatClient(a);
    const notices = (await chat.history(6100n)).messages;
    expect(notices.map((m) => m.text)).toEqual(["Mai đã vào phòng", "Xem đã vào phòng", "Xem đã rời phòng"]);
    expect(notices.every((m) => m.userId === 0n)).toBe(true);
    expect((await host.view()).lastNoticeId).toBe(notices.at(-1)?.messageId);
    await host.leave();
    expect(await listed()).toMatchObject({ occupied: false, hostNickname: "", seatedPlayers: 0 });
  } finally {
    a.stop();
    b.stop();
  }
});

it("hết 45 giây máy chủ tự chuyển quyền đúng một lần cho ghế khác, giữ chỗ và thu hồi vé cũ", async () => {
  const group = [71n, 72n, 73n, 74n, 75n].map((id) => {
    const { conn } = makeClient(h, Number(id), [h.url(id % 2n ? "A" : "B")], { autoSyncBalances: false });
    conn.start();
    return { id, conn, room: new HostedRoom(conn, 6100n) };
  });
  const [owner, b, c, watcher, spare] = group;
  if (!owner || !b || !c || !watcher || !spare) throw new Error("Thiếu phiên");
  try {
    await Promise.all(group.map((p) => p.conn.whenReady()));
    const host = owner.room;
    const opening = await host.create("Chủ");
    const initial = await host.takeSeat(0);
    expect(initial.members.find((m) => m.userId === owner.id)?.ready).toBe(true);
    await b.room.enter("Hai");
    await b.room.takeSeat(1);
    expect((await b.room.ready()).startDeadlineMs).toBe(0n);
    await c.room.enter("Ba");
    await c.room.takeSeat(2);
    await expect(host.start(opening.lastMatch)).rejects.toMatchObject({ code: ErrorCode.STALE_STATE });
    const first = (await c.room.ready()).startDeadlineMs;
    expect(first).toBeGreaterThan(0n);
    const observer = await watcher.room.enter("Xem", RoomRole.OBSERVER);
    expect(observer.startDeadlineMs).toBe(first);
    expect((await c.room.ready(false)).startDeadlineMs).toBe(0n);
    await expect(host.start(opening.lastMatch)).rejects.toMatchObject({ code: ErrorCode.STALE_STATE });
    const deadline = (await c.room.ready()).startDeadlineMs;
    expect(deadline).toBeGreaterThan(first);
    expect(Number(deadline) - owner.conn.serverNow()).toBeGreaterThan(42_000);
    expect(Number(deadline) - owner.conn.serverNow()).toBeLessThanOrEqual(46_000);
    const oldTicket = await host.invite();
    expect((await host.stay()).startDeadlineMs).toBe(deadline);
    expect((await b.room.view()).startDeadlineMs).toBe(deadline);
    const events: number[] = [];
    const off = host.onChange(() => events.push(owner.conn.serverNow()));
    try {
      // Không gọi VIEW cho đến khi luồng quét tự phát sự kiện đổi chủ.
      await new Promise((resolve) => setTimeout(resolve, Math.max(0, Number(deadline) - owner.conn.serverNow())));
      await expect
        .poll(() => events.filter((time) => time >= Number(deadline) - 500).length, { timeout: 6000 })
        .toBeGreaterThan(0);
    } finally {
      off();
    }
    const after = await host.view();
    expect([b.id, c.id]).toContain(after.host);
    expect(after.startDeadlineMs - deadline).toBeGreaterThanOrEqual(44_999n);
    expect(after.members.filter((m) => m.seated && m.ready)).toHaveLength(3);
    expect(after.current).toBeUndefined();
    expect(after.membershipId).toBe(initial.membershipId);
    const next = after.host === b.id ? b : c;
    const notices = (await new ChatClient(owner.conn).history(6100n)).messages.filter(
      (m) => !m.userId && m.text.includes("chủ phòng mới"),
    );
    expect(notices).toHaveLength(1);
    await expect(spare.room.accept(oldTicket, "Muộn")).rejects.toMatchObject({ code: ErrorCode.PERMISSION_DENIED });
    await expect(host.start(opening.lastMatch)).rejects.toMatchObject({ code: ErrorCode.PERMISSION_DENIED });
    await expect(host.kick(next.id, opening.lastMatch)).rejects.toMatchObject({ code: ErrorCode.PERMISSION_DENIED });
    expect((await host.view()).startDeadlineMs).toBe(after.startDeadlineMs);
    const started = await next.room.start(opening.lastMatch);
    expect(started.current?.players).toEqual([owner.id, b.id, c.id]);
    expect(started.startDeadlineMs).toBe(0n);
    const match = started.current;
    if (!match) throw new Error("Thiếu trận");
    const vote = (await next.room.propose(match.match, "STOP")).vote;
    if (!vote) throw new Error("Thiếu đề nghị dừng");
    for (const p of [owner, b, c]) if (p !== next) await p.room.vote(match.match, vote.voteId, true);
    const back = await host.view();
    expect(back.current).toBeUndefined();
    expect(back.startDeadlineMs).toBe(0n);
    expect(back.members.filter((m) => m.ready).map((m) => m.userId)).toEqual([next.id]);
  } finally {
    for (const p of group.reverse()) {
      await p.room.leave().catch(() => {});
      p.conn.stop();
    }
  }
});

it("hai cổng, bốn ghế, khán giả, phiếu đồng thời, kết quả và phát lại", async () => {
  const ids = [21n, 22n, 23n, 24n, 25n];
  const players = ids.map((id) => {
    const { conn } = makeClient(h, Number(id), [h.url(id % 2n ? "A" : "B")], { autoSyncBalances: false });
    conn.start();
    return { id, conn, room: new HostedRoom(conn, 6100n) };
  });
  const find = (id: bigint) => {
    const player = players.find((p) => p.id === id);
    if (!player) throw new Error("Thiếu người chơi");
    return player;
  };
  const host = find(21n).room;
  const viewer = find(25n);
  try {
    await Promise.all(players.map((p) => p.conn.whenReady()));
    const opening = await host.create("Lan");
    for (const { room, id } of players.slice(0, 4)) {
      if (id !== 21n) await room.enter(`Bạn ${id}`);
      await room.takeSeat(Number(id - 21n));
      if (id !== 21n) await room.ready();
      if (id === 22n)
        await expect(host.start(opening.lastMatch)).rejects.toMatchObject({ code: ErrorCode.INVALID_ARGUMENT });
    }
    await viewer.room.enter("Xem", RoomRole.OBSERVER);
    const callId = createActionId(find(21n).conn.serverNow());
    const join = { kind: VoiceKind.JOIN, callId, muted: true };
    const received: VoiceSignal[] = [];
    const leaked: VoiceSignal[] = [];
    const off = find(22n).room.watchVoice((event) => received.push(event));
    const watch = viewer.room.watchVoice((event) => leaked.push(event));
    const access = await host.signalVoice(join);
    expect(access.localOnly).toBe(true);
    expect(access.players.sort()).toEqual(ids.slice(0, 4));
    await expect(viewer.room.signalVoice(join)).rejects.toMatchObject({ code: ErrorCode.PERMISSION_DENIED });
    await expect.poll(() => received.length).toBe(1);
    expect(received[0]).toMatchObject({ peer: 21n, callId, muted: true, kind: VoiceKind.JOIN });
    const extra = find(23n).room.watchVoice((event) => leaked.push(event));
    const offer = {
      kind: VoiceKind.OFFER,
      callId,
      peer: 22n,
      peerCallId: createActionId(Date.now()),
      exchangeId: createActionId(Date.now()),
      sdp: "v=0\r\nm=audio 9 UDP/TLS/RTP/SAVPF 111\r\n",
    };
    await expect(host.signalVoice({ ...offer, peer: 25n })).rejects.toMatchObject({
      code: ErrorCode.PERMISSION_DENIED,
    });
    await host.signalVoice(offer);
    await expect.poll(() => received.length).toBe(2);
    expect(received[1]).toMatchObject({ peer: 21n, exchangeId: offer.exchangeId, sdp: offer.sdp });
    let view = await host.start(opening.lastMatch);
    expect(leaked).toEqual([]);
    off();
    extra();
    watch();
    expect((await host.signalVoice({ ...join, kind: VoiceKind.PRESENCE })).players.sort()).toEqual(ids.slice(0, 4));
    if (!view.current) throw new Error("Thiếu ván");
    expect(view.current.moduleId).toBe("spy");
    expect(view.wallet).toBe(false);
    const hands = new Map<bigint, string>();
    for (const { room, id } of players.slice(0, 4)) {
      const word = handOf(await room.view())?.word;
      if (!word) throw new Error("Thiếu từ");
      hands.set(id, word);
    }
    expect(new Set(hands.values()).size).toBe(2);
    const spy = Array.from(hands).find(
      ([_, word]) => Array.from(hands.values()).filter((w) => w === word).length === 1,
    )?.[0];
    if (!spy) throw new Error("Thiếu gián điệp");
    expect(handOf(await viewer.room.view())).toBeUndefined();
    await expect(move(viewer.room, viewer.conn, view.current, { pass: true })).rejects.toMatchObject({
      code: ErrorCode.PERMISSION_DENIED,
    });
    for (let i = 0; i < 4; i++) {
      const match = view.current;
      if (!match) throw new Error("Không còn ván");
      const p = find(match.turnPlayer);
      expect(boardOf(match).reveal).toBeUndefined();
      view = await move(p.room, p.conn, match, { clue: `Điều tôi nghĩ đến ${i}` });
    }
    const discussion = view.current;
    if (!discussion) throw new Error("Thiếu lượt thảo luận");
    expect(boardOf(discussion)).toMatchObject({ phase: Phase.DISCUSSION, candidates: [], readyToVote: [] });
    expect(discussion.turnPlayer).toBe(0n);
    await expect(move(viewer.room, viewer.conn, discussion, { readyToVote: true })).rejects.toMatchObject({
      code: ErrorCode.PERMISSION_DENIED,
    });
    const first = find(21n);
    await expect(move(host, first.conn, discussion, { vote: 22n })).rejects.toMatchObject({
      code: ErrorCode.INVALID_ARGUMENT,
    });
    const ready = await move(host, first.conn, discussion, { readyToVote: true });
    expect(ready.current?.turnDeadlineMs).toBe(discussion.turnDeadlineMs);
    await expect(move(host, first.conn, discussion, { readyToVote: true })).rejects.toMatchObject({
      code: ErrorCode.STALE_STATE,
    });
    const watching = (await viewer.room.view()).current;
    if (!watching) throw new Error("Khán giả mất ván");
    expect(boardOf(watching)).toMatchObject({ readyToVote: [21n], submitted: 0, candidates: [] });
    await Promise.all(players.slice(1, 4).map((p) => move(p.room, p.conn, discussion, { readyToVote: true })));
    const ballot = (await host.view()).current;
    if (!ballot) throw new Error("Thiếu lượt bầu");
    expect(ballot.turn).toBe(discussion.turn + 1n);
    expect(boardOf(ballot)).toMatchObject({ phase: Phase.VOTE, submitted: 0, readyToVote: [] });
    await expect(move(host, first.conn, discussion, { readyToVote: true })).rejects.toMatchObject({
      code: ErrorCode.STALE_STATE,
    });
    const other = players.find((p) => p.id !== spy);
    if (!other) throw new Error("Thiếu dân");
    const firstVote = await move(other.room, other.conn, ballot, { vote: spy });
    expect(handOf(firstVote)?.votedFor).toBe(spy);
    expect(handOf(await find(spy).room.view())?.votedFor).toBe(0n);
    const publicView = await viewer.room.view();
    if (!publicView.current) throw new Error("Khán giả không thấy diễn biến");
    expect(boardOf(publicView.current)).toMatchObject({ submitted: 1, tallies: [] });
    await expect(move(other.room, other.conn, ballot, { vote: spy })).rejects.toMatchObject({
      code: ErrorCode.STALE_STATE,
    });
    const alternate = ballot.players.find((id) => id !== other.id && id !== spy);
    if (!alternate || !firstVote.current) throw new Error("Thiếu ứng viên");
    const changed = await move(other.room, other.conn, firstVote.current, { vote: alternate });
    expect(handOf(changed)?.votedFor).toBe(alternate);
    if (!changed.current) throw new Error("Mất lượt khi đổi phiếu");
    expect(boardOf(changed.current).submitted).toBe(1);
    const cancelled = await move(other.room, other.conn, changed.current, { cancelVote: true });
    if (!cancelled.current) throw new Error("Mất lượt khi hủy phiếu");
    expect(boardOf(cancelled.current).submitted).toBe(0);
    expect(handOf(cancelled)?.votedFor).toBe(0n);
    await Promise.all(
      players
        .slice(0, 4)
        .filter((p) => p !== other)
        .map((p) => move(p.room, p.conn, ballot, { vote: p.id === spy ? other.id : spy })),
    );
    await move(other.room, other.conn, cancelled.current, { vote: spy });
    await waitForTally(host, ballot);
    const [result] = (await host.history()).history;
    if (!result) throw new Error("Thiếu kết quả");
    expect(result.stage).toBe("FINISHED");
    expect(boardOf(result).reveal).toMatchObject({ outcome: Outcome.CITIZENS, spies: [spy] });
    expect(result.scores.filter((s) => s.points === 1n)).toHaveLength(3);
    expect((await viewer.room.history()).history).toHaveLength(0);
    const frames = [];
    for await (const frame of host.frames(result.match)) frames.push(boardOf(frame));
    expect(frames.some((f) => f.phase === Phase.DISCUSSION && f.readyToVote.length === 3)).toBe(true);
    expect(frames.at(-1)?.reveal?.spies).toEqual([spy]);
    expect(frames.slice(0, -2).every((f) => !f.reveal)).toBe(true);
  } finally {
    for (const p of players) {
      await p.room.leave().catch(() => {});
      p.conn.stop();
    }
  }
});

it("mất quyền thoại từ lúc bị loại và không gia hạn ghế chỉ vì cuộc gọi còn mở", async () => {
  const team = [31n, 32n, 33n, 34n, 35n].map((id) => {
    const { conn } = makeClient(h, Number(id), [h.url(id % 2n ? "A" : "B")], { autoSyncBalances: false });
    conn.start();
    return { id, conn, room: new HostedRoom(conn, 6101n) };
  });
  const host = team[0];
  if (!host) throw new Error("Thiếu chủ phòng");
  try {
    await Promise.all(team.map((p) => p.conn.whenReady()));
    const opening = await host.room.create("An");
    for (const [seat, p] of team.entries()) {
      if (p !== host) await p.room.enter(`Bạn ${p.id}`);
      await p.room.takeSeat(seat);
      if (p !== host) await p.room.ready();
    }
    let view = await host.room.start(opening.lastMatch);
    const words = await Promise.all(team.map(async (p) => handOf(await p.room.view())?.word));
    const loser = team[words.findIndex((w) => w && words.filter((x) => x === w).length === 4)];
    if (!loser) throw new Error("Thiếu dân");
    const presence = { kind: VoiceKind.PRESENCE, callId: createActionId(loser.conn.serverNow()), muted: true };
    const before = (await loser.room.view()).members.find((m) => m.userId === loser.id)?.idleDeadlineMs;
    expect((await loser.room.signalVoice(presence)).players.length).toBe(5);
    expect((await loser.room.view()).members.find((m) => m.userId === loser.id)?.idleDeadlineMs).toBe(before);
    for (let i = 0; i < team.length; i++) {
      const match = view.current;
      const player = team.find((p) => p.id === match?.turnPlayer);
      if (!match || !player) throw new Error("Thiếu lượt");
      view = await move(player.room, player.conn, match, { pass: true });
    }
    const discussion = view.current;
    if (!discussion) throw new Error("Thiếu thảo luận");
    await Promise.all(team.map((p) => move(p.room, p.conn, discussion, { readyToVote: true })));
    const ballot = (await host.room.view()).current;
    if (!ballot) throw new Error("Thiếu phiếu");
    await Promise.all(
      team.map((p) => move(p.room, p.conn, ballot, { vote: p === loser ? (p.id === 31n ? 32n : 31n) : loser.id })),
    );
    await waitForTally(host.room, ballot);
    const eliminated = await loser.room.view();
    expect(eliminated.current).toBeDefined();
    expect(eliminated.voicePlayers).toEqual([]);
    await expect(loser.room.signalVoice(presence)).rejects.toMatchObject({ code: ErrorCode.PERMISSION_DENIED });
    const survivor = team.find((p) => p !== loser);
    if (!survivor) throw new Error("Thiếu ghế");
    const remaining = await survivor.room.view();
    expect(remaining.voicePlayers).toHaveLength(4);
    expect(remaining.voicePlayers).not.toContain(loser.id);
    await expect(
      survivor.room.signalVoice({
        kind: VoiceKind.OFFER,
        callId: createActionId(survivor.conn.serverNow()),
        peer: loser.id,
        peerCallId: presence.callId,
        exchangeId: createActionId(survivor.conn.serverNow()),
        sdp: "v=0\r\nm=audio 9 UDP/TLS/RTP/SAVPF 111\r\n",
      }),
    ).rejects.toMatchObject({ code: ErrorCode.PERMISSION_DENIED });
  } finally {
    for (const p of team) {
      p.conn.stop();
    }
  }
});

it.each([3, 12])("bàn %i người, khán giả, đủ phiếu và kết quả hai phe", { timeout: 155_000 }, async (size) => {
  const group = Array.from({ length: size + 1 }, (_, i) => {
    const id = BigInt(51 + i);
    const { conn } = makeClient(h, Number(id), [h.url(i % 2 ? "A" : "B")], { autoSyncBalances: false });
    conn.start();
    return { id, conn, room: new HostedRoom(conn, 6100n) };
  });
  const host = group[0],
    viewer = group[size];
  if (!host || !viewer) throw new Error("Thiếu chủ phòng hoặc khán giả");
  const players = group.slice(0, size);
  try {
    await Promise.all(group.map((p) => p.conn.whenReady()));
    const opening = await host.room.create("Trưởng nhóm");
    expect(opening.capacity).toBe(12);
    for (const [seat, p] of players.entries()) {
      if (p !== host) await p.room.enter(`Bạn ${p.id}`);
      await p.room.takeSeat(seat);
      if (p !== host) await p.room.ready();
    }
    await viewer.room.enter("Quan sát", RoomRole.OBSERVER);
    await expect(viewer.room.takeSeat(12)).rejects.toThrow();
    let state = await host.room.start(opening.lastMatch);
    expect(state.current?.players).toHaveLength(size);
    expect(state.voicePlayers).toHaveLength(size);
    expect(handOf(await viewer.room.view())).toBeUndefined();
    const words = await Promise.all(players.map(async (p) => handOf(await p.room.view())?.word));
    const spyCount = size === 3 ? 1 : 3;
    const whites = players.filter((_, i) => words[i] === "");
    expect(whites).toHaveLength(size === 3 ? 0 : 1);
    if (!state.current) throw new Error("Chưa mở ván");
    expect(boardOf(state.current)).toMatchObject({
      spyCount,
      whiteCount: whites.length,
      citizenCount: size - spyCount - whites.length,
    });
    const chat = new ChatClient(viewer.conn);
    expect((await chat.history(6100n)).messages.at(-1)?.text).toContain(
      `${size} người chơi · ${size - spyCount - whites.length} Dân · ${spyCount} Gián điệp · ${whites.length} Mr. White`,
    );
    const spies = players.filter((_, i) => words.filter((w) => w === words[i]).length === spyCount);
    expect(spies).toHaveLength(spyCount);
    let active = players;
    for (const spy of [...whites, ...spies]) {
      for (let i = 0; i < active.length; i++) {
        const match = state.current;
        const p = active.find((p) => p.id === match?.turnPlayer);
        if (!p || !match) throw new Error("Thiếu lượt mô tả");
        state = await move(p.room, p.conn, match, { pass: true });
      }
      const discussion = state.current;
      if (!discussion) throw new Error("Thiếu thảo luận");
      expect(boardOf(discussion).phase).toBe(Phase.DISCUSSION);
      await Promise.all(active.map((p) => move(p.room, p.conn, discussion, { readyToVote: true })));
      const ballot = (await viewer.room.view()).current;
      if (!ballot) throw new Error("Thiếu lượt bầu");
      expect(boardOf(ballot).candidates).toHaveLength(active.length);
      const other = active.find((p) => p !== spy);
      if (!other) throw new Error("Thiếu ứng viên khác");
      await Promise.all(active.map((p) => move(p.room, p.conn, ballot, { vote: p === spy ? other.id : spy.id })));
      await waitForTally(host.room, ballot);
      if (whites.includes(spy)) {
        const guess = (await spy.room.view()).current;
        if (!guess) throw new Error("Thiếu lượt đoán");
        expect(boardOf(guess).phase).toBe(Phase.GUESS);
        expect(guess.turnPlayer).toBe(spy.id);
        await move(spy.room, spy.conn, guess, { guess: "Đoán sai" });
      }
      active = active.filter((p) => p !== spy);
      state = await host.room.view();
    }
    const result = (await host.room.history()).history[0];
    if (!result) throw new Error("Thiếu kết quả");
    expect(boardOf(result).reveal?.outcome).toBe(Outcome.CITIZENS);
    expect(result.scores.filter((s) => s.points === 1n)).toHaveLength(size - spyCount - whites.length);
  } finally {
    for (const p of group.reverse()) {
      await p.room.leave().catch(() => {});
      p.conn.stop();
    }
  }
});
