"""Lấy số đo chỉ đọc từ lab, xuất một ảnh chụp cho textfile collector."""

import argparse
from concurrent.futures import ThreadPoolExecutor
import json
import math
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import time


ROOT = Path(__file__).resolve().parents[3]
CELLS = ("a", "b")
GATEWAY_GAUGES = (
    "bzn_gateway_ready", "bzn_gateway_connections", "bzn_gateway_sessions",
    "bzn_gateway_processing_p99_seconds",
)
GATEWAY_COUNTERS = (
    "bzn_gateway_commands_total", "bzn_gateway_replies_total",
    "bzn_gateway_request_timeouts_total", "bzn_gateway_rate_limited_total",
    "bzn_gateway_resume_failed_total",
)
GATEWAY_METRICS = GATEWAY_GAUGES + GATEWAY_COUNTERS

ROOM_SQL = """
WITH live_nodes AS (
    SELECT node_id, cell FROM node_lease WHERE expires_at > statement_timestamp()
), room_owners AS (
    SELECT n.cell
    FROM room_head h
    JOIN room_placement p USING (room_id)
    LEFT JOIN live_nodes n ON n.node_id = h.owner_node AND n.cell = p.active_cell
)
SELECT cells.cell,
       (SELECT count(*) FROM live_nodes n WHERE n.cell = cells.cell),
       (SELECT count(*) FROM room_owners r WHERE r.cell = cells.cell)
FROM (VALUES ('a'), ('b')) cells(cell)
ORDER BY cells.cell;
SELECT count(*)
FROM room_head h JOIN room_placement p USING (room_id)
LEFT JOIN node_lease n ON n.node_id = h.owner_node AND n.cell = p.active_cell
                      AND n.expires_at > statement_timestamp()
WHERE n.node_id IS NULL;
SELECT count(*) FROM room_faulted;
SELECT count(*) FILTER (WHERE tick_hz=0),count(*) FILTER (WHERE tick_hz>0),
       greatest(0,extract(epoch FROM statement_timestamp())-(min(due_ms) FILTER (WHERE tick_hz=0))/1000.0),
       greatest(0,extract(epoch FROM statement_timestamp())-(min(due_ms) FILTER (WHERE tick_hz>0))/1000.0)
FROM hosted_match WHERE stage='PLAYING' AND due_ms IS NOT NULL;
"""

LEDGER_SQL = """
WITH holds AS (
    SELECT min(created_at) created_at, min(expires_at) expires_at FROM tx_registry WHERE state = 1
), pending AS (
    SELECT count(*) pending, min(created_at) created_at FROM outbox WHERE published_at IS NULL
)
SELECT (SELECT count(*) FROM partition_head h LEFT JOIN wallet_worker w
          ON w.node_id = h.owner_node AND w.expires_at > statement_timestamp()
        WHERE w.node_id IS NULL),
       pending.pending,
       greatest(0, extract(epoch FROM statement_timestamp() - pending.created_at)),
       greatest(0, extract(epoch FROM statement_timestamp() - holds.created_at)),
       greatest(0, extract(epoch FROM statement_timestamp() - holds.expires_at)),
       (SELECT count(*) FROM pg_stat_replication
        WHERE state = 'streaming' AND sync_state IN ('sync', 'quorum')),
       extract(epoch FROM bzn_wallet_partitions_covered_until() - statement_timestamp()) / 86400,
       bzn_wallet_partition_gaps()
FROM holds CROSS JOIN pending WHERE NOT pg_is_in_recovery();
"""


def command(*args):
    return subprocess.run(
        ["deploy/multi-cell/lab.sh", *args], cwd=ROOT, stdin=subprocess.DEVNULL,
        capture_output=True, text=True, check=True, timeout=5,
    ).stdout


def sql(database, query):
    return command("sql", database, "-qAt", "-c", "SET statement_timeout = '2500ms'; " + query).splitlines()


def room_samples():
    cell_a, cell_b, unowned, faulted, clocks = sql("journal", ROOM_SQL)
    samples = [("bzn_rooms_unowned", {}, int(unowned)), ("bzn_rooms_faulted", {}, int(faulted))]
    turns, live, overdue, delayed = clocks.split("|")
    for mode, active, lag in [("turn", turns, overdue), ("live", live, delayed)]:
        samples += [
            ("bzn_match_clocks", {"mode": mode}, int(active)),
            ("bzn_match_clock_lag_seconds", {"mode": mode}, float(lag)),
        ]
    for cell_row in (cell_a, cell_b):
        cell, nodes, owners = cell_row.split("|")
        samples += [
            ("bzn_room_nodes_live", {"cell": cell}, int(nodes)),
            ("bzn_rooms_owned", {"cell": cell}, int(owners)),
        ]
    return samples


def ledger_samples():
    row, = sql("ledger", LEDGER_SQL)
    names = (
        "bzn_wallet_partitions_unowned", "bzn_outbox_pending", "bzn_outbox_oldest_pending_seconds",
        "bzn_wallet_oldest_hold_seconds", "bzn_wallet_hold_overdue_seconds", "bzn_postgres_sync_streaming",
        "bzn_wallet_partition_runway_days", "bzn_wallet_partition_gaps",
    )
    return [(name, {}, float(value)) for name, value in zip(names, row.split("|"), strict=True)]


def dr_samples():
    mode, replay_ms = command("dr", "status").strip().split("|")
    modes = ("disabled", "open", "limited", "blocked")
    if mode not in modes:
        raise ValueError("Trạng thái DR lạ")
    samples = [("bzn_dr_admission", {"mode": state}, int(mode == state)) for state in modes]
    if replay_ms != "missing":
        samples.append(("bzn_dr_replay_age_seconds", {}, int(replay_ms) / 1000))
    return samples


def gateway_pods(cell):
    result = command("kube", cell, "get", "pods", "-l", "app=gateway",
                     "--field-selector=status.phase=Running", "--request-timeout=4s", "-o", "json")
    return [pod["metadata"]["name"] for pod in json.loads(result)["items"]]


def gateway_samples(cell, pod):
    raw = command("gateway-metrics", cell, "pod/" + pod)
    values = {}
    for line in raw.splitlines():
        name, _, value = line.partition(" ")
        if name in GATEWAY_METRICS:
            values[name] = float(value)
    if values.keys() != set(GATEWAY_METRICS) or not all(math.isfinite(v) for v in values.values()):
        raise ValueError("Gateway thiếu chỉ số")
    return [(name, {"cell": cell, "pod": pod}, value) for name, value in values.items()]


def sample(pool):
    samples = []
    errors = set()

    def result(future, source, **labels):
        status = {"source": source, **labels}
        try:
            value = future.result()
        except (OSError, subprocess.SubprocessError, ValueError, KeyError):
            errors.add(",".join(status.values()))
            samples.append(("bzn_lab_source_up", status, 0))
            return []
        samples.append(("bzn_lab_source_up", status, 1))
        return value

    pods = {cell: pool.submit(gateway_pods, cell) for cell in CELLS}
    regional = {
        "journal": pool.submit(room_samples),
        "ledger": pool.submit(ledger_samples),
        "dr": pool.submit(dr_samples),
    }
    gateways = {
        cell: {pod: pool.submit(gateway_samples, cell, pod)
               for pod in result(future, "kube", cell=cell)}
        for cell, future in pods.items()
    }
    for cell, cell_gateways in gateways.items():
        ready = 0
        for pod, future in cell_gateways.items():
            metrics = result(future, "gateway", cell=cell, pod=pod)
            ready += sum(value for name, _, value in metrics if name == "bzn_gateway_ready")
            samples.extend(metrics)
        samples.append(("bzn_lab_gateway_ready_count", {"cell": cell}, ready))
    for source, future in regional.items():
        samples.extend(result(future, source))
    samples.append(("bzn_lab_snapshot_unixtime_seconds", {}, time.time()))
    return samples, errors


def publish(target, samples):
    with tempfile.NamedTemporaryFile(dir=target.parent, delete=False, mode="w", encoding="ascii") as file:
        temporary = Path(file.name)
        try:
            for name in GATEWAY_COUNTERS:
                print(f"# TYPE {name} counter", file=file)
            for name, labels, value in samples:
                tag = ",".join(f'{key}={json.dumps(label)}' for key, label in labels.items())
                series = f"{name}{{{tag}}}" if tag else name
                print(f"{series} {value}", file=file)
            file.flush()
            temporary.chmod(0o644)
            os.replace(temporary, target)
        finally:
            temporary.unlink(missing_ok=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("target", type=Path)
    parser.add_argument("--once", action="store_true")
    args = parser.parse_args()
    previous = set()
    with ThreadPoolExecutor(max_workers=8) as pool:
        while True:
            start = time.monotonic()
            samples, errors = sample(pool)
            publish(args.target, samples)
            for source in sorted(errors - previous):
                print(f"Mất số đo từ {source}", file=sys.stderr, flush=True)
            for source in sorted(previous - errors):
                print(f"Đã có lại số đo từ {source}", flush=True)
            if args.once:
                return int(bool(errors))
            previous = errors
            time.sleep(max(0, 5 - (time.monotonic() - start)))


if __name__ == "__main__":
    raise SystemExit(main())
