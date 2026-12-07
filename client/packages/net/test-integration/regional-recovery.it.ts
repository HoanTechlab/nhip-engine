import { randomUUID } from "node:crypto";
import { writeFile } from "node:fs/promises";
import { setTimeout as delay } from "node:timers/promises";
import { create, fromBinary, toBinary } from "@bufbuild/protobuf";
import { BalanceEventSchema, Currency, EnvelopeSchema, ErrorCode, RoundBetRequestSchema, RoundOp } from "@bzn/protocol";
import { expect, it } from "vitest";
import { BznNetError, type Connection, type ResyncedEvent } from "../src/index.js";
import {
  accessClaims,
  actionId,
  type Cell,
  client,
  command,
  forward,
  identityPost,
  registerPlayer,
  room,
  roomOwner,
  sql,
  transfer,
  until,
  walletOwners,
} from "./support/two-cells.js";

function enabled(name: string) {
  return [name, "all"].includes(process.env.BZN_REGION_DRILL ?? "");
}

async function evidence(name: string, values: object) {
  const path = new URL(`../../../../local/two-cells/region-${name}.json`, import.meta.url);
  await writeFile(path, JSON.stringify(values, null, 2), { mode: 0o600 });
}

type Login = Awaited<ReturnType<typeof registerPlayer>>;

async function withCells(
  scenario: (ctx: {
    urls: Record<Cell, string>;
    identity: Record<Cell, number>;
    login: Login;
    connect: (...cells: Cell[]) => Connection;
  }) => Promise<void>,
) {
  const forwards: (() => void)[] = [];
  const sockets: Connection[] = [];
  try {
    await walletOwners(2);
    const [idA, idB, gwA, gwB] = await Promise.all([
      forward("a", "identity", 18081, forwards),
      forward("b", "identity", 18081, forwards),
      forward("a", "gateway", 18082, forwards),
      forward("b", "gateway", 18082, forwards),
    ]);
    const url = (port: number) => `ws://127.0.0.1:${port}/ws`;
    const urls = { a: url(gwA), b: url(gwB) };
    const login = await registerPlayer(idA, idB);
    const connect = (...cells: Cell[]) => {
      const socket = client(
        cells.map((cell) => urls[cell]),
        () => login.token,
      );
      sockets.push(socket);
      socket.start();
      return socket;
    };
    await scenario({ urls, identity: { a: idA, b: idB }, login, connect });
  } finally {
    for (const socket of sockets) socket.stop();
    for (const stop of forwards) stop();
  }
}

async function enter(conn: Connection, roomId = room) {
  await until(
    "WebSocket và ảnh chụp phòng sẵn sàng",
    async () => {
      if (conn.state !== "ready") return false;
      try {
        await conn.joinRoom(roomId);
        return true;
      } catch (error) {
        if (error instanceof BznNetError && error.retryable) return false;
        throw error;
      }
    },
    Boolean,
  );
}

async function reconcile(user: string, expected: string) {
  expect(user).toMatch(/^\d+$/);
  expect(
    await sql(
      "ledger",
      `SELECT count(*), sum(amount) FROM tx_registry WHERE state = 1 AND debit_account = bzn_wallet_account_id(1, ${user}, 1)`,
    ),
  ).toBe(expected);
}

async function checkIdentity(port: number, login: Login) {
  const grant = await identityPost(port, "refresh", {}, login.refreshCookie);
  expect(accessClaims(((await grant.json()) as { accessToken: string }).accessToken).sub).toBe(login.user);
}

it.runIf(enabled("leaf"))(
  "ngắt riêng liên kết leaf, giữ hai cụm sống và chuyển đúng phòng",
  async () => {
    await withCells(async ({ urls, identity, login, connect }) => {
      const old = await roomOwner();
      const lost: Cell = old.node.startsWith("room-a-") ? "a" : "b";
      const other: Cell = lost === "a" ? "b" : "a";
      const player = connect(lost, other);
      const peer = connect(other);
      const syncs: ResyncedEvent[] = [];
      player.on("resynced", (event) => syncs.push(event));
      await Promise.all([enter(player), enter(peer)]);
      const first = actionId();
      const initialTransfer = await transfer(player, first, 100n);
      const placementEpoch = Number(await sql("journal", "SELECT placement_epoch FROM room_placement WHERE room_id=1"));

      try {
        const start = performance.now();
        await command("leaf-off", lost);
        const pending = transfer(player, actionId(), 25n).then((id) => ({
          id,
          ms: Math.round(performance.now() - start),
        }));
        const handoff = until("chuyển phòng sang ô còn đường vùng", roomOwner, (head) =>
          head.node.startsWith(`room-${other}-`),
        ).then((head) => ({ head, ms: Math.round(performance.now() - start) }));
        const [moved, action] = await Promise.all([handoff, pending]);
        expect(moved.head.epoch).toBe(old.epoch + 1);
        expect(moved.ms).toBeLessThan(10_000);
        expect(player.currentUrl).toBe(urls[other]);
        expect(syncs.at(-1)?.snapshots.map((v) => v.roomId)).toEqual([room]);
        expect(await transfer(peer, first, 100n)).toBe(initialTransfer);
        expect(action.id).not.toBe(initialTransfer);
        await walletOwners(2);
        // API Kubernetes và HTTP Identity của ô mất leaf vẫn truy cập được.
        expect(await command("kube", lost, "get", "deployment/room", "-o", "jsonpath={.status.readyReplicas}")).toBe(
          "1",
        );
        await checkIdentity(identity[lost], login);
        expect(await sql("journal", "SELECT active_cell, placement_epoch FROM room_placement WHERE room_id=1")).toBe(
          `${other}|${placementEpoch + 1}`,
        );
        await command("leaf-on", lost);
        const restored = connect(lost);
        await enter(restored);
        const snapshot = await peer.getBalances();
        expect(snapshot.find((entry) => entry.currency === Currency.VIN)?.amount).toBe(875n);
        expect(await restored.getBalances()).toEqual(snapshot);
        expect(await roomOwner()).toEqual(moved.head);
        await reconcile(login.user, "2|125");
        await evidence("leaf", {
          lost,
          roomMs: moved.ms,
          actionMs: action.ms,
          placementEpochBefore: placementEpoch,
          placementEpochAfter: placementEpoch + 1,
          holds: 2,
          balance: 875,
        });
      } finally {
        await command("leaf-on", lost);
      }
    });
  },
  90_000,
);

it.runIf(enabled("db"))(
  "từ chối khi thiếu bản sao và tiếp tục vé qua bản chính mới",
  async () => {
    await withCells(async ({ identity, login, connect }) => {
      const a = connect("a", "b");
      const b = connect("b", "a");
      await Promise.all([enter(a), enter(b)]);
      const states: string[] = [];
      a.on("state", ({ state }) => states.push(state));
      a.on("error", ({ error }) => states.push(String(error)));
      const first = actionId();
      const initialTransfer = await transfer(a, first, 100n);
      const old = await command("postgres", "primary");
      const witness = old === "bzn-mc-db-r2" ? "bzn-mc-db-r1" : "bzn-mc-db-r2";
      const redundant = actionId();
      let duringQuorum = "";
      await command("postgres", "pause-voter", witness);
      try {
        await expect(command("postgres", "failover")).rejects.toThrow(/bằng chứng|paused|timed out/);
        expect(await command("postgres", "primary")).toBe(old);
        duringQuorum = await transfer(b, redundant, 25n);
      } finally {
        await command("postgres", "resume-voter", witness);
      }
      await until(
        "hai bản sao ghi đồng bộ",
        async () =>
          (await command("postgres", "status")).split("\n").filter((line) => line.includes("|streaming|quorum|"))
            .length,
        (v) => v === 2,
      );

      await command("postgres", "stage");
      await expect(command("postgres", "prepare")).rejects.toThrow(/chuyển đang dở/);
      const started = performance.now();
      const switched = command("postgres", "complete").then((line) => ({
        parts: line.split("|"),
        ms: Math.round(performance.now() - started),
      }));
      const late = actionId();
      const following = (async () => {
        await until(
          "bản chính cũ đã tách mạng",
          () => command("postgres", "fenced", old),
          (v) => v === "yes",
        );
        const id = await transfer(b, late, 50n);
        return { id, ms: Math.round(performance.now() - started) };
      })();
      const [
        {
          parts: [fenced, promoted, wal],
          ms,
        },
        action,
      ] = await Promise.all([switched, following]);
      expect(fenced).toBe(old);
      expect(promoted).toBe(await command("postgres", "primary"));
      expect(promoted).not.toBe(old);
      expect(wal).toMatch(/^[0-9A-F]+\/[0-9A-F]+$/);
      await waitForRoom(a).catch((error: unknown) => {
        throw new Error(
          `Phiên qua A ở ${a.state}, nhớ ${a.joinedRooms.length} phòng, trạng thái cuối ${states.slice(-10)}`,
          { cause: error },
        );
      });
      expect(await transfer(a, first, 100n)).toBe(initialTransfer);
      expect(await transfer(a, redundant, 25n)).toBe(duringQuorum);
      expect(await transfer(a, late, 50n)).toBe(action.id);
      await checkIdentity(identity.b, login);
      await reconcile(login.user, "3|175");
      await command("postgres", "rejoin");
      expect(
        (await command("postgres", "status")).split("\n").filter((line) => line.includes("|streaming|quorum|")),
      ).toHaveLength(2);
      await walletOwners(2);
      const snapshot = await a.getBalances();
      expect(snapshot.find((v) => v.currency === Currency.VIN)?.amount).toBe(825n);
      await until(
        "hai gateway cùng đọc sổ sau đổi DB",
        async () => b.state,
        (state) => state === "ready",
      );
      expect(await b.getBalances()).toEqual(snapshot);
      await evidence("db", {
        fenced,
        promoted,
        wal,
        failoverMs: ms,
        actionMs: action.ms,
        anAckPreserved: true,
        holds: 3,
        balance: 825,
        rejoined: true,
        resumedFromEvidence: true,
      });
    });
  },
  140_000,
);

async function waitForRoom(conn: Connection) {
  await until(
    "phiên vào lại phòng",
    async () => [conn.state, conn.joinedRooms.length],
    ([state, rooms]) => state === "ready" && rooms === 1,
  );
}

async function streamCount() {
  return (JSON.parse(await command("stream-info")) as { state: { messages: number } }).state.messages;
}

async function streamEvent(seq: number) {
  const message = JSON.parse(await command("stream-get", String(seq))) as { data: string };
  const frame = fromBinary(EnvelopeSchema, Buffer.from(message.data, "base64"));
  return fromBinary(BalanceEventSchema, frame.body);
}

it.runIf(enabled("stream"))(
  "tái tạo toàn stream và phát lại đúng mã sự kiện qua mốc đã lưu",
  async () => {
    await withCells(async ({ login, connect }) => {
      const a = connect("a");
      const b = connect("b");
      await Promise.all([enter(a), enter(b)]);
      const from = await sql("ledger", "SELECT clock_timestamp()::text");
      const baseline = await streamCount();
      await transfer(a, actionId(), 60n);
      await transfer(b, actionId(), 25n);
      await until("hai sự kiện số dư được ghi bền", streamCount, (count) => count === baseline + 2);
      const before = await Promise.all([streamEvent(baseline + 1), streamEvent(baseline + 2)]);
      await command("stream-reset");
      expect(await streamCount()).toBe(0);
      const job = randomUUID();
      expect(await command("replay-balances", job, from)).toBe("2|t");
      await until("hai sự kiện cũ xuất hiện trong stream mới", streamCount, (count) => count === 2);
      const after = await Promise.all([streamEvent(1), streamEvent(2)]);
      expect(after.sort((x, y) => x.eventId.localeCompare(y.eventId))).toEqual(
        before.sort((x, y) => x.eventId.localeCompare(y.eventId)),
      );
      expect(await command("replay-balances", job, from)).toBe("2|t");
      expect(await streamCount()).toBe(2);
      const balances = await a.refreshBalances();
      expect(balances.find((v) => v.currency === Currency.VIN)?.amount).toBe(915n);
      expect(await b.getBalances()).toEqual(balances);
      await reconcile(login.user, "2|85");
      await evidence("stream", { replayed: 2, sameEventIds: true, checkpoint: "completed", balance: 915 });
    });
  },
  90_000,
);

it.runIf(process.env.BZN_REGION_DRILL === "move")(
  "phân công lại phòng đang nhận cược và bảo toàn mã giao dịch",
  async () => {
    await withCells(async ({ login, connect }) => {
      const testRoom = 3n;
      const head = await roomOwner(testRoom);
      const from: Cell = head.node.startsWith("room-a-") ? "a" : "b";
      const target: Cell = from === "a" ? "b" : "a";
      const player = connect(from);
      const peer = connect(target);
      await Promise.all([enter(player, testRoom), enter(peer, testRoom)]);
      const first = actionId();
      const receipt = await transfer(player, first, 10n, testRoom);
      const epoch = await sql("journal", "SELECT placement_epoch FROM room_placement WHERE room_id=3");
      try {
        const start = performance.now();
        const sent = transfer(player, actionId(), 15n, testRoom);
        const expectedEpoch = String(Number(epoch) + 1);
        expect(await command("move-room", "3", epoch, target, from)).toBe(expectedEpoch);
        const owner = await until(
          "ô đích nhận phòng",
          () => roomOwner(testRoom),
          (v) => v.node.startsWith(`room-${target}-`),
        );
        expect(owner.epoch).toBe(head.epoch + 2);
        const elapsed = Math.round(performance.now() - start);
        expect(elapsed).toBeLessThan(10_000);
        await expect(command("move-room", "3", epoch, from, target)).rejects.toThrow();
        expect(await transfer(peer, first, 10n, testRoom)).toBe(receipt);
        expect(await sent).not.toBe(receipt);
        await reconcile(login.user, "2|25");
        const balance = await player.getBalances();
        expect(await peer.getBalances()).toEqual(balance);
        expect(balance.find((v) => v.currency === Currency.VIN)?.amount).toBe(975n);
        await evidence("move", { from, target, ms: elapsed, holds: 2, balance: 975 });
      } finally {
        const latest = await sql("journal", "SELECT placement_epoch FROM room_placement WHERE room_id=3");
        await command("move-room", "3", latest, "b", "a");
      }
    });
  },
  90_000,
);

async function replicationMode() {
  const [mode, age] = (await command("dr", "status")).split("|");
  return { mode, lagMs: Number(age) };
}

function approveReplication() {
  return until(
    "người vận hành nhận đủ mẫu DR mới để mở cổng",
    async () =>
      command("dr", "approve").then(
        () => true,
        () => false,
      ),
    Boolean,
  );
}

function newBet(conn: Connection, roomId: bigint) {
  const request = create(RoundBetRequestSchema, {
    actionId: actionId(),
    round: 1n,
    amount: 1n,
    currency: Currency.VIN,
  });
  return conn.request(RoundOp.BET, toBinary(RoundBetRequestSchema, request), { room: roomId });
}

it.runIf(process.env.BZN_REGION_DRILL === "dr")(
  "hạ tải rồi đóng cổng nhận vé khi bản sao bất đồng bộ tụt hoặc mất mẫu",
  async () => {
    await command("dr", "up");
    await withCells(async ({ login, connect }) => {
      const a = connect("a");
      const b = connect("b");
      await Promise.all([enter(a, 2n), enter(b, 3n)]);
      await command("dr", "enable", "2");
      try {
        await approveReplication();
        await delay(5_000);
        const idle = await replicationMode();
        expect(idle.mode).toBe("open");
        expect(idle.lagMs).toBeLessThan(3_000);
        const first = actionId();
        const receipt = await transfer(a, first, 10n, 2n);
        await command("dr", "pause-replay");
        const lag = await until("hạ ngân sách cho lệnh mới", replicationMode, (value) => value.mode === "limited");
        expect(lag.lagMs).toBeGreaterThan(5_000);
        await until(
          "đầu giây PostgreSQL để so ngân sách của hai phòng",
          async () =>
            Number(await sql("journal", "SELECT mod(floor(extract(epoch FROM clock_timestamp())*1000),1000)")),
          (ms) => ms < 180,
        );
        const limited = await Promise.allSettled([
          newBet(a, 2n),
          newBet(b, 3n),
          newBet(a, 2n),
          newBet(b, 3n),
          newBet(a, 2n),
          newBet(b, 3n),
        ]);
        const accepted = limited.filter((value) => value.status === "fulfilled").length;
        expect(accepted).toBe(2);
        for (const value of limited) {
          if (value.status === "rejected") expect(value.reason).toMatchObject({ code: ErrorCode.RATE_LIMITED });
        }
        const stopped = await until(
          "dừng nhận do chậm áp WAL quá 30 giây",
          replicationMode,
          (value) => value.mode === "blocked" && value.lagMs > 30_000,
          37_000,
        );
        expect(await transfer(a, first, 10n, 2n)).toBe(receipt);
        await expect(newBet(b, 3n)).rejects.toMatchObject({ code: ErrorCode.UNAVAILABLE });
        await command("dr", "resume-replay");
        await until("DR đuổi kịp WAL", replicationMode, (value) => value.lagMs < 3_000);
        expect((await replicationMode()).mode).toBe("blocked");
        await approveReplication();

        const monitorStop = performance.now();
        await command("dr", "stop-monitor");
        await until("dừng nhận vì mẫu hết hạn", replicationMode, (value) => value.mode === "blocked", 7_000);
        const expiredMs = Math.round(performance.now() - monitorStop);
        expect(await transfer(a, first, 10n, 2n)).toBe(receipt);
        await expect(newBet(b, 3n)).rejects.toMatchObject({ code: ErrorCode.UNAVAILABLE });
        const pending = transfer(b, actionId(), 5n, 3n);
        await command("dr", "start-monitor");
        await approveReplication();
        expect(await pending).not.toBe(receipt);
        await reconcile(login.user, "4|17");
        const snapshot = await a.getBalances();
        expect(snapshot.find((value) => value.currency === Currency.VIN)?.amount).toBe(983n);
        expect(await b.getBalances()).toEqual(snapshot);
        expect(
          await sql(
            "journal",
            "SELECT count(*) FROM pg_stat_replication WHERE application_name = 'mc_dr' AND sync_state = 'async'",
          ),
        ).toBe("1");
        await evidence("dr", {
          idleLagMs: idle.lagMs,
          limitedAtMs: lag.lagMs,
          stoppedAtMs: stopped.lagMs,
          staleSampleBlockedAfterMs: expiredMs,
          acceptedDuringLimited: accepted,
          rateLimited: limited.length - accepted,
          finalBalance: 983,
        });
      } finally {
        await command("dr", "resume-replay");
        await command("dr", "start-monitor");
        await command("dr", "disable");
      }
    });
  },
  120_000,
);
