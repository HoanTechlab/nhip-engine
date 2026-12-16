import unittest
from unittest.mock import MagicMock, patch

from sandbox import Guard, cleanup
from loop import BASE, PROFILES, RATE, SERVICE, judge, main, search


def sample():
    w = dict(offset=0, seconds=5, samples=51000, apiSamples=66300, completed=50996, p99=4, apiP99=3,
             spinVin=28560, spinXu=7140, holdVin=12240, holdXu=3060)
    f = dict(rate=RATE, maxInFlight=384, started=51000, offered=51000, businessCompleted=51000,
             businessInWindow=50996, businessPerSec=10199.2, capacityDrops=0, scheduleMisses=0,
             overloaded=0, businessLatencyMs=dict(p99=4), windows=[w])
    return dict(backend="journal-lab", seconds=5, trial=2, players=5000, retries=0, rejected=0, errors=0,
                unresolvedAccounts=0, verifiedTx=51000, ackedTx=51000, okOps=66300, fixedRate=f,
                latencyMs=dict(p99=3))


class LoopTest(unittest.TestCase):
    def test_cli_can_restart_at_a_specific_safe_profile(self):
        for args, expected in ((["--batch", "256"], PROFILES[1]), (["--linger-us", "1400"], PROFILES[2]),
                               (["--linger-us", "0"], PROFILES[-1]), (["--service"], SERVICE[0])):
            with patch("sys.argv", ["loop.py", *args]), patch("loop.search", return_value=RATE) as check, \
                    patch("loop.tempfile.mkdtemp", return_value="trial"), patch("loop.os.umask"), \
                    patch("loop.Path.mkdir"), patch("builtins.print"):
                main()
                self.assertEqual(check.call_args.args[3][0], expected)
        for args in (["--service", "--batch", "64"], ["--linger-us", "0", "--batch", "256"],
                     ["--cpu-percent", "90"], ["--seconds", "60", "--ceiling", "14200"]):
            with patch("sys.argv", ["loop.py", *args]), patch("sys.stderr"), self.assertRaises(SystemExit):
                main()

    def test_cleanup_handles_concurrent_docker_auto_remove_and_detects_stuck_process(self):
        with patch("sandbox.subprocess.run") as rm, patch("sandbox.time.sleep"), patch("sandbox.command") as ps:
            rm.return_value.returncode = 1
            ps.side_effect = ["aabbcc owned", "another still_running"]
            cleanup("aabbcc")
            self.assertEqual(ps.call_count, 2)
            ps.side_effect = None
            ps.return_value = "aabbcc owned"
            with self.assertRaisesRegex(RuntimeError, "Chưa dọn"):
                cleanup("owned")

    def test_temperature_or_throttle_stops_only_the_current_trial(self):
        zone = MagicMock()
        (zone / "type").read_text.return_value = "x86_pkg_temp"
        for temperature, delta in ((92, 0), (88, 0), (55, 1), (0, 0)):
            with patch.object(Guard, "temp", return_value=temperature), \
                    patch.object(Guard, "count", side_effect=[0, delta, delta]), \
                    patch("sandbox.subprocess.run") as stop, patch("sandbox.Path.glob", return_value=[zone]):
                guard = Guard()
                guard.watch("owned")
                self.assertIsInstance(guard.issue, RuntimeError)
                self.assertEqual(stop.call_args.args[0], ["docker", "kill", "owned"])

    def test_check_every_receipt_and_both_percentiles(self):
        self.assertIsNone(judge(sample(), 2, 5, RATE))
        for key in ("verifiedTx", "ackedTx", "okOps", "players", "rejected", "errors", "unresolvedAccounts"):
            row = sample()
            row[key] += 1
            with self.assertRaises(ValueError):
                judge(row, 2, 5, RATE)
        for invalid in (-1, False, 0.0):
            row = sample()
            row["retries"] = invalid
            with self.assertRaisesRegex(ValueError, "Số đếm"):
                judge(row, 2, 5, RATE)
        for field, window in (("businessLatencyMs", "p99"), ("latencyMs", "apiP99")):
            row = sample()
            row["fixedRate"]["windows"][0][window] = 20
            row.get(field, row["fixedRate"].get(field))["p99"] = 20
            self.assertEqual(judge(row, 2, 5, RATE), "p99 cao")

    def test_drop_even_one_fails_and_drain_does_not_count(self):
        row = sample()
        f = row["fixedRate"]
        f.update(started=50999, businessCompleted=50999, capacityDrops=1)
        row.update(ackedTx=50999, verifiedTx=50999, okOps=66299)
        f["windows"][0].update(spinVin=28559, samples=50999, apiSamples=66299)
        self.assertIsNotNone(judge(row, 2, 5, RATE))
        row = sample()
        f = row["fixedRate"]
        f.update(businessInWindow=49999, businessPerSec=9999.8)
        f["windows"][0]["completed"] = 49999
        self.assertIsNotNone(judge(row, 2, 5, RATE))

    def test_service_uses_its_own_audit_and_only_changes_lanes(self):
        row = sample()
        row.pop("backend")
        row.pop("verifiedTx")
        row.update(lanes=8, missingAckedTx=0, ackStateMismatches=0, balanceMismatches=0, invariantViolations=0)
        self.assertIsNone(judge(row, 2, 5, RATE, 8))
        row["invariantViolations"] = 1
        with self.assertRaisesRegex(ValueError, "invariantViolations"):
            judge(row, 2, 5, RATE, 8)
        seen = []

        def run(n, rate, profile):
            seen.append(profile.lanes)
            return "p99 cao" if n < 3 else None

        self.assertEqual(search(run, 6, RATE, SERVICE), RATE)
        self.assertEqual(seen, [8, 6, 4, 4, 4])

    def test_feedback_uses_three_successive_runs_of_same_profile(self):
        seen = []

        def run(n, rate, profile):
            seen.append((rate, profile))
            return "p99 cao" if n == 3 else None

        self.assertEqual(search(run, 5, RATE), 0)
        self.assertEqual(seen[2], (RATE, BASE))
        self.assertLess(seen[3][1].linger_us, BASE.linger_us)
        self.assertEqual(search(run, 6, RATE), RATE)
        self.assertEqual(search(run, 9, RATE + 2000), RATE + 2000)

    def test_compare_one_setting_against_base_and_increase_batch_on_drop(self):
        for p in PROFILES[1:]:
            self.assertNotEqual(p.batch == BASE.batch, p.linger_us == BASE.linger_us)
        seen = []

        def run(n, rate, profile):
            seen.append(profile)
            return "bỏ lượt" if n == 1 else None

        self.assertEqual(search(run, 4, RATE), RATE)
        self.assertGreater(seen[1].batch, BASE.batch)
        self.assertEqual(seen[1].linger_us, BASE.linger_us)

    def test_does_not_retry_integrity_or_temperature_errors(self):
        def fail(n, rate, profile):
            raise RuntimeError(str(n))

        with self.assertRaisesRegex(RuntimeError, "^1$"):
            search(fail, 12, RATE)
        self.assertEqual(search(lambda *_: "thiếu công suất", 18, RATE), 0)
