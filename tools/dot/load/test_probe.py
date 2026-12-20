import unittest
import uuid
from collections import Counter
from unittest.mock import AsyncMock, patch

import probe
from probe import Failure, Peer, common, system, wire


def lobby():
    result = system.LobbyListResponse()
    for i, kind in enumerate(("table", "round", "round", "counter"), 1):
        result.rooms.add(room_id=i, module_id=str(i), archetype=kind)
    return result


def wallet():
    result = system.BalancesGetResponse()
    result.balances.add(currency=common.CURRENCY_XU, amount=80)
    result.balances.add(currency=common.CURRENCY_VIN, amount=1000)
    return result


class InputTest(unittest.TestCase):
    def test_routes_and_limits(self):
        for size in probe.SIZES:
            routes = Counter(probe.ROUTES[i % len(probe.ROUTES)] for i in range(size))
            self.assertLessEqual(max(routes.values()), 8)
            self.assertEqual({user for user, gate in routes}, {21, 22})
            self.assertEqual({gate for user, gate in routes}, {"a", "b"})

    def test_distinct_uuids(self):
        ids = {uuid.UUID(probe.uuid7()) for _ in range(20)}
        self.assertEqual(len(ids), 20)
        self.assertEqual({u.version for u in ids}, {7})

    def test_duplicate_room_or_missing_table(self):
        result = lobby()
        self.assertEqual(len(probe.rooms(result)), 4)
        result.rooms[1].room_id = 1
        with self.assertRaisesRegex(Failure, "room_count"):
            probe.rooms(result)
        result.rooms[1].room_id = 2
        result.rooms[0].archetype = "round"
        with self.assertRaisesRegex(Failure, "table_count"):
            probe.rooms(result)

    def test_wallet_checks_currency_amount_and_hold(self):
        probe.balances(wallet(), 1000)
        for field, value in (("currency", common.CURRENCY_VIN), ("amount", 81), ("held", 1)):
            changed = wallet()
            setattr(changed.balances[0], field, value)
            with self.assertRaisesRegex(Failure, "balance"):
                probe.balances(changed, 1000)

    def test_percentiles_use_nearest_rank_and_milliseconds(self):
        self.assertEqual(probe.timing([]), {"n": 0})
        self.assertEqual(probe.timing([i / 1000 for i in range(100, 0, -1)]),
                         {"n": 100, "p50": 50, "p99": 99, "max": 100})

    def test_sanitized_failure(self):
        error = ExceptionGroup("private", [ValueError("secret")])
        self.assertEqual(probe.reason(error), "ValueError")


class ConnectionTest(unittest.IsolatedAsyncioTestCase):
    async def test_event_before_response(self):
        socket = AsyncMock()
        socket.recv.side_effect = [
            wire.Envelope(op=wire.WALLET_OP_BALANCE_EVENT, seq=1).SerializeToString(),
            wire.Envelope(op=wire.WALLET_OP_BALANCES_GET, rid=1,
                          body=wallet().SerializeToString()).SerializeToString(),
        ]
        probe.balances(await Peer(socket, 21).wallet(), 1000)
        self.assertEqual(socket.send.await_count, 1)

    async def test_mismatch_resync_and_error_stop_the_run(self):
        op = wire.WALLET_OP_BALANCES_GET
        for frame in (wire.Envelope(op=op, rid=2), wire.Envelope(op=op, rid=1, room=42),
                      wire.Envelope(op=wire.SYSTEM_OP_LOBBY_LIST, rid=1),
                      wire.Envelope(op=wire.SYSTEM_OP_RESYNC_REQUIRED),
                      wire.Envelope(op=op, rid=1, error=common.Error(code=1))):
            socket = AsyncMock()
            socket.recv.return_value = frame.SerializeToString()
            with self.assertRaises(Failure):
                await Peer(socket, 21).wallet()

    async def test_wrong_balance_never_counts_as_a_complete_pair(self):
        peer = AsyncMock()
        peer.lobby.return_value = lobby()
        peer.wallet.return_value = system.BalancesGetResponse()
        samples = {"lobby": [], "wallet": [], "pair_from_schedule": []}
        with self.assertRaises(ExceptionGroup) as caught:
            await probe.measure([peer], probe.rooms(lobby()), 2, samples, {"ticks_completed": 0})
        self.assertEqual(probe.reason(caught.exception), "balance")
        self.assertEqual([len(s) for s in samples.values()], [1, 0, 0])

    async def test_slow_tick_fails_without_catch_up(self):
        peer = AsyncMock()
        peer.lobby.return_value = lobby()
        peer.wallet.return_value = wallet()
        samples = {"lobby": [], "wallet": [], "pair_from_schedule": []}
        with patch.object(probe.time, "perf_counter", side_effect=[0, 0, 0, 0, .1, .1, 1.1, 1.1]):
            with self.assertRaisesRegex(Failure, "tick_overrun"):
                await probe.measure([peer], probe.rooms(lobby()), 2, samples, {"ticks_completed": 0})
        self.assertEqual(peer.lobby.await_count, 1)
        self.assertEqual(samples["pair_from_schedule"], [1.1])
