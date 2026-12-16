import unittest
from copy import deepcopy

from loop import grade, passes, sweep


class EngineLoopTest(unittest.TestCase):
    def setUp(self):
        self.plan = dict(rooms=16, players=64, turns=12, nodes=2, lanes=1, rate=0)
        self.row = dict(self.plan, total=768, sent=768, received=128, duplicates=16,
                        perSecond=768, elapsedMs=1000, sentInWindow=768, doneInWindow=768,
                        traffic=dict(rooms=16, intents=768, resolved=768, broken=0, min=48, max=48,
                                     submitted=768, finished=768, rejected=0, overloaded=0, roomErrors=0,
                                     fallbacks=0, pageQueries=5, pageRequests=100, accessRequests=1412,
                                     forwarded=500, accessQueries=400, owners=2),
                        audit=dict(actions=768, spins=768, unfinishedOrRefused=0, entries=2560, players=57856,
                                   held=0, pot=768, unbalanced=False, errors=0, backlog=0, online=90, batches=90))
        for field, n in (("spin", 768), ("dispatchLag", 768), ("fromSchedule", 768), ("chat", 16), ("lobby", 32)):
            self.row[field] = dict(n=n, p50=10, p95=30, p99=50, max=100)

    def test_rejects_missing_or_inconsistent_evidence(self):
        grade(self.row, self.plan)
        for field, value in [("received", 127), ("sent", 767), ("sentInWindow", 767), ("duplicates", 17), ("lobby.n", 0),
                             ("traffic.forwarded", 499), ("traffic.owners", 1), ("traffic.broken", 1),
                             ("traffic.rejected", 1), ("traffic.fallbacks", 1), ("traffic.roomErrors", 1),
                             ("audit.unbalanced", True), ("audit.backlog", 1), ("audit.online", 89),
                             ("audit.players", 57855), ("audit.entries", 2561), ("audit.pot", 767),
                             ("chat.p99", float("nan")), ("fromSchedule.p99", 49), ("perSecond", 900)]:
            row = deepcopy(self.row)
            obj, _, key = field.rpartition(".")
            (row[obj] if obj else row)[key] = value
            with self.subTest(field=field), self.assertRaises(ValueError):
                grade(row, self.plan)

    def test_late_requests_count_after_the_window_and_latency_starts_at_planned_time(self):
        plan = dict(self.plan, rate=768)
        self.row.update(rate=768, doneInWindow=752)
        grade(self.row, plan)
        self.assertFalse(passes([self.row], 60))
        self.row["doneInWindow"] = 753
        self.assertTrue(passes([self.row], 60))
        self.row["fromSchedule"]["p99"] = 80
        self.assertFalse(passes([self.row], 60))
        self.row.update(perSecond=1536, elapsedMs=500)
        with self.assertRaises(ValueError):
            grade(self.row, plan)

    def test_switches_lanes_when_the_peak_winner_misses_the_schedule(self):
        calls = []

        def run(lanes, rate):
            calls.append((lanes, rate))
            if not rate:
                return dict(self.row, perSecond=800 + lanes)
            return dict(self.row, doneInWindow=768 if lanes == 1 else 710)

        result = sweep(run, [1, 2], 1, [400, 500], 80)
        self.assertEqual(calls, [(1, 0), (2, 0), (2, 400), (1, 400), (1, 500)])
        self.assertEqual(result["lanes"], 2)
        self.assertEqual(result["passedLanes"], 1)
        self.assertEqual(result["passedRate"], 500)

    def test_selects_highest_floor_then_stops_after_first_failed_step(self):
        calls = []
        speeds = iter([990, 820, 840, 730])

        def run(lanes, rate):
            calls.append((lanes, rate))
            if not rate:
                return dict(self.row, perSecond=next(speeds))
            return dict(self.row, doneInWindow=768 if rate == 500 else 710)

        result = sweep(run, [1, 2], 2, [500, 600, 700], 80)
        self.assertEqual(calls[:4], [(1, 0), (2, 0), (2, 0), (1, 0)])
        self.assertEqual(calls[4:], [(2, 500)] * 2 + [(2, 600)] * 2 + [(1, 600)] * 2)
        self.assertEqual(result["lanes"], 2)
        self.assertEqual(result["passedRate"], 500)
        self.assertEqual(result["floorPerSecond"], 820)
