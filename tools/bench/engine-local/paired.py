#!/usr/bin/env python3
"""Đối chứng hai bản mã theo cặp, dùng cùng vòng đo nhiều phòng và đảo thứ tự sau mỗi cặp."""
import argparse
import json
import math
import subprocess
import tempfile
import time
from pathlib import Path
from statistics import median

from loop import ROOT, ThermalThrottle, measure, passes, require, throttle_count


def revision(root):
    def git(*args):
        return subprocess.check_output(["git", *args], cwd=root, text=True).strip()

    require(Path(git("rev-parse", "--show-toplevel")).resolve() == root, "Cần thư mục gốc kho mã")
    require(not git("status", "--porcelain"), "Cần bản mã sạch để đối chứng")
    return git("rev-parse", "HEAD")


def versions(roots):
    refs = {name: revision(root) for name, root in roots.items()}
    require(refs["before"] != refs["after"], "Hai bản mã đang trùng nhau")
    scenario = Path("client/packages/net/test-integration/multi-room.it.ts")
    require((roots["before"] / scenario).read_bytes() == (roots["after"] / scenario).read_bytes(),
            "Hai bản phải dùng cùng kịch bản nhiều phòng")
    return refs


def collect(run, pairs, rate, retries, cool):
    rows, discarded = [], []
    for mode in (0, rate):
        for index in range(1, pairs + 1):
            order = ["before", "after"] if index % 2 else ["after", "before"]
            for attempt in range(1, retries + 2):
                try:
                    data = {name: run(name, mode, index, attempt) for name in order}
                except ThermalThrottle:
                    discarded.append(dict(rate=mode, pair=index, attempt=attempt))
                    if attempt > retries:
                        raise
                    # Cả cặp không còn cùng điều kiện. Luôn đo lại cả hai bản.
                    cool()
                    continue
                rows.append(dict(rate=mode, pair=index, order=order, **data))
                break
    return rows, discarded


def summary(rows, rate):
    selected = [row for row in rows if row["rate"] == rate]
    require(len(selected) >= 3, "Thiếu cặp so sánh")

    def values(side):
        samples = [row[side] for row in selected]
        speeds = [s["perSecond"] for s in samples]
        delays = [s["fromSchedule"]["p99"] for s in samples]
        return dict(floor=min(speeds), medianPerSecond=median(speeds), medianP99Ms=median(delays),
                    worstP99Ms=max(delays), done=sum(s["doneInWindow"] for s in samples),
                    commands=sum(s["total"] for s in samples),
                    medianPageQueries=median(s["traffic"]["pageQueries"] for s in samples),
                    medianAccessQueries=median(s["traffic"]["accessQueries"] for s in samples),
                    passed=passes(samples, 250) if rate else None)

    def change(measurement):
        return [100 * (measurement(r["after"]) / measurement(r["before"]) - 1) for r in selected]

    speeds = change(lambda s: s["perSecond"])
    delays = change(lambda s: s["fromSchedule"]["p99"])
    return dict(rate=rate, pairs=len(selected), before=values("before"), after=values("after"),
                medianPairedSpeedChangePct=round(median(speeds), 2),
                medianPairedP99ChangePct=round(median(delays), 2),
                fasterPairs=sum(x > 0 for x in speeds), lowerP99Pairs=sum(x < 0 for x in delays))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("before", type=Path)
    parser.add_argument("after", type=Path)
    parser.add_argument("--pairs", type=int, choices=range(3, 9), default=4)
    parser.add_argument("--rate", type=int, default=60)
    parser.add_argument("--pause", type=int, default=15)
    parser.add_argument("--retry-hot", type=int, choices=range(4), default=1)
    args = parser.parse_args()
    plan = dict(rooms=8, players=32, turns=8, nodes=2, lanes=1)
    if args.rate < math.ceil(plan["players"] * plan["turns"] / 150) or args.pause < 8:
        parser.error("Lịch cần tối đa 150 giây, nghỉ ít nhất 8 giây giữa hai lượt")
    roots = {"before": args.before.resolve(), "after": args.after.resolve()}
    refs = versions(roots)
    require(throttle_count() is not None, "Không có bộ đếm nhiệt để kiểm chứng cặp đo")
    local = ROOT / "local"
    local.mkdir(exist_ok=True)
    out = Path(tempfile.mkdtemp(prefix="paired-", dir=local))
    print("Kết quả ở", out.relative_to(ROOT), flush=True)
    first = True

    def run(name, rate, index, attempt):
        nonlocal first
        if not first:
            time.sleep(args.pause)
        first = False
        require(revision(roots[name]) == refs[name], "Bản mã thay đổi trong lúc đo")
        path = out / f"{rate}-{index}-{attempt}-{name}.json"
        print("Đang đo", path.name, flush=True)
        row = measure(path, dict(plan, rate=rate), client=roots[name] / "client/packages/net")
        require(row["traffic"]["owners"] == 2 and row["traffic"]["forwarded"] > 0, "Chưa có đủ hai nút")
        print(row["perSecond"], "lệnh/s, p99", row["fromSchedule"]["p99"], "ms", flush=True)
        return row

    def cool():
        print("Loại cặp có hạ xung, chờ nguội rồi chạy lại", flush=True)
        time.sleep(30)

    rows, discarded = collect(run, args.pairs, args.rate, args.retry_hot, cool)
    require(versions(roots) == refs, "Bản mã thay đổi trước khi tổng kết")
    stats = [summary(rows, rate) for rate in (0, args.rate)]
    result = dict(revisions=refs, plan=plan, pauseSeconds=args.pause, discarded=discarded,
                  summary=stats, rows=rows)
    (out / "summary.json").write_text(json.dumps(result, ensure_ascii=False, indent=2, allow_nan=False) + "\n")
    print(json.dumps(stats))
    if not all(stats[1][side]["passed"] for side in roots):
        raise SystemExit(2)


if __name__ == "__main__":
    main()
