#!/usr/bin/env python3
"""Tăng số phòng chạy mô phỏng. Giữ cả lần trượt, chỉ tăng mức nếu tất cả lần lặp cùng đạt."""
import argparse
import json
import math
import os
import subprocess
import tempfile
from pathlib import Path

from loop import CLIENT, ROOT, require, series, throttle_count


def grade(row, rooms, seconds, hz):
    count = rooms * 2 * seconds * hz
    expected = dict(rooms=rooms, players=rooms * 2, seconds=seconds, hz=hz, count=count, sent=count,
                    errors=0, late=0, mismatches=0)
    for name, n in expected.items():
        require(type(row[name]) is int and row[name] == n, f"Sai số đếm {name}")
    for name in ["applied", "coalesced", "atEnd"]:
        require(type(row[name]) is int and 0 <= row[name] <= count, f"Sai mẫu {name}")
    require(row["applied"] + row["coalesced"] == count and row["applied"] * 100 >= count * 99,
            "Thiếu phản hồi hoặc gộp quá 1%")
    require(row["failures"] == {}, "Có lỗi ở máy khách")
    for name in ["tickMin", "framesMin", "p50", "p95", "p99", "max"]:
        require(type(row[name]) in (int, float) and math.isfinite(row[name]), f"Thiếu số đo {name}")
    require(row["tickMin"] >= 58 and row["framesMin"] >= 50, "Không theo kịp nhịp")
    require(0 < row["p50"] <= row["p95"] <= row["p99"] <= row["max"] and row["p99"] < 50,
            "Sai phân vị hoặc vượt 50 ms")
    require(row["thermalEvents"] == 0 and type(row["thermalEvents"]) is int, "Thiếu số đo nhiệt hoặc có hạ xung")


def measure(rooms, seconds, hz):
    subprocess.run(["ss", "-ltnH"], check=True, stdout=subprocess.DEVNULL)
    before = throttle_count()
    env = dict(os.environ, BZN_LIVE_ROOMS=str(rooms), BZN_LIVE_SECONDS=str(seconds), BZN_LIVE_INPUT_HZ=str(hz))
    result = subprocess.run(["pnpm", "exec", "vitest", "run", "-c", "vitest.integration.config.ts",
                             "test-integration/live-load.it.ts", "--reporter", "verbose"],
                            cwd=CLIENT, env=env, capture_output=True, text=True)
    after = throttle_count()
    reports = [line.split("LIVE_LOAD ", 1)[1] for line in result.stdout.splitlines() if "LIVE_LOAD {" in line]
    require(len(reports) == 1, "Thiếu kết quả. Chạy riêng bài live-load để chẩn đoán")
    row = json.loads(reports[0])
    row["thermalEvents"] = None if before is None or after is None else after - before
    row["testExit"] = result.returncode
    return row


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--rooms", type=series, default=[2, 4, 8])
    parser.add_argument("--seconds", type=int, default=30)
    parser.add_argument("--hz", type=int, default=20)
    parser.add_argument("--repeat", type=int, default=2)
    args = parser.parse_args()
    if (not args.rooms or args.rooms != sorted(args.rooms) or min(args.rooms) < 1 or max(args.rooms) > 64
            or not 5 <= args.seconds <= 600 or not 1 <= args.hz <= 60 or not 1 <= args.repeat <= 5):
        parser.error("Chọn 1–64 phòng theo mức tăng, 5–600 giây, 1–60 mẫu mỗi giây và 1–5 lần lặp")
    root = ROOT / "local"
    root.mkdir(exist_ok=True)
    output = Path(tempfile.mkdtemp(prefix="live-", dir=root))
    print(output.relative_to(ROOT), flush=True)
    for rooms in args.rooms:
        for index in range(1, args.repeat + 1):
            print(f"Đo {rooms} phòng, lần {index}, {args.seconds} giây", flush=True)
            row = measure(rooms, args.seconds, args.hz)
            (output / f"{rooms}-{index}.json").write_text(json.dumps(row, allow_nan=False) + "\n")
            print(json.dumps(row), flush=True)
            try:
                grade(row, rooms, args.seconds, args.hz)
                require(row["testExit"] == 0, "Bộ thử thoát lỗi")
            except (ValueError, KeyError) as error:
                print(f"Trượt ở {rooms} phòng · {error}")
                return 2
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
