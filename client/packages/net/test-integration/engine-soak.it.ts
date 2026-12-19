import { appendFile, writeFile } from "node:fs/promises";
import { setTimeout as sleep } from "node:timers/promises";
import { Currency, QueuePhase } from "@bzn/protocol";
import { expect, it } from "vitest";
import { type Connection, HostedRoom, InstantRoom, Lobby, RankedQueue } from "../src/index.js";
import { Harness, makeClient, waitFor } from "./support/harness.js";
import { actionId } from "./support/two-cells.js";
import { wordChainRound, wordRoom } from "./support/word-chain-soak.js";

const wordJar = process.env.BZN_SOAK_WORD_JAR;
const seconds = Number(process.env.BZN_SOAK_SECONDS ?? 0);
const players = 128,
  rooms = 16;
const periodMs = 16_000;
const report = process.env.BZN_SOAK_REPORT;
function timed(points: number[]) {
  const values = [...points].sort((a, b) => a - b);
  const at = (q: number) => Number(values[Math.ceil(values.length * q) - 1]?.toFixed(2));
  return { n: values.length, p50: at(0.5), p99: at(0.99), max: at(1) };
}

async function teamRound(h: Harness, people: Connection[], id: bigint) {
  await h.teams(true);
  const group = people.slice(0, 4).map((p) => new HostedRoom(p, id));
  const [host, other, mate] = group;
  if (!host || !other || !mate) throw new Error("Thiếu thành viên");
  const fresh = await host.create("An");
  for (const [i, p] of group.entries()) {
    if (i) await p.enter(`Bạn ${i}`);
    await p.takeSeat(i);
    await p.ready();
  }
  const match = (await host.start(fresh.lastMatch)).lastMatch;
  const delivered = [0, 0, 0, 0];
  const stop = group.map((room, i) =>
    room.watchTeam(match, () => {
      delivered[i] = (delivered[i] ?? 0) + 1;
    }),
  );
  try {
    await host.teamChat(match, `Trận ${match}`);
    await waitFor("đội nhận qua cổng", () => delivered[0] === 1 && delivered[2] === 1, 5000);
    expect((await mate.teamHistory(match)).messages).toHaveLength(1);
    expect((await other.teamHistory(match)).messages).toHaveLength(0);
    await mate.play(match, 0n, actionId(), 1, Uint8Array.of(127));
    expect((await mate.replay(match)).frames.map((f) => f.stage)).toEqual(["PLAYING", "PLAYING", "FINISHED"]);
    expect(delivered).toEqual([1, 0, 1, 0]);
  } finally {
    for (const off of stop) off();
  }
  for (const member of group) await member.leave();
}

async function pairRound(h: Harness, people: Connection[], id: bigint) {
  await h.teams(false);
  if (!people[4] || !people[5]) throw new Error("Thiếu người chơi");
  const first = new RankedQueue(people[4], id),
    second = new RankedQueue(people[5], id);
  const a = await first.find("A");
  const b = await second.find("B");
  expect(b.phase).toBe(QueuePhase.OFFERED);
  expect((await first.accept(await first.poll(a))).phase).toBe(QueuePhase.CONFIRMED);
  // Nếu tác vụ công bố đang khóa phòng, chờ lại đúng vé trong giới hạn lời ghép.
  const confirmed = await second.wait(await second.accept(b), AbortSignal.timeout(22_000));
  expect(confirmed.phase).toBe(QueuePhase.MATCHED);
  const host = await first.join(a),
    other = await second.join(b);
  const match = confirmed.match;
  await host.play(match, 0n, actionId(), 1, Uint8Array.of(1));
  const key = actionId();
  for (let i = 0; i < 2; i++) await other.play(match, 1n, key, 1, Uint8Array.of(126));
  expect((await first.poll(a)).phase).toBe(QueuePhase.CLOSED);
  expect((await second.poll(b)).phase).toBe(QueuePhase.CLOSED);
  await host.leave();
  await other.leave();
  let frames = 0;
  for await (const frame of other.frames(match)) {
    expect(frame.index).toBe(BigInt(frames++));
  }
  expect(frames).toBe(4);
}

it.runIf(seconds > 0)(
  "giữ hai cổng, hai nút, theo dõi từng cửa sổ và đối soát cả phiên",
  async () => {
    if (!Number.isInteger(seconds) || seconds < 32 || seconds > 24 * 3600 || !report)
      throw new Error("Cần thời lượng 32–86400 giây và tệp kết quả");
    const rounds = Math.ceil((seconds * 1000) / periodMs);
    await writeFile(report, "", { flag: "wx" });
    const save = async (row: Record<string, unknown>) => appendFile(report, `${JSON.stringify(row)}\n`);
    const sample = wordJar ? { jar: wordJar, moduleId: "word-chain", capacity: 4 } : undefined;
    const h = await Harness.start("journal", players, rooms, 1, 2, 0, 0, sample);
    const peers: Connection[] = [];
    const times: number[] = [];
    const tails: number[] = [];
    const listings: number[] = [];
    const hosted: number[] = [];
    const subscriptions: (() => void)[] = [];
    let confirmedMs: number;
    let completed = 0,
      duplicates = 0,
      disconnects = 0,
      refreshes = 0,
      roomMessages = 0,
      hallMessages = 0;
    try {
      await h.enableHosted();
      await h.startSeason();
      const id = (await h.roundRoom()) + 100n;
      const cfg = {
        version: 1,
        expiresAtMs: Date.now() + (seconds + 3600) * 1000,
        gatewayUrls: [h.url("A"), h.url("B")],
        games: [
          { id: "test-counter", name: "Thử" },
          { id: "test-instant", name: "Lượt" },
        ],
      };
      const clients = Array.from({ length: players }, (_, i) => {
        const conn = makeClient(h, 21 + i, [h.url((i + Math.floor(i / rooms)) % 2 ? "B" : "A")]).conn;
        peers.push(conn);
        const room = 10000n + BigInt(i % rooms);
        const lobby = new Lobby(conn, cfg);
        const game = new InstantRoom(conn, room);
        conn.on("disconnected", () => {
          disconnects++;
        });
        subscriptions.push(
          lobby.watchChat(room, () => {
            roomMessages++;
          }),
          lobby.watchChat(0n, () => {
            hallMessages++;
          }),
        );
        return { conn, game, lobby, room };
      });
      for (let i = 0; i < players; i += 16) {
        await Promise.all(
          clients.slice(i, i + 16).map(async (p) => {
            p.conn.start();
            await p.conn.whenReady();
            await p.lobby.list();
            await p.game.join();
          }),
        );
      }
      const leader = clients[0];
      if (!leader) throw new Error("Thiếu máy khách");
      await expect.poll(async () => (await leader.lobby.list()).onlinePlayers, { timeout: 15_000 }).toBe(players);
      const started = performance.now();
      await save({
        kind: "start",
        wordChain: Boolean(sample),
        seconds,
        players,
        rooms,
        rounds,
        rate: (players * 1000) / periodMs,
        nodes: 2,
        gateways: 2,
      });
      for (let round = 0; round < rounds; round++) {
        const due = started + round * periodMs;
        const job = async () => {
          const begin = performance.now();
          if (round % 2 === 0) await teamRound(h, peers, id);
          else await pairRound(h, peers, id);
          hosted.push(performance.now() - begin);
        };
        const play = async (i: number) => {
          const p = clients[i];
          if (!p) throw new Error("Thiếu máy khách");
          const target = due + (i * periodMs) / players;
          await sleep(Math.max(0, Math.ceil(target - performance.now())));
          if (round > 0 && round % 15 === 0) await p.conn.reauthenticate();
          const before = performance.now();
          const key = actionId();
          const spin = () => p.game.spin(key, 10n, Currency.VIN, Uint8Array.of(2));
          const receipt = await spin();
          const end = performance.now();
          if (receipt.payout !== 2n) throw new Error("Sai thưởng");
          completed++;
          times.push(end - before);
          tails.push(end - target);
          if (i === round % players) {
            expect(await spin()).toEqual(receipt);
            duplicates++;
          }
          if (i < rooms) {
            const t = performance.now();
            const list = await p.lobby.list();
            if (list.onlinePlayers !== players) throw new Error("Sai số người trực tuyến");
            listings.push(performance.now() - t);
          }
          if (i >= rooms && i < 2 * rooms) await p.lobby.chat(p.room, `Tin ${round}`);
          if (i === 2 * rooms) await p.lobby.chat(0n, `Sảnh ${round}`);
        };
        let word: Awaited<ReturnType<typeof wordChainRound>> | undefined;
        const hostedJob = job();
        const turns = clients.map(async (_, i) => {
          if (sample && i === 6) {
            word = await wordChainRound(peers.slice(6, 10), round, () => play(i));
          } else await play(i);
        });
        const batch = await Promise.allSettled([hostedJob, ...turns]);
        for (const item of batch) if (item.status === "rejected") throw item.reason;
        if (round > 0 && round % 15 === 0) {
          refreshes++;
        }
        await waitFor(
          "đủ tin",
          () => roomMessages === players * (round + 1) && hallMessages === players * (round + 1),
          5000,
        );
        const status = word ? await h.soakRoom(wordRoom) : undefined;
        if (word) expect(status).toMatchObject({ empty: true, members: 0, seats: 0, actions: word.moves });
        const elapsedMs = Math.round(performance.now() - started);
        await save({
          kind: "window",
          word: word && { ...word, ...status },
          round,
          elapsedMs,
          completed,
          duplicates,
          disconnects,
          roomMessages,
          hallMessages,
          spin: timed(times.slice(-players)),
          scheduled: timed(tails.slice(-players)),
          hostedMs: Math.round(hosted.at(-1) ?? 0),
          rssMiB: Math.round(process.memoryUsage().rss / 1048576),
        });
        if (round % 15 === 0) console.log({ round, elapsedMs, completed, disconnects });
      }
      await sleep(Math.max(0, Math.ceil(started + seconds * 1000 - performance.now())));
      const elapsedMs = Math.round(performance.now() - started);
      await save({ kind: "draining", elapsedMs, completed, disconnects });
      for (let i = 0; i < players; i += 16) {
        await Promise.all(
          peers.slice(i, i + 16).map(async (conn) => {
            const balances = await conn.refreshBalances();
            expect(balances.find((v) => v.currency === Currency.VIN)?.amount).toBe(100000n - 8n * BigInt(rounds));
            expect(balances.find((v) => v.currency === Currency.XU)?.amount).toBe(80n);
          }),
        );
      }
      const traffic = await h.traffic();
      const total = players * rounds;
      // Bảo toàn thống kê lúc dừng tải dù bước kiểm nhật ký bị gián đoạn.
      const totals = {
        elapsedMs,
        total,
        completed,
        duplicates,
        refreshes,
        disconnects,
        traffic,
        spin: timed(times),
        scheduled: timed(tails),
        hosted: timed(hosted),
        lobby: timed(listings),
        roomMessages,
        hallMessages,
      };
      await save({ kind: "totals", ...totals });
      const audit = await h.walletAudit();
      await save({ kind: "audit", ...totals, audit });
      expect(elapsedMs).toBeGreaterThanOrEqual(seconds * 1000);
      expect(completed).toBe(total);
      expect(disconnects).toBe(0);
      expect(traffic).toMatchObject({
        rooms,
        owners: 2,
        intents: total,
        resolved: total,
        broken: 0,
        overloaded: 0,
        finished: total,
        rejected: 0,
        roomErrors: 0,
      });
      expect(audit).toMatchObject({
        actions: total,
        spins: total,
        unfinishedOrRefused: 0,
        entries: 4 * players + 3 * total,
        players: players * 100000 - 8 * total,
        pot: total,
        unbalanced: false,
        held: 0,
        errors: 0,
        backlog: 0,
      });
      expect(audit.online).toBe(audit.batches);
      confirmedMs = elapsedMs;
    } catch (error) {
      await save({ kind: "failed", completed, disconnects, duplicates });
      throw error;
    } finally {
      for (const off of subscriptions) off();
      for (const p of peers) p.stop();
      await h.stop();
    }
    // Chỉ cho --check đọc kết quả đạt sau khi dừng máy chủ và kiểm không còn container của phiên.
    await save({ kind: "passed", elapsedMs: confirmedMs });
  },
  (seconds + 1800) * 1000,
);
