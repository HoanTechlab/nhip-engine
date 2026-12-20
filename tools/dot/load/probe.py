"""Đo nhiều phiên trên một sảnh r2 mới, chỉ qua hai cổng nội bộ của Dot."""

import argparse
import asyncio
import http.client
import json
import math
import secrets
import time
import uuid
from contextlib import AsyncExitStack

from websockets.asyncio.client import connect

from bzn.client.v1alpha1 import envelope_pb2 as wire
from bzn.client.v1alpha1 import system_pb2 as system
from bzn.client.v1alpha1 import table_pb2 as table
from bzn.common.v1alpha1 import common_pb2 as common

HOST = "127.0.0.1"
ROUTES = ((21, "a"), (22, "b"), (21, "b"), (22, "a"))
SIZES = (2, 4, 8, 16, 32)


class Failure(Exception):
    """Chỉ nhận mã lỗi do công cụ tạo, không chứa vé hoặc nội dung phản hồi."""


def check(condition, code):
    if not condition:
        raise Failure(code)


def uuid7():
    stamp = time.time_ns() // 1_000_000
    high = (stamp << 16) | 0x7000 | secrets.randbits(12)
    return str(uuid.UUID(int=(high << 64) | (2 << 62) | secrets.randbits(62)))


def request(port, path, method="GET"):
    conn = http.client.HTTPConnection(HOST, port, timeout=5)
    try:
        conn.request(method, path, headers={"Origin": f"http://{HOST}:{port}"})
        response = conn.getresponse()
        check(response.status == 200, f"http_{response.status}")
        return json.loads(response.read(65536))
    finally:
        conn.close()


def ready(port):
    status = request(port, "/health")
    check(status.get("ready") is True and status.get("demo") is True, "demo_unavailable")


def rooms(lobby):
    entries = sorted((r.room_id, r.module_id, r.archetype) for r in lobby.rooms)
    check(len(entries) == len({r[0] for r in entries}) == 4, "room_count")
    check(all(room and module and kind for room, module, kind in entries), "room_metadata")
    check(sum(kind == "table" for _, _, kind in entries) == 1, "table_count")
    return entries


def balances(wallet, vin):
    actual = sorted((b.currency, b.amount, b.held) for b in wallet.balances)
    check(actual == [(common.CURRENCY_VIN, vin, 0), (common.CURRENCY_XU, 80, 0)], "balance")


class Peer:
    def __init__(self, socket, user):
        self.socket = socket
        self.user = user
        self.rid = 0

    async def call(self, op, response=None, message=None, room=0):
        # Mỗi kết nối chỉ có một lệnh chờ. Sự kiện có thể xen giữa hai phản hồi.
        self.rid += 1
        body = message.SerializeToString() if message is not None else b""
        frame = wire.Envelope(op=op, rid=self.rid, room=room, body=body)
        async with asyncio.timeout(6):
            await self.socket.send(frame.SerializeToString())
            while True:
                reply = wire.Envelope.FromString(await self.socket.recv())
                check(reply.op not in (wire.SYSTEM_OP_SERVER_DRAINING, wire.SYSTEM_OP_RESYNC_REQUIRED),
                      "session_interrupted")
                check(not reply.HasField("error"), f"op_{op}_error_{reply.error.code}")
                if not reply.rid:
                    continue
                check((reply.rid, reply.op, reply.room, reply.seq) == (self.rid, op, room, 0),
                      f"reply_mismatch_{op}")
                return response.FromString(reply.body) if response else None

    async def login(self, token):
        hello = system.HelloRequest(client_version="dot", platform="test", protocol_version=1)
        selected = await self.call(wire.SYSTEM_OP_HELLO, system.HelloResponse, hello)
        check(selected.protocol_version == 1, "protocol")
        auth = system.AuthRequest(access_token=token)
        session = await self.call(wire.SYSTEM_OP_AUTH, system.AuthResponse, auth)
        check(session.user_id == self.user and session.session_id and not session.guest, "account")
        return session.session_id

    async def lobby(self):
        return await self.call(wire.SYSTEM_OP_LOBBY_LIST, system.LobbyListResponse)

    async def wallet(self):
        return await self.call(wire.WALLET_OP_BALANCES_GET, system.BalancesGetResponse)

    async def at_table(self, room, action=table.TABLE_ACTION_VIEW, **fields):
        message = table.TableRequest(action=action, **fields)
        return await self.call(wire.SYSTEM_OP_TABLE, table.TableView, message, room)

    async def phase(self, room, expected):
        async with asyncio.timeout(16):
            while True:
                view = await self.at_table(room)
                if view.phase == expected:
                    return view
                await asyncio.sleep(0.1)


async def parallel(calls):
    async with asyncio.TaskGroup() as group:
        tasks = [group.create_task(call) for call in calls]
    return [task.result() for task in tasks]


async def login_all(stack, port, size):
    limit = asyncio.Semaphore(4)
    origin = f"http://{HOST}:{port}"
    endpoints = [f"ws://{HOST}:{port}/ws/{gate}" for gate in ("a", "b")]

    async def login(user, gate):
        async with limit:
            ticket = await asyncio.to_thread(request, port, f"/demo-session/{user}", "POST")
            check(ticket["urls"] == (endpoints if user == 21 else endpoints[::-1]), "routes")
            ws = connect(f"ws://{HOST}:{port}/ws/{gate}", origin=origin, proxy=None,
                         compression=None, open_timeout=6, close_timeout=1)
            socket = await stack.enter_async_context(ws)
            check(socket.remote_address[:2] == (HOST, port), "unexpected_peer")
            peer = Peer(socket, user)
            session = await peer.login(ticket["token"])
            return peer, session, ticket["runId"]

    connected = await parallel(login(*ROUTES[i % len(ROUTES)]) for i in range(size))
    peers, sessions, runs = zip(*connected)
    check(len(set(sessions)) == size, "duplicate_session")
    check(runs[0] and len(set(runs)) == 1, "demo_changed")
    return peers


async def enter(peer, room, position):
    reserve = system.QuickSeatRequest(group=room.seat_group, reservation_id=uuid7())
    args = (wire.SYSTEM_OP_QUICK_SEAT, system.QuickSeatResponse, reserve)
    held = await peer.call(*args)
    check(held.room_id == room.room_id and held.seat.position == position and not held.seat.confirmed
          and held.seat.reservation_id == reserve.reservation_id, "reservation")
    check(await peer.call(*args) == held, "reservation_retry")
    balances(await peer.wallet(), 1000)
    await peer.call(wire.SYSTEM_OP_ROOM_JOIN, room=room.room_id)
    terms = await peer.at_table(room.room_id)
    check((terms.currency, terms.buy_in, terms.stake, terms.fee) == (common.CURRENCY_VIN, 20, 10, 1),
          "table_terms")
    action = uuid7()
    for _ in range(2):
        await peer.at_table(room.room_id, table.TABLE_ACTION_BUY_IN, action_id=action,
                            reservation_id=reserve.reservation_id, currency=terms.currency,
                            buy_in=terms.buy_in, stake=terms.stake, fee=terms.fee)


async def play(peers, room):
    a, b = peers[:2]
    rid = room.room_id
    await enter(a, room, 0)
    await enter(b, room, 1)
    first = await a.phase(rid, table.TABLE_PHASE_PLAYING)
    await a.at_table(rid, table.TABLE_ACTION_PICK, action_id=uuid7(), hand=first.hand,
                     reservation_id=first.reservation_id, choice=2)
    second = await b.at_table(rid)
    check(second.my_choice == 0 and second.hand == first.hand and first.hand, "private_choice")
    await b.at_table(rid, table.TABLE_ACTION_PICK, action_id=uuid7(), hand=second.hand,
                     reservation_id=second.reservation_id, choice=1)
    states = await parallel(p.phase(rid, table.TABLE_PHASE_CLOSED) for p in (a, b))
    check([s.returned for s in states] == [29, 10], "returned")
    wallets = await parallel(p.wallet() for p in peers)
    for peer, wallet in zip(peers, wallets):
        balances(wallet, 1009 if peer.user == 21 else 990)
    return {"vin21": 1009, "vin22": 990, "wallets_checked": len(wallets)}


def timing(values):
    samples = sorted(values)
    if not samples:
        return {"n": 0}

    def percentile(p):
        return round(1000 * samples[math.ceil(len(samples) * p / 100) - 1], 3)

    return {"n": len(samples), "p50": percentile(50), "p99": percentile(99), "max": percentile(100)}


async def measure(peers, expected, seconds, samples, report):
    async def read(peer, scheduled):
        start = time.perf_counter()
        lobby = await peer.lobby()
        received = time.perf_counter()
        check(rooms(lobby) == expected, "different_lobby")
        samples["lobby"].append(received - start)
        start = time.perf_counter()
        wallet = await peer.wallet()
        received = time.perf_counter()
        balances(wallet, 1000)
        samples["wallet"].append(received - start)
        samples["pair_from_schedule"].append(received - scheduled)

    # Giữ lịch cố định. Không dồn lệnh bù nếu đợt trước trễ cả một nhịp.
    base = time.perf_counter()
    for tick in range(seconds):
        scheduled = base + tick
        await asyncio.sleep(max(0, scheduled - time.perf_counter()))
        check(time.perf_counter() < scheduled + 1, "missed_tick")
        await parallel(read(peer, scheduled) for peer in peers)
        report["ticks_completed"] += 1
        check(time.perf_counter() <= scheduled + 1, "tick_overrun")
    check(all(len(v) == len(peers) * seconds for v in samples.values()), "sample_count")


async def run(opts, samples, report):
    ready(opts.port)
    async with AsyncExitStack() as stack:
        report["phase"] = "login"
        peers = await login_all(stack, opts.port, opts.sessions)
        report["phase"] = "warmup"
        lobby = await peers[0].lobby()
        expected = rooms(lobby)
        room = next(r for r in lobby.rooms if r.archetype == "table")
        report["phase"] = "reads"
        await measure(peers, expected, opts.seconds, samples, report)
        if opts.play:
            report["phase"] = "game"
            report["game"] = await play(peers, room)
        report["phase"] = "close"
    ready(opts.port)
    report["phase"] = "done"


def reason(error):
    if isinstance(error, ExceptionGroup):
        return reason(error.exceptions[0])
    return str(error) if isinstance(error, Failure) else type(error).__name__


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--port", type=int, required=True, help="cổng sảnh r2 trên 127.0.0.1")
    parser.add_argument("--sessions", type=int, choices=SIZES, default=8)
    parser.add_argument("--seconds", type=int, default=16)
    parser.add_argument("--play", action="store_true", help="chơi một ván sau phần đo")
    opts = parser.parse_args()
    if not (1 <= opts.port <= 65535 and 2 <= opts.seconds <= 180):
        parser.error("Cổng phải từ 1 đến 65535, thời lượng từ 2 đến 180 giây.")
    report = {"ok": False, "phase": "health", "sessions": opts.sessions, "accounts": 2,
              "ticks_completed": 0, "reads_expected": 2 * opts.sessions * opts.seconds}
    samples = {"lobby": [], "wallet": [], "pair_from_schedule": []}
    try:
        asyncio.run(run(opts, samples, report))
        report["ok"] = True
    except Exception as error:
        report["error"] = reason(error)
    report["reads_verified"] = len(samples["lobby"]) + len(samples["wallet"])
    report["ms"] = {key: timing(values) for key, values in samples.items()}
    print(json.dumps(report, ensure_ascii=False))
    return 0 if report["ok"] else 1


if __name__ == "__main__":
    raise SystemExit(main())
