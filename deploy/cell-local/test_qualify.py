import json
import tempfile
import unittest
from pathlib import Path

import qualify
from test_grade_wallet import sample


def evidence():
    screen = sample()
    screen.update(seconds=1800, backend="wallet", clients=64)
    f = screen["fixedRate"]
    for key in ["okOps", "ackedTx"]:
        screen[key] //= 4
    for key in ["started", "offered", "businessCompleted", "businessInWindow"]:
        f[key] //= 4
    f["windows"] = f["windows"][:6]
    full = dict(sample(), backend="wallet", clients=64)
    counts = dict(missing=0, duplicateEffects=0, unresolved=0, balanceMismatches=0,
                  scheduled=300000, confirmed=300000)
    regular = dict(counts, skipped=0, rejected=0, dropped=0)
    return {
        "topology": dict(cells=2, regions=2, databaseDomains=3, separateGenerators=True, separateDomains=True,
                         synchronousQuorum=True, spaceChecked=True, journalAndWalletReplicated=True,
                         isolatedTestData=True),
        "L1": dict(regular, seconds=1800, minAuthenticated=200000, minOnUnit=50000, unitCpu=4, unitGiB=8,
                   tls=True, heartbeat=True, fanout=True, probeSessions=100000, probeRps=5000, gatewayP99Ms=4.9),
        "L2": dict(regular, roomSize=50000, rounds=[
            dict(round=i, backlog=0, unsettled=0, unbalanced=0, delivered=50000, expectedRecipients=50000,
                 drainMs=25, confirmedHoldsPerSecond=[10000] * 10) for i in range(1, 4)]),
        "L3": dict(mode="q1", screen=screen, full=full),
        "L4": dict(counts, scheduled=18000000, confirmed=18000000, seconds=3600, minPerCell=100000, cells=2,
                   perType={str(i): 3000000 for i in range(6)}, includesWallet=True, includesRetries=True,
                   faultWindowsReported=True, p99Ms=49, sameCellP95Ms=199, crossCellP95Ms=299),
        "F1": dict(counts, ownerRecoveryMaxMs=10000, doubleWriters=0, lostAcknowledged=0, replayDifferences=0,
                   lostProcess=True, lostDomain=True, lostCell=True, blockedUnsafePromotion=True,
                   separatePlannedHandoff=True),
        "F2": dict(confirmedBeforeLoss=1, lostRegion=True, independentAudit=True, idleHeartbeat=True,
                   fencedOldWriter=True, inFlightChecked=True, rpoMs=5000, rtoMs=900000),
        "F3": dict(counts, soakSeconds=86400, outboxRecovered=True, pointInTimeRestore=True, rollingUpgrade=True,
                   rollback=True, sessionsResumed=True, onCallTested=True, quarterlyDrill=True, monitored=True,
                   calendarDays=30, monthlyAvailability={"a": 0.9995, "b": 0.9999}),
    }


class QualificationTest(unittest.TestCase):
    def test_no_pass_without_matching_campaign(self):
        with tempfile.TemporaryDirectory() as name:
            folder = Path(name)
            revision = "f" * 40
            self.assertEqual(set(qualify.assess(folder, revision).values()), {"CHƯA ĐO"})
            for key, data in evidence().items():
                data.update(revision=revision, campaign="a", scope="target")
                (folder / f"{key}.json").write_text(json.dumps(data))
            report = qualify.assess(folder, revision)
            self.assertTrue(all(v == "ĐẠT" for v in report.values()), report)
            self.assertNotIn("ĐẠT", qualify.assess(folder, "e" * 40).values())
            for invalid in [dict(scope="local"), dict(campaign="other"), dict(scope=True)]:
                (folder / "F3.json").write_text(json.dumps(dict(data, **invalid)))
                self.assertIn("TRƯỢT", qualify.assess(folder, revision)["F3"])

    def test_each_gate_rejects_missing_or_excessive_values(self):
        for name, bad in [("topology", {"separateDomains": 1}), ("L1", {"gatewayP99Ms": 5}),
                          ("L1", {"rejected": False}), ("L2", {"missing": 1}),
                          ("L3", {"mode": "local"}), ("L4", {"p99Ms": 50}),
                          ("L4", {"sameCellP95Ms": float("nan")}), ("F1", {"ownerRecoveryMaxMs": 10001}),
                          ("F2", {"rpoMs": 5001}), ("F3", {"calendarDays": 1}),
                          ("F3", {"monthlyAvailability": {"a": 1, "b": 0.9}})]:
            with self.subTest(gate=name, bad=bad), self.assertRaises(ValueError):
                qualify.CHECKS[name](dict(evidence()[name], **bad))

    def test_windows_cannot_hide_outliers_with_average(self):
        rows = evidence()
        rows["L2"]["rounds"][2]["confirmedHoldsPerSecond"][4:6] = [9999, 10001]
        rows["L3"]["full"]["fixedRate"]["windows"][15]["apiP99"] = 20
        for name in ["L2", "L3"]:
            with self.assertRaises(ValueError):
                qualify.CHECKS[name](rows[name])

    def test_no_duplicate_keys(self):
        with self.assertRaises(ValueError):
            qualify.unique_fields([("missing", 1), ("missing", 0)])
