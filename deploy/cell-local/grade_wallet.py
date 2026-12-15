"""Chấm báo cáo CellDrill. Không cấp PASS nếu thiếu bằng chứng về một cửa sổ."""
import json
import sys


def require(condition, reason):
    if not condition:
        raise ValueError(reason)


def latency(value):
    require(isinstance(value, (int, float)) and 0 < value < 20, "p99 thiếu hoặc đạt từ 20 ms")


def grade(r, mode, clients, rate, strict, seconds, target):
    require(seconds > 0 and r["seconds"] == seconds, "Sai thời gian chạy")
    for field in ("missingAckedTx", "ackStateMismatches", "balanceMismatches", "invariantViolations",
                  "errors", "unresolvedAccounts"):
        require(r[field] == 0, f"Sai lệch {field}")
    require(r["okOps"] > 0, "Không ghi được")
    f = r["fixedRate"]
    if rate == 0:
        require(not strict and target == "short" and f is None, "Thiếu lịch cố định")
        return
    require(f["rate"] == rate and f["maxInFlight"] == clients, "Sai lịch hoặc giới hạn chờ")
    require(f["offered"] == seconds * rate == f["started"] + f["capacityDrops"] + f["scheduleMisses"]
            and f["businessCompleted"] + r["rejected"] == f["started"], "Không đối chiếu được lịch")
    if not strict and target == "short":
        return
    require(mode == "q1" and rate >= 10000, "Thiếu Q1 hoặc tải mục tiêu")
    if target != "short":
        require(rate == 10200 and seconds == {"screen": 1800, "full": 7200}[target], "Sai lịch L3")
    require(f["capacityDrops"] == f["scheduleMisses"] == r["rejected"] == f["overloaded"] == 0,
            "Bỏ tải, lỡ lịch hoặc từ chối")
    require(f["started"] == r["ackedTx"] and 10000 * seconds <= f["businessInWindow"] <= f["started"]
            and 10000 <= f["businessPerSec"] and abs(f["businessPerSec"] - f["businessInWindow"] / seconds) < 0.000501,
            "Thiếu biên nhận hoặc thiếu giao dịch đúng hạn")
    latency(f["businessLatencyMs"]["p99"])
    latency(r["latencyMs"]["p99"])
    rows = f["windows"]
    require(len(rows) == (seconds + 299) // 300, "Thiếu cửa sổ")
    completed = 0
    for offset, w in zip(range(0, seconds, 300), rows):
        duration = min(300, seconds - offset)
        require(w["offset"] == offset and w["seconds"] == duration
                and w["samples"] == rate * duration and w["samples"] <= w["apiSamples"] <= 2 * w["samples"]
                and w["completed"] >= 10000 * duration, f"Sai cửa sổ bắt đầu từ giây {offset}")
        completed += w["completed"]
        require(completed <= rate * (offset + duration), "Hoàn tất nhiều hơn số đã phát")
        if target in ("screen", "full"):
            # Cơ cấu tính theo lịch, bao gồm cả giao dịch hoàn tất sau mốc kết thúc.
            packets = rate * duration // 50
            counts = tuple(w.get(k) for k in ("spinVin", "spinXu", "holdVin", "holdXu"))
            require(counts == (28 * packets, 7 * packets, 12 * packets, 3 * packets),
                    f"Sai cơ cấu giao dịch hoặc loại tiền ở giây {offset}")
            require(w["apiSamples"] == 65 * packets, f"Sai số lệnh giữ và chốt ở giây {offset}")
        latency(w["p99"])
        latency(w["apiP99"])
    require(sum(w["completed"] for w in rows) == f["businessInWindow"]
            and sum(w["apiSamples"] for w in rows) == r["okOps"], "Lệch tổng cửa sổ")


if __name__ == "__main__":
    mode, clients, rate, strict, seconds, target = sys.argv[1:]
    report = json.load(sys.stdin)
    print("T-S5-5", mode, clients, json.dumps(report, ensure_ascii=False))
    try:
        grade(report, mode, int(clients), int(rate), strict == "1", int(seconds), target)
    except (ValueError, TypeError, KeyError) as exc:
        sys.exit(f"Không đạt {target} · {exc}")
    if strict == "1":
        print("Đạt kiểm số liệu", target)
