import unittest
from grade_wallet import grade


def sample():
    return dict(seconds=7200, okOps=95472000, ackedTx=73440000, missingAckedTx=0, ackStateMismatches=0,
                rejected=0, errors=0, invariantViolations=0, unresolvedAccounts=0, balanceMismatches=0,
                latencyMs=dict(p99=19.999),
                fixedRate=dict(rate=10200, maxInFlight=512, started=73440000, offered=73440000, capacityDrops=0,
                               scheduleMisses=0, overloaded=0, businessCompleted=73440000, businessPerSec=10200,
                               businessInWindow=73440000, businessLatencyMs=dict(p99=19.999),
                               windows=[dict(offset=i * 300, seconds=300, samples=3060000, apiSamples=3978000,
                                             spinVin=1713600, spinXu=428400, holdVin=734400, holdXu=183600,
                                             completed=3060000, p99=19.999, apiP99=19.999) for i in range(24)]))


class GradeTest(unittest.TestCase):
    def test_lab_cannot_be_submitted_as_service(self):
        r = sample()
        r["backend"] = "journal-lab"
        with self.assertRaisesRegex(ValueError, "Bộ ghi thử"):
            grade(r, "q1", 512, 10200, True, 7200, "full")

    def test_full(self):
        grade(sample(), "q1", 512, 10200, True, 7200, "full")
        for change in (lambda w: w.pop(), lambda w: w[5].update(p99=20),
                       lambda w: w[8].update(apiP99=21), lambda w: w[1].update(offset=0),
                       lambda w: w[10].update(completed=2999999)):
            r = sample()
            change(r["fixedRate"]["windows"])
            with self.assertRaises(ValueError):
                grade(r, "q1", 512, 10200, True, 7200, "full")

    def test_mix_requires_actual_hold_and_settle_in_both_currencies(self):
        for change in (lambda w: w.update(spinVin=3060000, spinXu=0, holdVin=0, holdXu=0),
                       lambda w: w.update(spinVin=1713601, spinXu=428399),
                       lambda w: w.pop("holdXu")):
            r = sample()
            change(r["fixedRate"]["windows"][3])
            with self.assertRaisesRegex(ValueError, "cơ cấu"):
                grade(r, "q1", 512, 10200, True, 7200, "full")
        r = sample()
        for w in r["fixedRate"]["windows"]:
            w["apiSamples"] = w["samples"]
        r["okOps"] = r["ackedTx"]
        with self.assertRaisesRegex(ValueError, "giữ và chốt"):
            grade(r, "q1", 512, 10200, True, 7200, "full")

    def test_screen_has_six_complete_windows_and_cannot_borrow_future_completions(self):
        r = sample()
        f = r["fixedRate"]
        r["seconds"] = 1800
        r["okOps"] //= 4
        r["ackedTx"] //= 4
        f["windows"] = f["windows"][:6]
        for key in ("started", "offered", "businessCompleted", "businessInWindow"):
            f[key] //= 4
        grade(r, "q1", 512, 10200, True, 1800, "screen")
        f["windows"][0]["completed"] += 1
        f["windows"][1]["completed"] -= 1
        with self.assertRaisesRegex(ValueError, "số đã phát"):
            grade(r, "q1", 512, 10200, True, 1800, "screen")

    def test_short_checks_receipts_and_deadline_even_when_not_grading_capacity(self):
        for field, value in (("ackedTx", 73439999), ("okOps", 73439999), ("okOps", 146880001)):
            r = sample()
            r[field] = value
            with self.subTest(field=field, value=value), self.assertRaises(ValueError):
                grade(r, "local", 512, 10200, False, 7200, "short")
        for change in (dict(businessInWindow=73440001), dict(businessPerSec=20000),
                       dict(capacityDrops=-1, scheduleMisses=1), dict(overloaded=False)):
            r = sample()
            r["fixedRate"].update(change)
            with self.subTest(change=change), self.assertRaises(ValueError):
                grade(r, "local", 512, 10200, False, 7200, "short")

    def test_short_keeps_real_refusals_and_late_completions_separate(self):
        r = sample()
        f = r["fixedRate"]
        r["rejected"] = 1
        r["ackedTx"] -= 1
        r["okOps"] -= 1
        f["businessCompleted"] -= 1
        f["businessInWindow"] -= 2
        w = f["windows"][-1]
        w["samples"] -= 1
        w["spinVin"] -= 1
        w["completed"] -= 2
        # Một lệnh trả từ chối vẫn có mẫu độ trễ nhưng không có biên nhận thành công.
        grade(r, "local", 512, 10200, False, 7200, "short")
        for field in ("apiSamples", "samples", "completed", "holdVin"):
            w[field] += 1
            with self.subTest(field=field), self.assertRaises(ValueError):
                grade(r, "local", 512, 10200, False, 7200, "short")
            w[field] -= 1

    def test_unserved(self):
        for field in ("capacityDrops", "scheduleMisses", "overloaded"):
            r = sample()
            f = r["fixedRate"]
            f[field] = 1
            if field != "overloaded":
                f["businessCompleted"] -= 1
                f["started"] -= 1
                f["businessInWindow"] -= 1
                r["ackedTx"] -= 1
                f["windows"][0]["completed"] -= 1
                f["windows"][0]["samples"] -= 1
                f["windows"][0]["spinVin"] -= 1
                f["windows"][0]["apiSamples"] -= 1
                r["okOps"] -= 1
            grade(r, "q1", 512, 10200, False, 7200, "short")
            with self.assertRaisesRegex(ValueError, "Bỏ tải"):
                grade(r, "q1", 512, 10200, True, 7200, "full")
