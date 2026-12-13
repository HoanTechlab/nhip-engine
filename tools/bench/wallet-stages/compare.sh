#!/usr/bin/env bash
# Đối chứng cục bộ. Mỗi lượt một PostgreSQL độc lập, cổng ngẫu nhiên trên loopback.
set -euo pipefail
cd "$(dirname "$0")/../../.."
dir="local/wallet-stages-$(date +%Y%m%d-%H%M%S)"
mkdir -p "$dir"
for pair in 1 2 3; do
  modes=(off on)
  if [[ "$pair" == 2 ]]; then modes=(on off); fi
  for mode in "${modes[@]}"; do
    sample=0
    if [[ "$mode" == on ]]; then sample=${SAMPLE_EVERY:-1}; fi
    ss -lnt >"$dir/$pair-$mode.ports"
    ./gradlew :server:services:wallet:loadTest --max-workers=2 \
      -Pload.players=1000 -Pload.lanes=4 -Pload.pgCpus=2 -Pload.crash=false \
      -Pload.rate="${RATE:-500}" -Pload.seconds="${SECONDS_PER_RUN:-10}" -Pload.measureEvery="$sample" \
      >"$dir/$pair-$mode.log" 2>&1 || { tail -50 "$dir/$pair-$mode.log"; exit 1; }
    cp server/services/wallet/build/reports/wallet-load/result.txt "$dir/$pair-$mode.txt"
    echo "$dir/$pair-$mode"
    grep -E 'ổn định|vi phạm' "$dir/$pair-$mode.txt"
  done
done
python3 - "$dir" <<'PY'
import pathlib, re, statistics, sys
root = pathlib.Path(sys.argv[1])
ratios = []
counts = set()
for pair in range(1, 4):
    rates = []
    for mode in ("off", "on"):
        report = (root / f"{pair}-{mode}.txt").read_text()
        ops, rate = map(int, re.search(r"toàn bộ +ops=(\d+) +(\d+) ops/s", report).groups())
        counts.add(ops)
        if f"submitted={ops} finished={ops}" not in report or "vi phạm: []; lệch mô hình: []" not in report:
            sys.exit("Chưa đối soát đủ các lệnh")
        rates.append(rate)
    ratios.append(rates[1] / rates[0])
if len(counts) != 1:
    sys.exit("Các lượt khác số lệnh")
loss = (1 - statistics.median(ratios)) * 100
print(f"Mức giảm thông lượng trung vị {loss:.2f}%")
if loss > 5:
    sys.exit("Cần giảm tần suất lấy mẫu và đo lại")
PY
