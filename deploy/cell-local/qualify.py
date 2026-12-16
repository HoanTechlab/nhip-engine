"""Chấm bằng chứng năng lực và phục hồi của cùng một bản dựng. Không tự phát hành."""
import argparse
import json
import math
import re
import sys
from pathlib import Path

from grade_wallet import grade as grade_wallet, require


def number(row, key, minimum=0, real=False):
    value = row[key]
    require((type(value) is int or real and type(value) is float and math.isfinite(value))
            and value >= minimum, f"Số đo sai ở {key}")
    return value


def yes(row, *keys):
    for key in keys:
        require(row[key] is True, f"Thiếu xác nhận {key}")


def zero(row, *keys):
    for key in keys:
        require(number(row, key) == 0, f"Vi phạm {key}")


def below(row, key, limit):
    require(0 < number(row, key, real=True) < limit, f"Vượt ngưỡng {key}")


def counts(row):
    zero(row, "missing", "duplicateEffects", "unresolved", "balanceMismatches")
    require(number(row, "scheduled", 1) == number(row, "confirmed", 1), "Không đủ xác nhận")


def topology(row):
    number(row, "cells", 2)
    number(row, "regions", 2)
    number(row, "databaseDomains", 3)
    yes(row, "separateGenerators", "separateDomains", "synchronousQuorum", "spaceChecked",
        "journalAndWalletReplicated", "isolatedTestData")


def l1(row):
    counts(row)
    number(row, "seconds", 1800)
    number(row, "minAuthenticated", 200000)
    number(row, "minOnUnit", 50000)
    require(number(row, "unitCpu", 1) <= 4 and number(row, "unitGiB", 1) <= 8, "Cổng vượt cấu hình")
    yes(row, "tls", "heartbeat", "fanout")
    number(row, "probeSessions", 100000)
    number(row, "probeRps", 5000)
    below(row, "gatewayP99Ms", 5)
    zero(row, "skipped", "rejected", "dropped")


def l2(row):
    counts(row)
    zero(row, "skipped", "rejected", "dropped")
    number(row, "roomSize", 50000)
    rounds = row["rounds"]
    require(type(rounds) is list and len(rounds) >= 3, "Thiếu ván")
    seen = set()
    total = 0
    for entry in rounds:
        seen.add(number(entry, "round", 1))
        zero(entry, "backlog", "unsettled", "unbalanced")
        require(number(entry, "delivered", row["roomSize"]) == number(entry, "expectedRecipients"), "Thiếu kết quả")
        number(entry, "drainMs", real=True)
        values = entry["confirmedHoldsPerSecond"]
        require(type(values) is list and len(values) >= 10, "Thiếu chuỗi giữ tiền")
        streak = best = 0
        for n in values:
            require(type(n) is int and n >= 0, "Số vé sai")
            total += n
            streak = streak + 1 if n >= 10000 else 0
            best = max(streak, best)
        require(best >= 10, "Thiếu 10 giây liên tiếp")
    require(len(seen) == len(rounds) and total == row["confirmed"], "Trùng ván hoặc lệch số vé")


def l3(row):
    for name, seconds in (("screen", 1800), ("full", 7200)):
        report = row[name]
        require(report["backend"] == "wallet" and row["mode"] == "q1", "Thiếu dịch vụ ví Q1")
        # --clients chỉ dành cho tải vòng kín. Lịch cố định dùng --max-inflight.
        clients = number(report["fixedRate"], "maxInFlight", 1)
        grade_wallet(report, row["mode"], clients, 10200, True, seconds, name)


def l4(row):
    counts(row)
    duration = number(row, "seconds", 3600)
    number(row, "minPerCell", 100000)
    number(row, "cells", 2)
    mix = row["perType"]
    total = row["scheduled"]
    require(type(mix) is dict and len(mix) == 6 and sum(mix.values()) == total and total >= duration * 5000
            and all(type(n) is int and n * 20 >= total for n in mix.values()), "Thiếu tải một trong sáu kiểu")
    yes(row, "includesWallet", "includesRetries", "faultWindowsReported")
    below(row, "p99Ms", 50)
    below(row, "sameCellP95Ms", 200)
    below(row, "crossCellP95Ms", 300)


def f1(row):
    counts(row)
    require(0 < number(row, "ownerRecoveryMaxMs", real=True) <= 10000, "Đổi chủ quá chậm")
    zero(row, "doubleWriters", "lostAcknowledged", "replayDifferences")
    yes(row, "lostProcess", "lostDomain", "lostCell", "blockedUnsafePromotion", "separatePlannedHandoff")


def f2(row):
    number(row, "confirmedBeforeLoss", 1)
    yes(row, "lostRegion", "independentAudit", "idleHeartbeat", "fencedOldWriter", "inFlightChecked")
    require(number(row, "rpoMs", real=True) <= 5000 and 0 < number(row, "rtoMs", real=True) <= 900000,
            "Vượt ngưỡng khôi phục vùng")


def f3(row):
    number(row, "soakSeconds", 86400)
    counts(row)
    yes(row, "outboxRecovered", "pointInTimeRestore", "rollingUpgrade", "rollback", "sessionsResumed",
        "onCallTested", "quarterlyDrill", "monitored")
    require(28 <= number(row, "calendarDays") <= 31, "Thiếu tháng thực tế")
    availability = row["monthlyAvailability"]
    require(type(availability) is dict and len(availability) >= 2 and all(
        0.9995 <= number(availability, cell, real=True) <= 1 for cell in availability), "Thiếu độ sẵn sàng")


CHECKS = {"topology": topology, "L1": l1, "L2": l2, "L3": l3, "L4": l4, "F1": f1, "F2": f2, "F3": f3}


def invalid_constant(_):
    raise ValueError("Số không hữu hạn")


def unique_fields(pairs):
    row = dict(pairs)
    require(len(row) == len(pairs), "Trùng trường dữ liệu")
    return row


def assess(folder, revision):
    require(re.fullmatch("[0-9a-f]{40}", revision), "Cần mã Git đầy đủ")
    results = {}
    target = None
    for name, check in CHECKS.items():
        path = folder / f"{name}.json"
        if not path.is_file():
            results[name] = "CHƯA ĐO"
            continue
        try:
            row = json.loads(path.read_text(encoding="utf-8"), object_pairs_hook=unique_fields,
                             parse_constant=invalid_constant)
            require(row["revision"] == revision and row["scope"] == "target", "Sai bản dựng hoặc phạm vi")
            require(re.fullmatch("[a-zA-Z0-9_-]{1,64}", row["campaign"]), "Sai định danh đợt đo")
            if target is not None:
                require(target == row["campaign"], "Khác đợt đo")
            check(row)
            if name == "topology":
                target = row["campaign"]
            results[name] = "ĐẠT"
        except (KeyError, TypeError, ValueError, OSError, OverflowError) as exc:
            results[name] = "TRƯỢT · " + (str(exc) if isinstance(exc, (ValueError, KeyError)) else "Dữ liệu sai")
    return results


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("folder", type=Path)
    parser.add_argument("--revision", required=True)
    args = parser.parse_args()
    result = assess(args.folder, args.revision)
    print(json.dumps(result, ensure_ascii=False, indent=2))
    return 0 if all(status == "ĐẠT" for status in result.values()) else 2


if __name__ == "__main__":
    sys.exit(main())
