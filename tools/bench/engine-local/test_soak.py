import unittest
from copy import deepcopy

from soak import check


def timing(n):
    return dict(n=n, p50=12, p99=52, max=100)


def sample():
    rows = [dict(kind="start", seconds=32, players=128, rooms=16, rounds=2, rate=8, nodes=2, gateways=2)]
    for i in range(2):
        completed = 128*(i+1)
        rows.append(dict(kind="window", elapsedMs=16_000*(i+1), round=i, completed=completed, duplicates=i+1,
                         roomMessages=completed, hallMessages=completed, disconnects=0, spin=timing(128),
                         scheduled=timing(128), hostedMs=100, rssMiB=120))
    rows.append(dict(kind="draining", elapsedMs=32000, completed=256, disconnects=0))
    rows.append(dict(kind="audit", elapsedMs=32000, total=256, completed=256, duplicates=2, disconnects=0,
                     refreshes=0, roomMessages=256, hallMessages=256,
                     traffic=dict(rooms=16, owners=2, intents=256, resolved=256, broken=0, overloaded=0, min=16,
                                  max=16, submitted=256, finished=256, rejected=0, roomErrors=0),
                     audit=dict(actions=256, spins=256, unfinishedOrRefused=0, entries=1280, pot=256, held=0,
                                players=12797952, unbalanced=False, errors=0, backlog=0, batches=500, online=500,
                                bytes=91222, rows=302, drainMs=5, replayMs=80),
                     spin=timing(256), scheduled=timing(256), hosted=timing(2), lobby=timing(32)))
    rows.append(dict(kind="passed", elapsedMs=32000))
    return rows


class SoakTest(unittest.TestCase):
    def test_short_run_is_distinguished_from_acceptance(self):
        report = check(sample(), 32)
        self.assertEqual(report["status"], "passed")
        self.assertFalse(report["multiHour"])
        self.assertEqual(report["teamMatches"], 1)
        self.assertEqual(report["rankedMatches"], 1)
        self.assertRaises(ValueError, check, sample(), 7200)

    def test_progress_is_not_a_pass(self):
        rows = sample()
        for end in range(1, len(rows)):
            with self.subTest(end=end):
                self.assertRaises(ValueError, check, rows[:end], 32)
                self.assertNotEqual(check(rows[:end], 32, True)["status"], "passed")
        self.assertRaises(ValueError, check, rows[:1]+[dict(kind="failed")], 32, True)

    def test_statistics_before_audit_are_not_a_success_marker(self):
        rows = sample()
        totals = deepcopy(rows[-2])
        totals.pop("audit")
        totals["kind"] = "totals"
        rows.insert(-2, totals)
        self.assertEqual(check(rows, 32)["status"], "passed")
        self.assertEqual(check(rows[:-2], 32, True)["status"], "draining")
        self.assertRaises(ValueError, check, rows[:-2], 32)
        totals["spin"]["p99"] += 1
        self.assertRaises(ValueError, check, rows, 32)

    def test_no_missing_or_reordered_windows(self):
        rows = sample()
        for sequence in (rows[1:], rows[:1]+rows[2:], rows[:2]+rows[1:], rows[:1]+rows[2:0:-1]+rows[3:],
                         rows+[rows[-1]], rows[:2]+rows[-1:]):
            self.assertRaises(ValueError, check, sequence, 32, True)

    def test_rejects_partial_traffic_false_success_and_drift(self):
        cases = [
            (0, "players", 127), (0, "gateways", 1), (1, "elapsedMs", 0), (2, "round", 4),
            (1, "hallMessages", 127), (2, "roomMessages", 257), (2, "disconnects", 1), (2, "duplicates", 1),
            (3, "elapsedMs", 31999), (4, "completed", 255), (4, "refreshes", 7),
            (4, "audit.players", 12797953), (4, "audit.held", 1), (4, "audit.errors", 1),
            (4, "audit.unbalanced", 0), (4, "audit.online", 499), (4, "audit.backlog", 1),
            (4, "traffic.rejected", 1), (4, "traffic.owners", 1), (4, "traffic.overloaded", 1),
            (4, "lobby.n", 1), (4, "hosted.n", 1), (1, "scheduled.p99", float("nan")),
            (4, "scheduled.max", 102), (5, "elapsedMs", 31999),
        ]
        original = sample()
        for ix, field, replacement in cases:
            with self.subTest(field=field):
                rows = deepcopy(original)
                node = rows[ix]
                *keys, name = field.split(".")
                for key in keys:
                    node = node[key]
                node[name] = replacement
                self.assertRaises(ValueError, check, rows, 32, True)

    def test_word_chain_must_be_complete_in_every_window(self):
        rows = sample()
        self.assertRaises(ValueError, check, rows, 32, require_words=True)
        rows[0]["wordChain"] = True
        for i in (1, 2):
            rows[i]["word"] = dict(players=i*2, moves=7, frames=9, elapsedMs=900+i, cleanupMs=10+i,
                                   empty=True, members=0, seats=0, actions=7, heapBytes=1000*i, walletBacklog=2-i)
        report = check(rows, 32, require_words=True)
        self.assertEqual(report["wordChain"], dict(matches=2, twoPlayers=1, fourPlayers=1,
                                                   moves=14, frames=18, maxMs=902, maxCleanupMs=12,
                                                   maxWalletBacklog=1, heapBytes=dict(first=1000, last=2000, maximum=2000)))
        self.assertEqual(check(rows[:2], 32, True)["wordChain"]["fourPlayers"], 0)
        for field, value in (("moves", 8), ("frames", 8), ("players", 2), ("elapsedMs", 0),
                             ("empty", 1), ("members", 1), ("seats", 2), ("actions", 8), ("cleanupMs", 903),
                             ("heapBytes", 0), ("walletBacklog", -1)):
            broken = deepcopy(rows)
            broken[2]["word"][field] = value
            self.assertRaises(ValueError, check, broken, 32, True)
        del rows[2]["word"]
        self.assertRaises(ValueError, check, rows, 32, True)
        rows[0]["wordChain"] = False
        self.assertRaises(ValueError, check, rows, 32)

    def test_latency_uses_the_full_sample(self):
        rows = sample()
        rows[1]["scheduled"]["p99"] = 92
        report = check(rows, 32)
        self.assertEqual(report["worstWindowP99Ms"], 92)
        self.assertEqual(report["scheduled"]["p99"], 52)
