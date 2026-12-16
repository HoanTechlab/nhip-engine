import unittest

from live import grade


class LiveLoadTest(unittest.TestCase):
    def setUp(self):
        self.sample = dict(rooms=4, players=8, seconds=30, hz=20, sent=4800, count=4800, errors=0, late=0,
                           mismatches=0, applied=4752, coalesced=48, failures={}, atEnd=6, framesMin=50,
                           tickMin=58, p50=18, p95=35, p99=49.99, max=100, thermalEvents=0)

    def test_samples_reconcile(self):
        grade(self.sample, 4, 30, 20)

    def test_fails_closed(self):
        for patch in [{"tickMin": 57.9}, {"framesMin": 49}, {"thermalEvents": None}, {"thermalEvents": 1},
                      {"p99": 50}, {"p95": float("nan")}, {"late": 1}, {"applied": 4751, "coalesced": 49},
                      {"applied": 4800}, {"errors": 1}, {"mismatches": 1}, {"sent": 4799}, {"seconds": 29}]:
            with self.subTest(change=patch), self.assertRaises(ValueError):
                grade(dict(self.sample, **patch), 4, 30, 20)
