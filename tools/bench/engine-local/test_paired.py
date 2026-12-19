import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

from loop import ThermalThrottle
from paired import collect, summary, versions


def sample(speed, p99, on_time=256):
    return dict(perSecond=speed, fromSchedule={"p99": p99}, doneInWindow=on_time, total=256,
                traffic=dict(pageQueries=20, accessQueries=350))


class PairedLoopTest(unittest.TestCase):
    def test_alternates_order_at_both_rates_and_keeps_all_samples(self):
        calls = []

        def run(side, rate, index, attempt):
            calls.append((side, rate))
            return sample(100, 10)

        rows, rejected = collect(run, 4, 60, 0, self.fail)
        self.assertEqual(calls, [(side, rate) for rate in (0, 60)
                                 for side in ["before", "after", "after", "before"] * 2])
        self.assertEqual(rejected, [])
        self.assertEqual(len(rows), 8)
        self.assertIsNone(summary(rows, 0)["before"]["passed"])
        self.assertTrue(summary(rows, 60)["after"]["passed"])

    def test_pair_with_hot_second_sample_restarts_both_in_same_order(self):
        calls = []

        def run(side, rate, index, attempt):
            calls.append((side, attempt))
            if len(calls) == 2:
                raise ThermalThrottle()
            return sample(attempt, 30)

        pauses = []
        rows, rejected = collect(run, 1, 60, 1, lambda: pauses.append(True))
        self.assertEqual(calls[:4], [("before", 1), ("after", 1), ("before", 2), ("after", 2)])
        self.assertEqual(rows[0]["before"]["perSecond"], 2)
        self.assertEqual(rejected, [dict(rate=0, pair=1, attempt=1)])
        self.assertEqual(pauses, [True])

    def test_never_retries_wrong_balance_or_exceeds_heat_budget(self):
        def bad(*args):
            raise ValueError("Lệch số dư")

        def hot(*args):
            raise ThermalThrottle()

        with self.assertRaisesRegex(ValueError, "Lệch"):
            collect(bad, 4, 60, 2, self.fail)
        with self.assertRaises(ThermalThrottle):
            collect(hot, 4, 60, 0, self.fail)

    def test_reports_paired_changes_without_hiding_late_sample(self):
        rows = [dict(rate=60, before=sample(100, 50), after=sample(110, 25)),
                dict(rate=60, before=sample(50, 40), after=sample(100, 60)),
                dict(rate=60, before=sample(200, 100), after=sample(50, 300, 250))]
        stats = summary(rows, 60)
        self.assertEqual(stats["medianPairedSpeedChangePct"], 10)
        self.assertEqual(stats["medianPairedP99ChangePct"], 50)
        self.assertEqual(stats["fasterPairs"], 2)
        self.assertEqual(stats["lowerP99Pairs"], 1)
        self.assertEqual(stats["after"]["done"], 762)
        self.assertFalse(stats["after"]["passed"])
        with self.assertRaises(ValueError):
            summary(rows[:2], 60)

    def test_requires_distinct_versions_of_the_same_load_scenario(self):
        with tempfile.TemporaryDirectory() as temp:
            roots = {key: Path(temp) / key for key in ("before", "after")}
            for name, root in roots.items():
                path = root / "client/packages/net/test-integration/multi-room.it.ts"
                path.parent.mkdir(parents=True)
                path.write_text(name)
            with patch("paired.revision", return_value="same"), self.assertRaisesRegex(ValueError, "trùng"):
                versions(roots)
            with patch("paired.revision", side_effect=["v1", "v2"]), self.assertRaisesRegex(ValueError, "kịch bản"):
                versions(roots)
