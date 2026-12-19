#!/usr/bin/env python3
"""Chạy hoặc kiểm lại bài bền hai cổng. Chỉ công nhận khi đủ cửa sổ và đã đối soát."""
import argparse
import json
import math
import os
import subprocess
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[3]
CLIENT = ROOT / "client/packages/net"
PLAYERS, ROOMS, PERIOD = 128, 16, 16_000


def require(ok, message):
    if not ok:
        raise ValueError(message)


def exact(row, **fields):
    for key, expected in fields.items():
        actual = row.get(key)
        require(type(actual) is type(expected) and expected == actual, f"Sai {key} ở {row.get('kind', 'đối soát')}")


def value(row, key, minimum=0, integer=True):
    number = row.get(key)
    require(type(number) in ((int,) if integer else (int, float)) and math.isfinite(number)
            and number >= minimum, f"Sai giá trị {key}")
    return number


def timing(row, key, size):
    data = row[key]
    exact(data, n=size)
    points = [value(data, name, integer=False) for name in ("p50", "p99", "max")]
    require(points == sorted(points), f"Sai thứ tự phân vị {key}")
    return {name: data[name] for name in ("n", "p50", "p99", "max")}


def summarize(windows):
    return {
        "windows": len(windows),
        "lateWindows": sum(w["elapsedMs"] > (w["round"]+1)*PERIOD for w in windows),
        "worstWindowP99Ms": max(w["scheduled"]["p99"] for w in windows),
        "maxScheduledMs": max(w["scheduled"]["max"] for w in windows),
        "maxHostedMs": max(w["hostedMs"] for w in windows),
        "clientRssMiB": {k: fn(w["rssMiB"] for w in windows) for k, fn in (("min", min), ("max", max))},
    }


def check(rows, seconds=7200, progress=False, *, require_words=False):
    """Không suy diễn phân vị toàn phiên từ các phân vị từng cửa sổ."""
    require(rows and all(isinstance(row, dict) for row in rows), "Tệp rỗng hoặc sai cấu trúc")
    require(type(seconds) is int and 32 <= seconds <= 86400, "Thời lượng từ 32 đến 86400 giây")
    rounds = math.ceil(seconds*1000/PERIOD)
    exact(rows[0], kind="start", seconds=seconds, players=PLAYERS, rooms=ROOMS, rounds=rounds,
          rate=8, nodes=2, gateways=2)
    require(not any(row.get("kind") == "failed" for row in rows), "Bài bền đã báo lỗi")
    words = rows[0].get("wordChain", False)
    require(type(words) is bool and (words or not require_words), "Thiếu kịch bản Nối Từ")
    windows = []
    elapsed = 0
    for i, row in enumerate(rows[1:]):
        if row.get("kind") != "window":
            break
        require(i < rounds, "Thừa cửa sổ")
        total = (i+1)*PLAYERS
        exact(row, round=i, completed=total, duplicates=i+1, disconnects=0, roomMessages=total, hallMessages=total)
        elapsed = value(row, "elapsedMs", max(elapsed+1, (i+1)*PERIOD - PERIOD//PLAYERS - 3))
        value(row, "rssMiB", 1)
        value(row, "hostedMs")
        timing(row, "spin", PLAYERS)
        timing(row, "scheduled", PLAYERS)
        require(row["scheduled"]["max"]+3 >= row["spin"]["max"], "Sai thời gian theo lịch phát")
        if words:
            word = row.get("word")
            require(isinstance(word, dict), "Thiếu kết quả Nối Từ")
            exact(word, players=2 if i % 2 == 0 else 4, moves=7, frames=9, empty=True, members=0, seats=0, actions=7)
            require(value(word, "cleanupMs") <= value(word, "elapsedMs", 1), "Sai thời gian dọn phòng")
            value(word, "heapBytes", 1)
            value(word, "walletBacklog")
        else:
            require("word" not in row, "Không khai báo Nối Từ nhưng có kết quả")
        windows.append(row)

    count = len(windows)
    tail = rows[1+count:]
    if len(tail) >= 2 and tail[1].get("kind") == "totals":
        partial = tail[1]
        exact(partial, completed=count*PLAYERS, duplicates=count, disconnects=0)
        if len(tail) >= 3:
            require({k: v for k, v in tail[2].items() if k not in ("kind", "audit")}
                    == {k: v for k, v in partial.items() if k != "kind"}, "Lệch thống kê trước đối soát")
        tail = tail[:1]+tail[2:]
    require(len(tail) <= 3 and (not tail or count == rounds), "Dừng trước hạn hoặc thừa dữ liệu")
    total = count*PLAYERS
    report = {"status": "running", "seconds": seconds, "elapsedMs": elapsed, "completed": total,
              "requiredWindows": rounds, "disconnects": 0, "duplicates": count,
              "teamMatches": (count+1)//2, "rankedMatches": count//2,
              "roomMessages": total, "hallMessages": total}
    if windows:
        report.update(summarize(windows))
        # 30 cửa sổ tương đương 8 phút. Nhóm cuối có thể ngắn hơn.
        report["intervals"] = [summarize(windows[i:i+30]) for i in range(0, count, 30)]
    if words:
        stages = [w["word"] for w in windows]
        report["wordChain"] = dict(matches=count, twoPlayers=sum(w["players"] == 2 for w in stages),
                                   fourPlayers=sum(w["players"] == 4 for w in stages),
                                   moves=sum(w["moves"] for w in stages), frames=sum(w["frames"] for w in stages),
                                   maxMs=max((w["elapsedMs"] for w in stages), default=0),
                                   maxCleanupMs=max((w["cleanupMs"] for w in stages), default=0),
                                   maxWalletBacklog=max((w["walletBacklog"] for w in stages), default=0))
        if stages:
            heaps = [w["heapBytes"] for w in stages]
            report["wordChain"]["heapBytes"] = dict(first=heaps[0], last=heaps[-1], maximum=max(heaps))
    if tail:
        drain = tail[0]
        exact(drain, kind="draining", completed=total, disconnects=0)
        elapsed = value(drain, "elapsedMs", max(elapsed, seconds*1000))
        report.update(status="draining", elapsedMs=elapsed)
    if len(tail) >= 2:
        end = tail[1]
        exact(end, kind="audit", total=total, completed=total, duplicates=rounds, disconnects=0,
              elapsedMs=elapsed, refreshes=(rounds-1)//15, roomMessages=total, hallMessages=total)
        traffic, audit = end["traffic"], end["audit"]
        exact(traffic, rooms=ROOMS, owners=2, intents=total, resolved=total, broken=0, overloaded=0,
              submitted=total, finished=total, rejected=0, roomErrors=0, min=rounds*8, max=rounds*8)
        exact(audit, actions=total, spins=total, unfinishedOrRefused=0, entries=4*PLAYERS+3*total,
              pot=total, players=PLAYERS*100000 - 8*total, held=0, unbalanced=False, errors=0, backlog=0,
              online=value(audit, "batches", 1))
        report["ledger"] = {k: value(audit, k) for k in (
            "actions", "entries", "players", "pot", "held", "errors", "backlog", "bytes",
            "rows", "batches", "online", "drainMs", "replayMs")}
        report["traffic"] = {k: value(traffic, k) for k in (
            "intents", "resolved", "finished", "overloaded", "rejected", "roomErrors", "broken")}
        report.update(refreshes=end["refreshes"], spin=timing(end, "spin", total),
                      scheduled=timing(end, "scheduled", total), hosted=timing(end, "hosted", rounds),
                      lobby=timing(end, "lobby", rounds*ROOMS))
        for key in ("spin", "scheduled"):
            require(report[key]["max"] == max(w[key]["max"] for w in windows), f"Sai cực đại {key}")
        require(abs(report["hosted"]["max"]-report["maxHostedMs"]) <= 0.51, "Sai cực đại thời gian trận")
    if len(tail) == 3:
        exact(tail[2], kind="passed", elapsedMs=elapsed)
        report.update(status="passed", multiHour=seconds >= 7200)
    else:
        require(progress, "Thiếu cửa sổ, kết quả đối soát hoặc xác nhận kết thúc")
    return report


def run(seconds, words=False):
    target = ROOT / "local"
    target.mkdir(exist_ok=True)
    path = Path(tempfile.mkdtemp(dir=target, prefix="soak-")) / "windows.jsonl"
    print(path.relative_to(ROOT), flush=True)
    # BznContainers chọn cổng loopback trống tại thời điểm bind.
    subprocess.run(["ss", "-ltnH"], check=True, stdout=subprocess.DEVNULL)
    env = {**os.environ, "BZN_SOAK_SECONDS": str(seconds), "BZN_SOAK_REPORT": str(path)}
    env.pop("BZN_SOAK_WORD_JAR", None)
    if words:
        subprocess.run(["./gradlew", "--max-workers=2", ":server:engine:bzn-archetypes:jar"], cwd=ROOT, check=True)
        subprocess.run(["bash", "tools/sdk/example/build.sh",
                        "server/engine/bzn-archetypes/build/libs/bzn-archetypes.jar", str(path.parent)],
                       cwd=ROOT, check=True)
        env["BZN_SOAK_WORD_JAR"] = str(path.parent / "word-chain.jar")
    subprocess.run(["pnpm", "exec", "vitest", "run", "-c", "vitest.integration.config.ts",
                    "test-integration/engine-soak.it.ts", "--reporter=verbose", "--silent=false"],
                   cwd=CLIENT, env=env, check=True)
    return path


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--seconds", type=int, default=7200)
    parser.add_argument("--word-chain", action="store_true", help="Thêm và kiểm một ván Nối Từ mỗi cửa sổ")
    parser.add_argument("--check", type=Path, help="Đọc tệp đã có, không khởi động dịch vụ")
    parser.add_argument("--progress", action="store_true", help="Cho phép xem phiên đang chạy")
    parser.add_argument("--summary", type=Path, help="Ghi bản tóm tắt mới dưới local/")
    args = parser.parse_args()
    if not 32 <= args.seconds <= 86400 or (args.progress and not args.check):
        parser.error("Cần 32–86400 giây. --progress đi kèm --check")
    if args.summary and (not args.summary.resolve().is_relative_to((ROOT/"local").resolve()) or args.summary.exists()):
        parser.error("Chọn tệp mới trong local/")
    try:
        source = args.check or run(args.seconds, args.word_chain)
        rows = [json.loads(line) for line in source.read_text(encoding="utf-8").splitlines()]
        report = check(rows, args.seconds, args.progress, require_words=args.word_chain)
        if args.summary:
            with args.summary.open("x", encoding="utf-8") as out:
                json.dump(report, out, indent=2, allow_nan=False)
                out.write("\n")
        print(json.dumps({k: v for k, v in report.items() if k != "intervals"}, allow_nan=False))
    except (OSError, ValueError, KeyError, TypeError, AttributeError, OverflowError, subprocess.CalledProcessError) as ex:
        parser.error(str(ex))


if __name__ == "__main__":
    main()
