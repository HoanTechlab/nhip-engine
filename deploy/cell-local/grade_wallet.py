"""Chấm báo cáo CellDrill. Không cấp PASS nếu thiếu bằng chứng về một cửa sổ."""
import json
import sys


def require(condition, reason):
    if not condition:
        raise ValueError(reason)


def latency(value):
    require(type(value) in (int, float) and 0 < value < 20, "p99 thiếu hoặc đạt từ 20 ms")


def check_counts(report, *fields):
    require(isinstance(report, dict), "Thiếu nhóm số liệu")
    for field in fields:
        value = report.get(field)
        require(type(value) is int and value >= 0, f"Số đếm không hợp lệ {field}")


def grade(r, mode, clients, rate, strict, seconds, target):
    require(isinstance(r, dict) and r.get("backend", "wallet") == "wallet", "Bộ ghi thử không dùng chấm dịch vụ ví")
    require(seconds > 0 and r["seconds"] == seconds, "Sai thời gian chạy")
    failures = ("missingAckedTx", "ackStateMismatches", "balanceMismatches", "invariantViolations",
                "errors", "unresolvedAccounts")
    check_counts(r, *failures, "okOps", "ackedTx", "rejected")
    for field in failures:
        require(r[field] == 0, f"Sai lệch {field}")
    require(r["okOps"] > 0, "Không ghi được")
    f = r["fixedRate"]
    if rate == 0:
        require(not strict and target == "short" and f is None, "Thiếu lịch cố định")
        return
    check_counts(f, "rate", "maxInFlight", "offered", "started", "capacityDrops", "scheduleMisses",
                 "businessCompleted", "businessInWindow", "overloaded")
    require(f["rate"] == rate and f["maxInFlight"] == clients, "Sai lịch hoặc giới hạn chờ")
    require(f["offered"] == seconds * rate == f["started"] + f["capacityDrops"] + f["scheduleMisses"]
            and f["businessCompleted"] + r["rejected"] == f["started"], "Không đối chiếu được lịch")
    # Bài ngắn được phép không theo kịp tải. Mọi giao dịch báo xong vẫn phải có biên nhận.
    done = f["businessCompleted"]
    require(done == r["ackedTx"] and done <= r["okOps"] <= 2 * done, "Lệch biên nhận hoặc số lệnh ví")
    require(f["businessInWindow"] <= done
            and abs(f["businessPerSec"] - f["businessInWindow"] / seconds) < 0.000501,
            "Lệch số giao dịch đúng hạn")
    enforcing = strict or target != "short"
    if enforcing:
        require(mode == "q1" and rate >= 10000, "Thiếu Q1 hoặc tải mục tiêu")
        if target != "short":
            require(rate == 10200 and seconds == {"screen": 1800, "full": 7200}[target], "Sai lịch L3")
        require(f["capacityDrops"] == f["scheduleMisses"] == r["rejected"] == f["overloaded"] == 0,
                "Bỏ tải, lỡ lịch hoặc từ chối")
        require(f["businessInWindow"] >= 10000 * seconds and f["businessPerSec"] >= 10000,
                "Thiếu giao dịch đúng hạn")
        latency(f["businessLatencyMs"]["p99"])
        latency(r["latencyMs"]["p99"])
    rows = f["windows"]
    require(len(rows) == (seconds + 299) // 300, "Thiếu cửa sổ")
    completed = samples = api_samples = successful_ops = 0
    for offset, w in zip(range(0, seconds, 300), rows):
        check_counts(w, "offset", "seconds", "samples", "completed", "apiSamples")
        duration = min(300, seconds - offset)
        require(w["offset"] == offset and w["seconds"] == duration
                and w["samples"] <= rate * duration and w["samples"] <= w["apiSamples"],
                f"Sai cửa sổ bắt đầu từ giây {offset}")
        samples += w["samples"]
        completed += w["completed"]
        api_samples += w["apiSamples"]
        require(completed <= samples, "Hoàn tất nhiều hơn số đã phát")
        if enforcing:
            require(w["samples"] == rate * duration and w["apiSamples"] <= 2 * w["samples"]
                    and w["completed"] >= 10000 * duration, f"Thiếu tải ở giây {offset}")
            if target in ("screen", "full"):
                # Cơ cấu tính theo lịch, bao gồm cả giao dịch hoàn tất sau mốc kết thúc.
                packets = rate * duration // 50
                counts = tuple(w.get(k) for k in ("spinVin", "spinXu", "holdVin", "holdXu"))
                require(counts == (28 * packets, 7 * packets, 12 * packets, 3 * packets),
                        f"Sai cơ cấu giao dịch hoặc loại tiền ở giây {offset}")
                require(w["apiSamples"] == 65 * packets, f"Sai số lệnh giữ và chốt ở giây {offset}")
            latency(w["p99"])
            latency(w["apiP99"])
        check_counts(w, "spinVin", "spinXu", "holdVin", "holdXu")
        holds = w["holdVin"] + w["holdXu"]
        successful_ops += w["samples"] + holds
        require(w["samples"] == w["spinVin"] + w["spinXu"] + holds
                and w["samples"] + holds <= w["apiSamples"],
                f"Lệch số giao dịch hoặc số lệnh ở giây {offset}")
    require(successful_ops == r["okOps"], "Lệch số lệnh so với cơ cấu giao dịch")
    # Một lần từ chối có mẫu lệnh nhưng không tạo biên nhận giao dịch thành công.
    require(samples == done and completed == f["businessInWindow"]
            and api_samples == r["okOps"] + r["rejected"], "Lệch tổng cửa sổ")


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
