import { create, toBinary } from "@bufbuild/protobuf";
import {
  Currency,
  EnvelopeSchema,
  ErrorCode,
  InstantOp,
  RoundActionSchema,
  RoundOp,
  SpinRequestSchema,
  SystemOp,
  WalletOp,
} from "@bzn/protocol";
import { BalanceStore, bindConnection } from "@bzn/state";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import {
  type Connection,
  ConnectionLostError,
  InsufficientFundsError,
  NotConnectedError,
  RateLimitedError,
  RequestTimeoutError,
  type ResyncedEvent,
} from "../src/index.js";
import { betBody, OP_ECHO, OP_PLACE_BET, OP_REJECT, OP_ROOM_EVENT } from "./support/fake-gateway.js";
import { GW_A, GW_B, makeRig, tick } from "./support/rig.js";

const USER = BigInt(42);
const ROOM = BigInt(7);

beforeEach(() => {
  vi.useFakeTimers();
});
afterEach(() => {
  vi.useRealTimers();
});

describe("handshake", () => {
  it("dùng V1 với máy cũ, thoả thuận V2 và trần gói với máy mới", async () => {
    for (const version of [1, 2]) {
      const r = makeRig();
      r.a.helloVersion = version;
      r.a.helloLimit = version === 1 ? 0 : 1024;
      const conn = r.make();
      conn.start();
      await tick();
      expect(r.a.offeredVersion).toBe(2);
      expect(conn.protocolVersion).toBe(version);
      expect(conn.maxFrameBytes).toBe(version === 1 ? 65536 : 1024);
      const body = new Uint8Array(conn.maxFrameBytes);
      await expect(conn.sendAction(OP_PLACE_BET, ROOM, body, "oversize")).rejects.toMatchObject({ retryable: false });
      await expect(conn.request(OP_ECHO, body)).rejects.toMatchObject({ retryable: false });
      expect(conn.pendingActionCount).toBe(0);
      conn.stop();
    }
  });

  it("máy chủ chọn phiên bản ngoài dải thì dừng trước khi gửi mã xác thực", async () => {
    const r = makeRig();
    r.a.helloVersion = 3;
    const getToken = vi.fn(async () => "bad");
    const conn = r.make({ getToken });
    conn.start();
    await tick(5000);
    expect(conn.state).toBe("stopped");
    expect(getToken).not.toHaveBeenCalled();
  });

  it("chặn mã trong lệnh khác mã đã lưu hoặc lặp trường mã trước khi ghi", async () => {
    const r = makeRig();
    const conn = r.make();
    conn.start();
    await tick();
    const id = "0197846e-e400-7000-b900-123456789abc";
    const encoded = (actionId: string) => toBinary(RoundActionSchema, create(RoundActionSchema, { actionId }));
    const other = encoded("0197846e-e400-7000-b900-123456789abd");
    const spin = toBinary(SpinRequestSchema, create(SpinRequestSchema, { actionId: id, parameters: Uint8Array.of(2) }));
    await expect(conn.sendAction(InstantOp.SPIN, ROOM, spin, id)).rejects.toThrow(/tham số/i);
    await expect(conn.sendAction(InstantOp.SPIN_WITH_PARAMETERS, ROOM, encoded(id), id)).rejects.toThrow(/tham số/i);
    for (const body of [other, new Uint8Array([...other, ...encoded(id)])]) {
      await expect(conn.sendAction(RoundOp.BET, ROOM, body, id)).rejects.toThrow(/actionId/);
    }
    expect(conn.pendingActionCount).toBe(0);
    conn.stop();
  });

  it("HELLO, AUTH rồi đồng bộ lại lần đầu; token không nằm trên URL", async () => {
    const r = makeRig();
    r.net.world.set(USER, Currency.VIN, 1000);
    r.net.world.set(USER, Currency.XU, 50);
    const conn = r.make();
    const resynced: ResyncedEvent[] = [];
    conn.on("resynced", (e) => resynced.push(e));
    const authed: bigint[] = [];
    conn.on("authenticated", (e) => authed.push(e.userId));
    conn.start();
    await tick();
    expect(r.states).toEqual(["connecting", "handshaking", "authenticating", "resyncing", "ready"]);
    expect(conn.state).toBe("ready");
    expect(authed).toEqual([USER]);
    expect(resynced).toHaveLength(1);
    expect(resynced[0]?.reason).toBe("connect");
    expect(resynced[0]?.balances.map((b) => [b.currency, b.amount])).toEqual([
      [Currency.VIN, BigInt(1000)],
      [Currency.XU, BigInt(50)],
    ]);
    expect(r.net.sockets[0]?.url).toBe(GW_A);
    expect(r.net.sockets[0]?.url).not.toContain("jwt");
    expect(r.net.sockets[0]?.binaryType).toBe("arraybuffer");
    expect(r.a.received.map((x) => x.op)).toEqual([SystemOp.HELLO, SystemOp.AUTH, WalletOp.BALANCES_GET]);
    conn.stop();
  });

  it("rotate sang URL kế tiếp khi gateway đầu không nối được", async () => {
    const r = makeRig();
    r.a.up = false;
    const conn = r.make();
    conn.start();
    await tick(2000);
    expect(conn.state).toBe("ready");
    expect(conn.currentUrl).toBe(GW_B);
    conn.stop();
  });

  it("VERSION_UNSUPPORTED dừng hẳn, không nối lại", async () => {
    const r = makeRig();
    r.a.rejectProtocol = true;
    const conn = r.make();
    const errors: unknown[] = [];
    conn.on("error", (e) => errors.push(e.error));
    conn.start();
    await tick(60_000);
    expect(conn.state).toBe("stopped");
    expect(r.net.sockets).toHaveLength(1);
    expect(errors.length).toBeGreaterThan(0);
  });

  it("getToken lỗi thì lùi rồi thử lại, getToken được gọi lại cho mỗi lần AUTH", async () => {
    const r = makeRig();
    let calls = 0;
    const conn = r.make({
      getToken: async () => {
        calls++;
        if (calls === 1) throw new Error("mất mạng khi làm mới token");
        return "jwt:42";
      },
    });
    conn.on("error", () => {});
    conn.start();
    await tick(5000);
    expect(conn.state).toBe("ready");
    expect(calls).toBe(2);
    conn.stop();
  });
});

describe("request/response", () => {
  it("trả lời theo rid, mang room; lỗi nghiệp vụ thành lỗi có kiểu", async () => {
    const r = makeRig();
    const conn = r.make();
    conn.start();
    await tick();
    const reply = await Promise.all([
      conn.request(OP_ECHO, new Uint8Array([1, 2, 3]), { room: ROOM }),
      conn.request(OP_ECHO, new Uint8Array([9]), { room: 8 }),
    ]);
    expect([...reply[0].body]).toEqual([1, 2, 3]);
    expect(reply[0].room).toBe(ROOM);
    expect([...reply[1].body]).toEqual([9]);
    expect(reply[0].seq).toBe(BigInt(0));
    await expect(conn.request(OP_REJECT, new Uint8Array(), { room: ROOM })).rejects.toBeInstanceOf(
      InsufficientFundsError,
    );
    const err = await conn.request(OP_REJECT, new Uint8Array(), { room: ROOM }).catch((e) => e);
    expect(err.code).toBe(ErrorCode.INSUFFICIENT_FUNDS);
    expect(err.retryable).toBe(false);
    conn.stop();
  });

  it("RATE_LIMITED mang retryAfterMs và retryable", async () => {
    const r = makeRig();
    const conn = r.make();
    conn.start();
    await tick();
    r.a.rateLimitNext = 1;
    const err = await conn.request(OP_ECHO, new Uint8Array(), { room: ROOM }).catch((e) => e);
    expect(err).toBeInstanceOf(RateLimitedError);
    expect(err.retryAfterMs).toBe(500);
    expect(err.retryable).toBe(true);
    conn.stop();
  });

  it("hết giờ thì từ chối RequestTimeoutError; trả lời đến muộn bị bỏ", async () => {
    const r = makeRig();
    const conn = r.make();
    conn.start();
    await tick();
    r.a.failNext(OP_ECHO, { kind: "silent" });
    const p = conn.request(OP_ECHO, new Uint8Array(), { room: ROOM, timeoutMs: 2000 });
    const assertion = expect(p).rejects.toBeInstanceOf(RequestTimeoutError);
    await tick(1999);
    await tick(2);
    await assertion;
    conn.stop();
  });

  it("chưa ready thì NotConnectedError (retryable) và không gửi gì", async () => {
    const r = makeRig();
    const conn = r.make();
    await expect(conn.request(OP_ECHO)).rejects.toBeInstanceOf(NotConnectedError);
    conn.start();
    await expect(conn.request(OP_ECHO)).rejects.toMatchObject({ retryable: true });
    await tick();
    conn.stop();
  });

  it("yêu cầu chỉ đọc đang bay khi socket rớt bị từ chối ConnectionLostError và KHÔNG được gửi lại", async () => {
    const r = makeRig();
    const conn = r.make();
    conn.start();
    await tick();
    r.a.failNext(OP_ECHO, { kind: "silent" });
    const p = conn.request(OP_ECHO, new Uint8Array(), { room: ROOM, timeoutMs: 60_000 });
    const assertion = expect(p).rejects.toSatisfy((e: unknown) => e instanceof ConnectionLostError && e.retryable);
    await tick();
    r.a.dropConnections();
    await tick();
    await assertion;
    await tick(5000);
    expect(conn.state).toBe("ready");
    expect(r.net.world.commandLog.filter((c) => c.op === OP_ECHO)).toHaveLength(1);
    conn.stop();
  });
});

function eventFrame(op: number, seq: number, room = BigInt(0), body = new Uint8Array()): Uint8Array {
  return toBinary(EnvelopeSchema, create(EnvelopeSchema, { op, seq: BigInt(seq), room, body }));
}

describe("seq: trùng và thiếu", () => {
  it("bỏ sự kiện trùng seq", async () => {
    const r = makeRig();
    const conn = r.make();
    const got: bigint[] = [];
    conn.subscribe(OP_ROOM_EVENT, (e) => got.push(e.seq));
    conn.start();
    await tick();
    await conn.joinRoom(ROOM);
    r.net.world.publishRoomEvent(ROOM, "a");
    r.net.world.publishRoomEvent(ROOM, "b");
    await tick();
    const session = r.a.sessionOf(USER);
    if (!session) throw new Error("không có phiên");
    // Phát lại đúng khung seq=1 và seq=2: đã nhận rồi nên bị bỏ.
    r.a.injectRaw(session, eventFrame(OP_ROOM_EVENT, 1, ROOM));
    r.a.injectRaw(session, eventFrame(OP_ROOM_EVENT, 2, ROOM));
    await tick();
    expect(got).toEqual([BigInt(1), BigInt(2)]);
    expect(conn.lastSeqReceived).toBe(BigInt(2));
    conn.stop();
  });

  it("thiếu seq thì phát gap và chạy đồng bộ lại (không đổi trạng thái khỏi ready)", async () => {
    const r = makeRig();
    r.net.world.set(USER, Currency.VIN, 10, false);
    const conn = r.make();
    const resynced: ResyncedEvent[] = [];
    const gaps: bigint[][] = [];
    conn.on("resynced", (e) => resynced.push(e));
    conn.on("gap", (e) => gaps.push([e.expected, e.received]));
    conn.start();
    await tick();
    await conn.joinRoom(ROOM);
    r.net.world.publishRoomEvent(ROOM, "x"); // seq 1
    await tick();
    const session = r.a.sessionOf(USER);
    if (!session) throw new Error("không có phiên");
    r.net.world.set(USER, Currency.VIN, 99, false); // lỡ, không có sự kiện
    r.a.injectRaw(session, eventFrame(OP_ROOM_EVENT, 5, ROOM)); // nhảy từ 1 tới 5
    const statesBefore = r.states.length;
    await tick();
    expect(gaps).toEqual([[BigInt(2), BigInt(5)]]);
    expect(resynced.map((e) => e.reason)).toEqual(["connect", "gap"]);
    expect(resynced[1]?.balances.find((b) => b.currency === Currency.VIN)?.amount).toBe(BigInt(99));
    expect(resynced[1]?.snapshots.map((s) => s.roomId)).toEqual([ROOM]);
    expect(r.states.length).toBe(statesBefore);
    expect(conn.lastSeqReceived).toBe(BigInt(5));
    conn.stop();
  });

  it("SYSTEM_OP_RESYNC_REQUIRED do server đẩy thì đồng bộ lại", async () => {
    const r = makeRig();
    const conn = r.make();
    const reasons: string[] = [];
    conn.on("resynced", (e) => reasons.push(e.reason));
    conn.start();
    await tick();
    const session = r.a.sessionOf(USER);
    if (!session) throw new Error("không có phiên");
    r.a.injectRaw(session, eventFrame(SystemOp.RESYNC_REQUIRED, 1));
    await tick();
    expect(reasons).toEqual(["connect", "server"]);
    conn.stop();
  });
});

describe("heartbeat", () => {
  it("gửi PING mỗi heartbeat_ms", async () => {
    const r = makeRig({ heartbeatMs: 1000 });
    const conn = r.make();
    conn.start();
    await tick();
    const before = r.a.received.filter((x) => x.op === SystemOp.PING).length;
    await tick(3000);
    expect(r.a.received.filter((x) => x.op === SystemOp.PING).length - before).toBe(3);
    expect(conn.state).toBe("ready");
    conn.stop();
  });

  it("không có khung nào trong 2 x heartbeat thì coi socket chết, lùi (jitter) rồi nối lại", async () => {
    const r = makeRig({ heartbeatMs: 1000 });
    const conn = r.make();
    const events: { at: number; what: string }[] = [];
    const t0 = Date.now();
    conn.on("disconnected", (e) => events.push({ at: Date.now() - t0, what: e.reason }));
    conn.on("state", (e) => events.push({ at: Date.now() - t0, what: e.state }));
    conn.start();
    await tick();
    const hello = Date.now() - t0;
    const sock = r.net.lastSocket(GW_A);
    if (!sock) throw new Error("không có socket");
    sock.blackholed = true; // mạng treo: không đóng, không trả lời
    await tick(5000);
    const dead = events.find((e) => e.what === "heartbeat timeout");
    expect(dead).toBeDefined();
    // Khung cuối nhận lúc ~hello; chết trong khoảng (2 x 1000) sau đó.
    expect((dead?.at ?? 0) - hello).toBeGreaterThanOrEqual(1900);
    expect((dead?.at ?? 0) - hello).toBeLessThanOrEqual(2100);
    // random = 0.5, base 500 ms: lần lùi đầu = floor(0.5 * 500) = 250 ms.
    const backoffAt = events.find((e) => e.what === "backoff");
    const reconnectAt = events.filter((e) => e.what === "connecting").at(-1);
    expect((reconnectAt?.at ?? 0) - (backoffAt?.at ?? 0)).toBe(250);
    expect(conn.state).toBe("ready");
    expect(r.net.sockets.length).toBe(2);
    conn.stop();
  });

  it("lùi tăng theo cấp số nhân khi gateway chết hẳn, trần theo cấu hình, reset sau khi ready", async () => {
    const r = makeRig();
    r.a.up = false;
    r.b.up = false;
    const conn = r.make({ backoffBaseMs: 100, backoffCapMs: 800 });
    const connectingAt: number[] = [];
    const t0 = Date.now();
    conn.on("state", (e) => {
      if (e.state === "connecting") connectingAt.push(Date.now() - t0);
    });
    conn.start();
    await tick(10_000);
    const gaps = connectingAt.slice(1, 7).map((t, i) => t - (connectingAt[i] ?? 0));
    // random 0.5: trần 100, 200, 400, 800, 800... nên độ chờ 50, 100, 200, 400, 400
    expect(gaps.slice(0, 5)).toEqual([50, 100, 200, 400, 400]);
    r.a.restart();
    r.b.restart();
    await tick(2000);
    expect(conn.state).toBe("ready");
    r.a.dropConnections();
    r.b.dropConnections();
    const n = r.net.sockets.length;
    await tick(60);
    expect(r.net.sockets.length).toBe(n + 1); // lần lùi lại bắt đầu từ cấp 0: 50 ms
    conn.stop();
  });
});

describe("resume", () => {
  it("rớt ngắn: RESUME thành công, nhận đúng sự kiện lỡ, không trùng, không AUTH lại, không đồng bộ lại", async () => {
    const r = makeRig();
    const conn = r.make();
    const got: bigint[] = [];
    const resynced: string[] = [];
    const resumed: bigint[] = [];
    conn.subscribe(OP_ROOM_EVENT, (e) => got.push(e.seq));
    conn.on("resynced", (e) => resynced.push(e.reason));
    conn.on("resumed", (e) => resumed.push(e.nextSeq));
    conn.start();
    await tick();
    await conn.joinRoom(ROOM);
    for (const p of ["1", "2", "3"]) r.net.world.publishRoomEvent(ROOM, p);
    await tick();
    expect(got).toEqual([BigInt(1), BigInt(2), BigInt(3)]);

    r.a.dropConnections();
    await tick(); // client thấy đóng, đang lùi
    expect(conn.state).toBe("backoff");
    for (const p of ["4", "5", "6", "7"]) r.net.world.publishRoomEvent(ROOM, p); // lỡ
    await tick(1000);
    expect(conn.state).toBe("ready");
    expect(got).toEqual([1, 2, 3, 4, 5, 6, 7].map(BigInt));
    r.net.world.publishRoomEvent(ROOM, "8");
    await tick();
    expect(got.at(-1)).toBe(BigInt(8));
    expect(got).toHaveLength(8);
    expect(resynced).toEqual(["connect"]);
    expect(resumed).toEqual([BigInt(8)]);
    expect(r.a.authCount).toBe(1);
    expect(r.a.resumeAttempts).toBe(1);
    conn.stop();
  });

  it("RESUME_FAILED: AUTH trên cùng socket, vào lại phòng, ảnh chụp phòng và số dư MỌI loại tiền, một sự kiện resynced", async () => {
    const r = makeRig();
    r.net.world.set(USER, Currency.VIN, 100);
    r.net.world.set(USER, Currency.XU, 5);
    const conn = r.make();
    const resynced: ResyncedEvent[] = [];
    const failed: string[] = [];
    conn.on("resynced", (e) => resynced.push(e));
    conn.on("resumeFailed", (e) => failed.push(e.reason));
    conn.start();
    await tick();
    await conn.joinRoom(ROOM);
    r.net.world.publishRoomEvent(ROOM, "x");
    await tick();

    // Gateway chết và sống lại (mất phiên); trong lúc đó số dư đổi một lần không ai nghe, một lần không có sự kiện.
    r.a.abort();
    await tick();
    r.net.world.set(USER, Currency.VIN, 120, true);
    r.net.world.set(USER, Currency.XU, 9, false);
    r.net.world.publishRoomEvent(ROOM, "y");
    r.a.restart();
    await tick(1000);
    expect(conn.state).toBe("ready");
    expect(failed).toEqual(["rejected"]);
    expect(resynced.map((e) => e.reason)).toEqual(["connect", "resume-failed"]);
    const last = resynced[1];
    expect(last?.balances.map((b) => [b.currency, b.amount, b.version])).toEqual([
      [Currency.VIN, BigInt(120), BigInt(2)],
      [Currency.XU, BigInt(9), BigInt(2)],
    ]);
    expect(last?.snapshots.map((s) => [s.roomId, s.version])).toEqual([[ROOM, BigInt(2)]]);
    // Trên socket thứ hai: HELLO, RESUME (thất bại), AUTH, JOIN, SNAPSHOT, BALANCES_GET: không đóng giữa chừng.
    const all = r.a.received.map((x) => x.op);
    const ops = all.slice(all.lastIndexOf(SystemOp.HELLO)).filter((op) => op !== SystemOp.PING);
    expect(ops.slice(0, 3)).toEqual([SystemOp.HELLO, SystemOp.RESUME, SystemOp.AUTH]);
    expect(ops.slice(3).sort()).toEqual([SystemOp.ROOM_JOIN, SystemOp.ROOM_SNAPSHOT, WalletOp.BALANCES_GET].sort());
    expect(r.net.sockets).toHaveLength(2); // đúng một socket mới: RESUME_FAILED không đóng socket, AUTH chạy ngay trên đó
    expect(conn.lastSeqReceived).toBe(BigInt(0));
    // Phiên mới bắt đầu từ seq 1.
    r.net.world.publishRoomEvent(ROOM, "z");
    await tick();
    expect(conn.lastSeqReceived).toBe(BigInt(1));
    conn.stop();
  });
});

describe("phục hồi từng phòng", () => {
  it.each([SystemOp.ROOM_JOIN, SystemOp.ROOM_SNAPSHOT])(
    "phòng lỗi ở %s không ngắt phòng lành hoặc làm mất biên nhận",
    async (op) => {
      const r = makeRig();
      const healthy = BigInt(8);
      r.net.world.set(USER, Currency.VIN, 1000);
      const conn = r.make();
      const syncs: ResyncedEvent[] = [];
      const recovered: bigint[] = [];
      conn.on("resynced", (e) => syncs.push(e));
      conn.start();
      await tick();
      await conn.joinRoom(ROOM);
      await conn.joinRoom(healthy);
      conn.on("roomSnapshot", ({ snapshot }) => recovered.push(snapshot.roomId));
      r.a.failNext(OP_PLACE_BET, { kind: "executeThenSilent" });
      const pending = conn.sendAction(OP_PLACE_BET, ROOM, betBody("lost", 100), "lost");
      await tick();
      r.b.unavailableRooms.set(ROOM, op);
      r.a.abort();
      await tick(5000);
      expect(conn.state).toBe("ready");
      expect(conn.joinedRooms).toEqual([healthy]);
      expect(syncs.at(-1)?.failedRooms).toEqual([ROOM]);
      expect(syncs.at(-1)?.snapshots.map((s) => s.roomId)).toEqual([healthy]);
      expect(conn.pendingActionCount).toBe(1);
      expect(r.b.received.some((req) => req.op === OP_PLACE_BET)).toBe(false);
      const next = conn.sendAction(OP_PLACE_BET, healthy, betBody("next", 50), "next");
      await tick();
      await next;
      expect(r.net.world.balance(USER, Currency.VIN)?.amount).toBe(BigInt(850));
      r.b.unavailableRooms.clear();
      await tick(16000);
      expect(recovered).toEqual([ROOM]);
      expect(conn.pendingActionCount).toBe(0);
      await pending;
      expect(r.net.world.executions.get("lost")).toBe(1);
      expect(r.b.authCount).toBe(1);
      expect(r.b.resumeAttempts).toBe(0);
      expect(r.b.received.filter((req) => req.op === SystemOp.ROOM_JOIN && req.room === healthy)).toHaveLength(1);
      conn.stop();
    },
  );

  it("JOIN bị từ chối không phải biên nhận: giữ lệnh đến khi vào phòng thành công", async () => {
    const r = makeRig();
    r.net.world.set(USER, Currency.VIN, 1000);
    const conn = r.make();
    conn.start();
    await tick();
    await conn.joinRoom(ROOM);
    r.a.failNext(OP_PLACE_BET, { kind: "executeThenSilent" });
    const pending = conn.sendAction(OP_PLACE_BET, ROOM, betBody("held", 100), "held");
    await tick();
    r.b.failNext(SystemOp.ROOM_JOIN, { kind: "error", code: ErrorCode.PERMISSION_DENIED });
    r.a.abort();
    await tick(2000);
    expect(conn.pendingActionCount).toBe(1);
    expect(r.b.received.some((req) => req.op === OP_PLACE_BET)).toBe(false);
    await conn.joinRoom(ROOM);
    await tick();
    expect(conn.pendingActionCount).toBe(0);
    await pending;
    expect(r.net.world.executions.get("held")).toBe(1);
    conn.stop();
  });
});

describe("rút êm và đổi gateway", () => {
  it.each([
    [SystemOp.ROOM_JOIN, ErrorCode.ROOM_MOVED],
    [SystemOp.ROOM_SNAPSHOT, ErrorCode.ROOM_MOVED],
    [SystemOp.ROOM_JOIN, ErrorCode.OUTCOME_UNKNOWN],
  ])("đổi gateway khi lệnh %s trong lúc chuyển phòng trả mã %s", async (op, code) => {
    const r = makeRig();
    const conn = r.make();
    const syncs: ResyncedEvent[] = [];
    conn.on("resynced", (e) => syncs.push(e));
    conn.start();
    await tick();
    await conn.joinRoom(ROOM);
    r.b.failNext(op, { kind: "error", code });
    r.a.abort();
    await tick(1000);
    expect(conn.currentUrl).toBe(GW_B);
    expect(conn.state).toBe("ready");
    expect(conn.joinedRooms).toEqual([ROOM]);
    expect(syncs.at(-1)?.failedRooms).toEqual([]);
    expect(syncs.at(-1)?.snapshots.map((snapshot) => snapshot.roomId)).toEqual([ROOM]);
    expect(r.b.received.filter((request) => request.op === op)).toHaveLength(2);
    conn.stop();
  });

  it("SERVER_DRAINING: chuyển sang URL khác, đi thẳng AUTH + đồng bộ lại (không thử RESUME)", async () => {
    const r = makeRig();
    r.net.world.set(USER, Currency.VIN, 7);
    const conn = r.make();
    const reasons: string[] = [];
    const drained: string[] = [];
    conn.on("resynced", (e) => reasons.push(e.reason));
    conn.on("draining", (e) => drained.push(e.url));
    conn.start();
    await tick();
    expect(conn.currentUrl).toBe(GW_A);
    r.a.drain();
    await tick(1100); // jitter nằm trong retry_after_ms = 1000
    expect(drained).toEqual([GW_A]);
    expect(conn.state).toBe("ready");
    expect(conn.currentUrl).toBe(GW_B);
    expect(reasons).toEqual(["connect", "gateway-switch"]);
    expect(r.b.resumeAttempts).toBe(0);
    expect(r.b.authCount).toBe(1);
    conn.stop();
  });

  it("tryResumeOnOtherGateway: thử RESUME ở gateway mới, nhận RESUME_FAILED rồi AUTH trên cùng socket", async () => {
    const r = makeRig();
    const conn = r.make({ tryResumeOnOtherGateway: true });
    const reasons: string[] = [];
    conn.on("resynced", (e) => reasons.push(e.reason));
    conn.start();
    await tick();
    r.a.drain();
    await tick(1100);
    expect(conn.state).toBe("ready");
    expect(r.b.resumeAttempts).toBe(1);
    expect(r.b.authCount).toBe(1);
    expect(reasons).toEqual(["connect", "resume-failed"]);
    conn.stop();
  });
});

describe("đồng hồ server", () => {
  it("ước lượng độ lệch từ HELLO, giữ mẫu RTT thấp nhất", async () => {
    const r = makeRig();
    r.net.latencyMs = 50; // mỗi chiều 50 ms => RTT 100 ms
    r.a.clockSkewMs = 10_000;
    const conn = r.make();
    conn.start();
    await tick(2000);
    expect(conn.state).toBe("ready");
    // Server đọc đồng hồ khi nhận (t0 + 50): offset = server - (t0 + rtt/2) = skew.
    expect(conn.clockOffsetMs).toBe(10_000);
    expect(conn.clockRttMs).toBe(100);
    expect(Math.abs(conn.serverNow() - (Date.now() + 10_000))).toBe(0);

    // Lần nối lại có RTT cao hơn (200 ms) thì giữ mẫu cũ.
    r.net.latencyMs = 100;
    r.a.clockSkewMs = 10_030;
    r.a.dropConnections();
    await tick(5000);
    expect(conn.state).toBe("ready");
    expect(conn.clockRttMs).toBe(100);
    expect(conn.clockOffsetMs).toBe(10_000);
    conn.stop();
  });
});

describe("trở lại tiền cảnh", () => {
  it("bỏ qua đồng bộ tự động khi chơi vẫn cho người chơi chủ động xem cùng ví", async () => {
    const r = makeRig();
    const conn = r.make({ autoSyncBalances: false });
    const resynced: ResyncedEvent[] = [];
    conn.on("resynced", (event) => resynced.push(event));
    conn.start();
    await tick();
    await conn.onForeground();
    expect(conn.state).toBe("ready");
    expect(resynced[0]?.balancesSkipped).toBe(true);
    expect(r.a.received.map((x) => x.op)).not.toContain(WalletOp.BALANCES_GET);
    r.net.world.set(USER, Currency.VIN, 77, false);
    const request = conn.getBalances();
    await tick();
    expect((await request).find((b) => b.currency === Currency.VIN)?.amount).toBe(77n);
    expect(r.a.received.map((x) => x.op)).toContain(WalletOp.BALANCES_GET);
    conn.stop();
  });

  it("lấy lại số dư mọi loại tiền và phát balances", async () => {
    const r = makeRig();
    r.net.world.set(USER, Currency.VIN, 1, false);
    const conn = r.make();
    const fetched: string[] = [];
    conn.on("balances", (e) => fetched.push(`${e.reason}:${e.balances.map((b) => b.amount).join(",")}`));
    conn.start();
    await tick();
    r.net.world.set(USER, Currency.VIN, 77, false);
    r.net.world.set(USER, Currency.XU, 3, false);
    await conn.onForeground();
    expect(fetched).toEqual(["foreground:77,3"]);
    conn.stop();
  });

  it("đang chờ nối lại thì nối ngay, không chờ hết lùi", async () => {
    const r = makeRig();
    r.a.up = false;
    r.b.up = false;
    const conn = r.make({ backoffBaseMs: 60_000, backoffCapMs: 60_000, random: () => 0.99 });
    conn.start();
    await tick(10);
    expect(conn.state).toBe("backoff");
    r.a.restart();
    r.b.restart();
    await conn.onForeground();
    await tick(10);
    expect(conn.state).toBe("ready");
    conn.stop();
  });
});

describe("tiện ích", () => {
  it("dừng thì từ chối sendAction và không nối lại", async () => {
    const r = makeRig();
    const conn = r.make();
    conn.start();
    await tick();
    conn.stop();
    expect(conn.state).toBe("stopped");
    await expect(conn.sendAction(2010, ROOM, new Uint8Array(), "a")).rejects.toMatchObject({ name: "ClosedError" });
    await tick(60_000);
    expect(r.net.sockets).toHaveLength(1);
  });

  it("whenReady chờ tới khi ready", async () => {
    const r = makeRig();
    const conn = r.make();
    conn.start();
    let ready = false;
    void conn.whenReady().then(() => {
      ready = true;
    });
    expect(ready).toBe(false);
    await tick();
    expect(ready).toBe(true);
    conn.stop();
  });

  it("reauthenticate làm mới token trên kết nối sống, không đổi phiên", async () => {
    const r = makeRig();
    let tokens = 0;
    const conn = r.make({
      getToken: async () => {
        tokens++;
        return "jwt:42";
      },
    });
    conn.start();
    await tick();
    const id = conn.sessionId;
    await conn.reauthenticate();
    expect(tokens).toBe(2);
    expect(conn.sessionId).toBe(id);
    expect(r.a.authCount).toBe(1);
    conn.stop();
  });

  it("handler của app ném lỗi không làm hỏng kết nối", async () => {
    const r = makeRig();
    const seen: unknown[] = [];
    const conn: Connection = r.make({ onHandlerError: (e) => seen.push(e) });
    conn.on("resynced", () => {
      throw new Error("lỗi của app");
    });
    conn.start();
    await tick();
    expect(conn.state).toBe("ready");
    expect(seen).toHaveLength(1);
    conn.stop();
  });
});

describe("sửa sau review S4", () => {
  it("stop() trong lúc chờ getToken: giữ stopped (không bị ghi đè thành resyncing), start() lại được", async () => {
    const r = makeRig();
    let release: ((t: string) => void) | undefined;
    let calls = 0;
    const conn = r.make({
      getToken: () => {
        calls++;
        if (calls === 1) return new Promise<string>((res) => (release = res));
        return Promise.resolve("jwt:42");
      },
    });
    conn.start();
    await tick();
    expect(conn.state).toBe("authenticating");
    conn.stop();
    release?.("jwt:42");
    await tick(100);
    expect(conn.state).toBe("stopped");
    conn.start();
    await tick();
    expect(conn.state).toBe("ready");
    conn.stop();
  });

  it("rớt khi đang chờ getToken: trạng thái giữ backoff cho tới lần nối sau", async () => {
    const r = makeRig();
    let release: ((t: string) => void) | undefined;
    let calls = 0;
    const conn = r.make({
      getToken: () => {
        calls++;
        if (calls === 1) return new Promise<string>((res) => (release = res));
        return Promise.resolve("jwt:42");
      },
    });
    conn.start();
    await tick();
    r.a.dropConnections();
    await tick();
    expect(conn.state).toBe("backoff");
    release?.("jwt:42");
    await tick();
    expect(conn.state).toBe("backoff");
    await tick(1000);
    expect(conn.state).toBe("ready");
    conn.stop();
  });

  it("RESYNC_REQUIRED đang chạy thì rớt; RESUME thành công vẫn chạy lại đồng bộ, không xoá cờ sớm", async () => {
    const r = makeRig();
    r.net.world.set(USER, Currency.VIN, 10, false);
    const conn = r.make();
    const balances = new BalanceStore();
    bindConnection(conn, { balances });
    const reasons: string[] = [];
    const resumed: boolean[] = [];
    conn.on("resynced", (e) => reasons.push(e.reason));
    conn.on("resumed", (e) => resumed.push(e.resyncPending));
    conn.start();
    await tick();
    r.net.world.set(USER, Currency.VIN, 99, false); // lỡ, không có sự kiện
    r.a.failNext(WalletOp.BALANCES_GET, { kind: "silent" }); // lượt đồng bộ lại treo
    r.a.publishUser(USER, SystemOp.RESYNC_REQUIRED, new Uint8Array());
    await tick();
    r.a.dropConnections(); // rớt khi lượt đồng bộ lại chưa xong
    await tick(1000);
    expect(conn.state).toBe("ready");
    expect(resumed).toEqual([true]);
    expect(r.a.authCount).toBe(1);
    expect(reasons).toEqual(["connect", "server"]);
    expect(balances.current(Currency.VIN)).toMatchObject({ amount: BigInt(99), needsSync: false });
    conn.stop();
  });

  it("lượt đồng bộ lại đầu tiên sau AUTH bị rớt; lần sau RESUME được vẫn lấy số dư", async () => {
    const r = makeRig();
    r.net.world.set(USER, Currency.VIN, 10, false);
    r.a.failNext(WalletOp.BALANCES_GET, { kind: "silent" });
    const conn = r.make({ urls: [GW_A] });
    const reasons: string[] = [];
    conn.on("resynced", (e) => reasons.push(e.reason));
    conn.start();
    await tick();
    expect(conn.state).toBe("resyncing");
    r.a.dropConnections();
    await tick(1000);
    expect(conn.state).toBe("ready");
    expect(r.a.resumeAttempts).toBe(1);
    expect(r.a.authCount).toBe(1);
    expect(reasons).toEqual(["connect"]);
    conn.stop();
  });

  it("RATE_LIMITED khi đồng bộ lại: chờ retry_after_ms rồi thử lại, không bỏ socket", async () => {
    const r = makeRig();
    const conn = r.make();
    const reasons: string[] = [];
    const lost: string[] = [];
    conn.on("resynced", (e) => reasons.push(e.reason));
    conn.on("disconnected", (e) => lost.push(e.reason));
    conn.start();
    await tick();
    await conn.joinRoom(ROOM);
    r.a.failNext(SystemOp.ROOM_SNAPSHOT, { kind: "error", code: ErrorCode.RATE_LIMITED, retryAfterMs: 300 });
    r.a.publishUser(USER, SystemOp.RESYNC_REQUIRED, new Uint8Array());
    await tick(100);
    expect(reasons).toEqual(["connect"]);
    await tick(300);
    expect(reasons).toEqual(["connect", "server"]);
    expect(lost).toEqual([]);
    expect(conn.state).toBe("ready");
    conn.stop();
  });
});
