#!/usr/bin/env python3
"""So sánh các cấu hình ví qua WebSocket, rồi kiểm tra theo lịch phát cố định."""
import argparse
import json
import math
import os
import subprocess
import tempfile
import time
from pathlib import Path

ROOT = Path(__file__).resolve().parents[3]
CLIENT = ROOT / "client/packages/net"


def require(ok, message):
    if not ok:
        raise ValueError(message)


def grade(row, plan):
    """Thiếu bằng chứng, sai tải hoặc sai tiền thì dừng cả vòng, không chọn lần đẹp nhất."""
    for key, value in plan.items():
        require(type(row[key]) is int and row[key] == value, f"Sai kịch bản ở {key}")
    rooms, players, turns = plan["rooms"], plan["players"], plan["turns"]
    total = players * turns
    t, a = row["traffic"], row["audit"]
    checks = (
        (row, dict(total=total, sent=total, duplicates=rooms, received=2 * players)),
        (t, dict(rooms=rooms, intents=total, resolved=total, broken=0, min=total // rooms,
                 max=total // rooms, submitted=total, finished=total, rejected=0, overloaded=0,
                 fallbacks=0, roomErrors=0)),
        (a, dict(actions=total, spins=total, unfinishedOrRefused=0, entries=4 * players + 3 * total,
                 players=1000 * players - 8 * total, held=0, pot=total, errors=0, backlog=0)),
    )
    for record, expected in checks:
        for key, value in expected.items():
            require(type(record[key]) is int and record[key] == value, f"Lệch số đếm {key}")
    require(a["unbalanced"] is False and a["online"] == a["batches"] > 0, "Không khớp sổ ví")
    require(0 < t["owners"] <= plan["nodes"] and 0 < t["pageQueries"] <= t["pageRequests"],
            "Thiếu bằng chứng chủ phòng hoặc trang sảnh")
    actual = total + 2 * players + rooms
    require(0 <= t["forwarded"] <= actual and t["accessRequests"] == actual + t["forwarded"]
            and 0 < t["accessQueries"] <= t["accessRequests"], "Thiếu lần kiểm quyền")
    if plan["nodes"] == 1:
        require(t["forwarded"] == 0, "Sai đường chuyển nút")
    elif rooms >= 16:
        require(t["forwarded"] > 0 and t["owners"] == 2, "Chưa chạy đủ hai nút")
    for name, n in [("spin", total), ("fromSchedule", total), ("dispatchLag", total),
                    ("lobby", rooms * math.ceil(turns / 6)), ("chat", rooms)]:
        part = row[name]
        values = [part[k] for k in ("p50", "p95", "p99", "max")]
        require(part["n"] == n and values == sorted(values) and values[0] >= 0
                and all(math.isfinite(x) for x in values) and (name == "dispatchLag" or values[2] > 0),
                f"Sai mẫu {name}")
    rate = plan["rate"]
    require(type(row["doneInWindow"]) is int and type(row["sentInWindow"]) is int
            and 0 <= row["doneInWindow"] <= row["sentInWindow"] <= total
            and (rate or row["doneInWindow"] == total), "Sai số lượt đúng hạn")
    duration = row["elapsedMs"]
    require(duration > 1 and 1000 * total / (duration + .5) - .01 <= row["perSecond"]
            <= 1000 * total / (duration - .5) + .01, "Sai thông lượng")
    if rate:
        require(duration + 1 >= (total - 1) * 1000 / rate, "Kết thúc trước lịch phát")
    require(row["fromSchedule"]["p99"] >= row["spin"]["p99"], "Bỏ mất thời gian chờ phát")


def passes(rows, p99_ms):
    return all(r["fromSchedule"]["p99"] <= p99_ms and
               r["doneInWindow"] * 100 >= r["total"] * 98 for r in rows)


def sweep(run, lanes, repeat, rates, p99_ms):
    # Đảo thứ tự ở lượt kế tiếp, xếp theo lần chậm nhất để không chọn một đỉnh ngắn.
    groups = {n: [] for n in lanes}
    for i in range(repeat):
        for n in (lanes if i % 2 == 0 else reversed(lanes)):
            groups[n].append(run(n, 0))
    def score(n):
        samples = groups[n]
        return (min(r["perSecond"] for r in samples),
                -max(r["fromSchedule"]["p99"] for r in samples), -n)
    ranking = sorted(lanes, key=score, reverse=True)
    best = ranking[0]
    summary = dict(lanes=best, repeat=repeat, floorPerSecond=score(best)[0],
                   worstP99=-score(best)[1], p99LimitMs=p99_ms, rates=[], passedRate=0, passedLanes=None)
    for rate in rates:
        # Cấu hình nhanh khi phát tối đa có thể gom quá lâu khi lệnh đến thưa.
        for n in ranking:
            rows = [run(n, rate) for _ in range(repeat)]
            ok = passes(rows, p99_ms)
            summary["rates"].append(dict(rate=rate, lanes=n, passed=ok,
                                         worstP99=max(r["fromSchedule"]["p99"] for r in rows),
                                         minInWindow=min(r["doneInWindow"] for r in rows)))
            if ok:
                summary.update(passedRate=rate, passedLanes=n)
                ranking = [n] + [other for other in ranking if other != n]
                break
        else:
            break
    return summary


def throttle_count():
    counts = Path("/sys/devices/system/cpu").glob("cpu*/thermal_throttle/package_throttle_count")
    values = [int(p.read_text()) for p in counts]
    return sum(values) if values else None


class ThermalThrottle(ValueError):
    """Không dùng mẫu khi bộ đếm nhiệt tăng."""


def measure(path, plan, *, client=CLIENT):
    # Không ghi địa chỉ, cổng hay biến môi trường vào báo cáo.
    subprocess.run(["ss", "-ltnH"], check=True, stdout=subprocess.DEVNULL)
    env = {**os.environ, **{"BZN_ENGINE_" + k.upper(): str(v) for k, v in plan.items()},
           "BZN_ENGINE_REPORT": str(path)}
    before = throttle_count()
    subprocess.run(["pnpm", "exec", "vitest", "run", "-c", "vitest.integration.config.ts",
                    "test-integration/multi-room.it.ts"], cwd=client, env=env, check=True)
    after = throttle_count()
    row = json.loads(path.read_text())
    grade(row, plan)
    if before != after:
        raise ThermalThrottle("Bộ xử lý hạ xung do nhiệt, loại cả lượt đo")
    return row


def series(text):
    if not text:
        return []
    values = list(map(int, text.split(",")))
    if len(set(values)) != len(values):
        raise argparse.ArgumentTypeError("Trùng cấu hình")
    return values


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--rooms", type=int, default=32)
    parser.add_argument("--players", type=int, default=128)
    parser.add_argument("--turns", type=int, default=12)
    parser.add_argument("--nodes", type=int, choices=(1, 2), default=2)
    parser.add_argument("--lanes", type=series, default=[1, 2, 4])
    parser.add_argument("--repeat", type=int, choices=range(1, 6), default=2)
    parser.add_argument("--rates", type=series, default=[], help="Các mức tăng dần, ví dụ 200,300,400")
    parser.add_argument("--p99-ms", type=int, default=250)
    args = parser.parse_args()
    if not (1 <= args.rooms <= 256 and max(3, 2 * args.rooms) <= args.players <= 1024
            and args.players % args.rooms == 0 and 2 <= args.turns <= 100 and args.p99_ms > 0):
        parser.error("Cần 3–1024 người chia đều, tối thiểu hai người mỗi phòng, 2–100 lượt và p99 dương")
    if not args.lanes or not all(1 <= n <= 8 for n in args.lanes):
        parser.error("Số làn ví phải từ 1 tới 8")
    if args.rates != sorted(args.rates) or any(r <= 0 or args.players * args.turns > 150 * r for r in args.rates):
        parser.error("Mức tải phải tăng dần, dương và mỗi lịch phát tối đa 150 giây")
    local = ROOT / "local"
    local.mkdir(exist_ok=True)
    out = Path(tempfile.mkdtemp(prefix="engine-loop-", dir=local))
    print("Kết quả ở", out.relative_to(ROOT), flush=True)
    count = 0

    def run(lanes, rate):
        nonlocal count
        if count:
            time.sleep(8)
        count += 1
        plan = dict(rooms=args.rooms, players=args.players, turns=args.turns,
                    nodes=args.nodes, lanes=lanes, rate=rate)
        print(f"Lượt {count}", plan, flush=True)
        row = measure(out / f"{count:03d}.json", plan)
        print(f'{row["perSecond"]} lượt/s, p99 từ lịch {row["fromSchedule"]["p99"]} ms, '
              f'đúng hạn {row["doneInWindow"]}/{row["total"]}', flush=True)
        return row

    summary = sweep(run, args.lanes, args.repeat, args.rates, args.p99_ms)
    (out / "summary.json").write_text(json.dumps(summary, indent=2) + "\n")
    print(json.dumps(summary))
    if args.rates and summary["passedRate"] < args.rates[-1]:
        raise SystemExit(2)


if __name__ == "__main__":
    main()
