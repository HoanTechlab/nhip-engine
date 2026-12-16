#!/usr/bin/env python3
"""Vòng thử ví ghi tuần tự trên máy cục bộ. Dừng khi sai tiền, hỏng dữ liệu hoặc quá nóng."""
import argparse
import json
import os
import signal
import sys
import tempfile
import time
from pathlib import Path

from sandbox import ROOT, Profile, measure

sys.path.insert(0, str(ROOT / "deploy/cell-local"))
from grade_wallet import grade

RATE = 10_200
REPEAT = 3
# (số lệnh tối đa một lô, thời gian gom thêm bằng µs)
BASE = Profile(128, 800)
# So với mốc BASE, mỗi ứng viên chỉ thay một tham số.
PROFILES = (BASE, Profile(256, 800), Profile(128, 1400), Profile(128, 200), Profile(64, 800), Profile(128, 0))
SERVICE = tuple(Profile(64, 0, n) for n in (8, 6, 4, 2, 1))


def require(ok, message):
    if not ok:
        raise ValueError(message)


def judge(row, trial, seconds, rate, lanes=0):
    """Kết quả không có đủ bằng chứng phải dừng vòng lặp, không đổi cấu hình để bỏ qua."""
    f = row["fixedRate"]
    if lanes:
        grade(row, "local", 384, rate, False, seconds, "short")
        require(row["lanes"] == lanes and trial == 2, "Sai số làn ví")
    else:
        require(row["backend"] == "journal-lab" and row["trial"] == trial
                and row["verifiedTx"] == row["ackedTx"], "Sai lượt hoặc biên nhận thử")
    require(row["seconds"] == seconds and row["players"] == 5000
            and f["maxInFlight"] == 384 and f["rate"] == rate, "Sai kịch bản")
    require(all(type(value) is int and value >= 0 for value in
                (row["okOps"], row["ackedTx"], row["retries"], row["errors"], row["unresolvedAccounts"],
                 row["rejected"], f["capacityDrops"], f["scheduleMisses"], f["overloaded"], f["started"],
                 f["businessInWindow"], f["businessCompleted"])), "Số đếm không hợp lệ")
    require(row["errors"] == row["unresolvedAccounts"] == row["rejected"] == 0, "Lỗi lệnh hoặc tài khoản")
    require(row["ackedTx"] == f["businessCompleted"] == f["started"] > 0, "Sai biên nhận")
    require(f["offered"] == seconds * rate == f["started"] + f["capacityDrops"] + f["scheduleMisses"], "Lệch lịch")
    w, = f["windows"]
    mix = w["spinVin"], w["spinXu"], w["holdVin"], w["holdXu"]
    require(w["offset"] == 0 and w["seconds"] == seconds and w["samples"] == f["started"] == sum(mix)
            and row["okOps"] == w["apiSamples"] == w["samples"] + sum(mix[2:]), "Lệch cơ cấu")
    require(0 <= w["completed"] == f["businessInWindow"] <= w["samples"]
            and abs(f["businessPerSec"] - w["completed"] / seconds) < .000501, "Sai công suất")
    require(0 < w["p99"] == f["businessLatencyMs"]["p99"] and 0 < w["apiP99"] == row["latencyMs"]["p99"],
            "Thiếu mẫu độ trễ")
    if f["capacityDrops"] or f["scheduleMisses"] or f["overloaded"] or row["retries"]:
        return "bỏ lượt, lỡ lịch hoặc gửi lại"
    require(mix == tuple(n * (rate * seconds // 50) for n in (28, 7, 12, 3)), "Sai tỷ lệ VIN/XU")
    if trial == 1:
        return None  # Lượt khởi động có biên nhận riêng, không gộp độ trễ vào lượt đo.
    if w["completed"] < (rate - 200) * seconds:
        return "thiếu giao dịch đúng hạn"
    if max(w["p99"], w["apiP99"]) >= 20:
        return "p99 cao"
    return None


def search(run, attempts, ceiling, profiles=PROFILES):
    rate, confirmed, streak, profile = RATE, 0, 0, profiles[0]
    tried = set()
    for number in range(1, attempts + 1):
        reason = run(number, rate, profile)
        if reason:
            streak = 0
            tried.add(profile)
            choices = [p for p in profiles if p not in tried]
            if not choices:
                break
            # Trễ cao thì giảm chờ. Khi thiếu công suất thì ưu tiên tăng lô, giảm số lần ghi.
            if profile.lanes:
                profile = choices[0]
            elif reason == "p99 cao":
                profile = min(choices, key=lambda p: (p.linger_us, p.batch))
            else:
                profile = max(choices, key=lambda p: (p.batch, p.linger_us))
            continue
        streak += 1
        if streak == REPEAT:
            confirmed = rate
            if rate == ceiling or number + REPEAT > attempts:
                break
            rate = min(ceiling, rate + 2000)
            streak = 0
            tried.clear()
    return confirmed


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--service", action="store_true", help="Đo CellDrill trên dịch vụ ví hiện hành")
    parser.add_argument("--batch", type=int, choices=(64, 128, 256),
                        help="Giới hạn lô thử đầu tiên để kiểm lại cấu hình đã tìm được")
    parser.add_argument("--linger-us", type=int, choices=(0, 200, 800, 1400),
                        help="Thời gian chờ gom lệnh ban đầu của bản ghi thử, tính bằng micro giây")
    parser.add_argument("--cpu-percent", type=int, default=60, choices=(60, 75),
                        help="Phần trăm của một luồng CPU cho cả Java và PostgreSQL, không đổi giữa các lượt")
    parser.add_argument("--rest-seconds", type=int, default=12, choices=range(12, 91), metavar="12..90",
                        help="Số giây nghỉ giữa hai lần tạo kho, ngoài thời gian đo")
    parser.add_argument("--seconds", type=int, default=30)
    parser.add_argument("--attempts", type=int, default=6)
    parser.add_argument("--ceiling", type=int, default=RATE)
    parser.add_argument("--wal-dir", type=Path, help="Thư mục cha có sẵn cho dữ liệu ghi trước tạm thời")
    args = parser.parse_args()
    if not (5 <= args.seconds <= 60 and 1 <= args.attempts <= 18 and RATE <= args.ceiling <= 30_000
            and args.ceiling % 50 == 0 and args.seconds * args.ceiling <= 650_000):
        parser.error("Cần 5–60 giây, 1–18 lượt, trần 10.200–30.000 theo bội 50, tối đa 650.000 giao dịch/lượt")
    if args.service and (args.batch is not None or args.linger_us is not None):
        parser.error("--batch và --linger-us chỉ áp dụng cho bản ghi thử")
    first = Profile(args.batch or BASE.batch, BASE.linger_us if args.linger_us is None else args.linger_us)
    if first not in PROFILES:
        parser.error("Chỉ đổi một trong hai tham số so với mốc lô 128 và 800 micro giây")
    profiles = SERVICE if args.service else (first, *(p for p in PROFILES if p != first))
    os.umask(0o077)
    local = ROOT / "local"
    local.mkdir(exist_ok=True)
    out = Path(tempfile.mkdtemp(prefix="wallet-loop-", dir=local))
    mode = "Dịch vụ ví" if args.service else "Nhật ký thử"
    print(f"{mode} · {args.cpu_percent}% một luồng CPU · kết quả ở local/{out.name}", flush=True)

    def run(n, rate, profile):
        if n > 1:
            # Nghỉ giữa hai kho tạm, ngoài cả hai lượt. Vẫn kiểm tra nhiệt lại trước khi khởi tạo.
            time.sleep(args.rest_seconds)
        config = (f"{profile.lanes} làn" if profile.lanes else f"lô {profile.batch} · chờ {profile.linger_us} µs")
        print(f"Lượt {n} · lịch {rate}/s · {config}", flush=True)
        try:
            result = measure(local, args.wal_dir or local, args.seconds, rate, profile, args.cpu_percent)
        except Exception as exc:
            # Giữ lại dấu vết lượt bị ngắt. Không lưu tham số Docker, thông tin đăng nhập hoặc đường dẫn máy.
            note = dict(aborted=True, attempt=n, rate=rate, seconds=args.seconds, mode=mode,
                        cpuPercent=args.cpu_percent, error=type(exc).__name__)
            (out / f"{n}.aborted.json").write_text(json.dumps(note, ensure_ascii=False) + "\n")
            raise
        if args.service:
            row, = result["runs"]
            warm_issue = None
        else:
            warm, row = result["runs"]
            warm_issue = judge(warm, 1, 3, 1500)
        reason = judge(row, 2, args.seconds, rate, profile.lanes)
        if warm_issue:
            reason = "khởi động " + warm_issue
        result["issue"] = reason
        result["restSeconds"] = args.rest_seconds
        (out / f"{n}.json").write_text(json.dumps(result, indent=2, ensure_ascii=False) + "\n")
        f = row["fixedRate"]
        print(f'{f["businessPerSec"]:.2f}/s · p99 giao dịch {f["businessLatencyMs"]["p99"]} ms'
              f' · p99 lệnh {row["latencyMs"]["p99"]} ms · bỏ {f["capacityDrops"]} · lỡ {f["scheduleMisses"]}'
              f' · kiểm lại {row["ackedTx"]} · nhiệt cao nhất {result["peakC"]}°C · {reason or "đạt lượt thử"}',
              flush=True)
        return reason

    confirmed = search(run, args.attempts, args.ceiling, profiles)
    if not confirmed:
        raise SystemExit("Chưa lặp lại được ba lượt liên tiếp cùng cấu hình")
    if confirmed < args.ceiling:
        print(f"Chưa xác nhận được trần {args.ceiling}/s trong số lượt cho phép.")
    print(f"{mode} đạt ba lượt liên tiếp ở lịch {confirmed}/s. Chưa nghiệm thu L3.")


if __name__ == "__main__":
    signal.signal(signal.SIGTERM, signal.default_int_handler)
    try:
        main()
    except (RuntimeError, ValueError, KeyError) as error:
        raise SystemExit(f"Dừng thử nghiệm · {error}") from error
