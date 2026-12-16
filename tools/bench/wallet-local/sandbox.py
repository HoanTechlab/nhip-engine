"""Một PostgreSQL và JDK cùng giới hạn CPU. Không kết nối tới dịch vụ ngoài vùng thử."""
import json
import os
import secrets
import shutil
import subprocess
import threading
import time
from dataclasses import asdict, dataclass
from pathlib import Path
from tempfile import TemporaryDirectory

ROOT = Path(__file__).resolve().parents[3]
LIB = ROOT / "server/services/wallet/build/drill/lib"
IMAGE = "postgres:18.7@sha256:64c8b0d31e4ab6ea665e8426ea406a94bf52de3c05b3a4a8bf713704eefa9328"
DB = "bzn_wallet_lab"
# 3 ms là chu kỳ cấp thời gian CPU. Hạn mức dùng chung cho máy phát, luồng ghi và PostgreSQL.
PERIOD, INIT = 3000, 1200
PREP = """
DO $$
BEGIN
    FOR i IN 1..8 LOOP
        PERFORM pg_create_restore_point('wallet-lab');
        PERFORM pg_switch_wal();
    END LOOP;
END $$;
CHECKPOINT;
"""


def command(*args, timeout=20, env=None):
    return subprocess.run(args, text=True, stdout=subprocess.PIPE, timeout=timeout,
                          check=True, env=env).stdout.strip()


class Guard:
    """Chỉ chạy trên máy đọc được nhiệt độ gói CPU và bộ đếm hạ xung do nhiệt."""

    def __init__(self):
        self.zones = [p / "temp" for p in Path("/sys/class/thermal").glob("thermal_zone*")
                      if (p / "type").read_text().strip() == "x86_pkg_temp"]
        self.counters = list(Path("/sys/devices/system/cpu").glob("cpu*/thermal_throttle/package_throttle_count"))
        if not self.zones or not self.counters:
            raise RuntimeError("Thiếu cảm biến nhiệt hoặc bộ đếm hạ xung. Không chạy tải")
        self.base = self.count()
        self.peak = 0
        self.start = time.monotonic()
        self.done = threading.Event()
        self.issue = None

    def count(self):
        return sum(int(p.read_text()) for p in self.counters)

    def temp(self):
        return max(int(p.read_text()) for p in self.zones) / 1000

    @staticmethod
    def cpu_seconds():
        fields = list(map(int, Path("/proc/stat").read_text().splitlines()[0].split()[1:8]))
        return (sum(fields) - fields[3] - fields[4]) / os.sysconf("SC_CLK_TCK")

    def cool(self):
        last = []
        previous = self.cpu_seconds()
        for _ in range(240):
            current = self.cpu_seconds()
            last = (last + [current - previous])[-12:] if 0 < self.temp() <= 62 else []
            previous = current
            if self.count() > self.base:
                raise RuntimeError("Phát hiện hạ xung trước khi chạy, chưa khởi động cơ sở dữ liệu")
            # Ba giây ổn định. Máy tám luồng chỉ được dùng nền tối đa 1,5 luồng trung bình.
            budget = min(1.5, len(os.sched_getaffinity(0)) / 5)
            if len(last) == 12 and sum(last) <= 3 * budget and max(last) < .5:
                return
            time.sleep(.25)
        raise RuntimeError("Máy đang bận hoặc CPU chưa nguội, dừng trước khi chạy")

    def watch(self, container):
        high = 0
        try:
            while not self.done.is_set():
                temp = self.temp()
                self.peak = max(self.peak, temp)
                high = high + 1 if temp >= 88 else 0
                if temp <= 0 or temp >= 92 or high >= 2 or self.count() > self.base:
                    elapsed = time.monotonic() - self.start
                    raise RuntimeError(f"Dừng vì nhiệt hoặc hạ xung, đỉnh {self.peak}°C sau {elapsed:.1f} giây")
                self.done.wait(.1)
        except Exception as exc:
            self.issue = exc
            subprocess.run(["docker", "kill", container], stdout=subprocess.DEVNULL, timeout=10)


def mount(src, dst, readonly=False):
    return ["--mount", f"type=bind,src={src},dst={dst}" + (",readonly" if readonly else "")]


@dataclass(frozen=True)
class Profile:
    batch: int
    linger_us: int
    lanes: int = 0  # 0 dành riêng cho JournalDrill, số dương gọi trực tiếp CellDrill.


def measure(local, wal, seconds, rate, profile, cpu_percent):
    if cpu_percent not in (60, 75):
        raise ValueError("Hạn mức CPU không hợp lệ")
    quota = PERIOD * cpu_percent // 100
    if os.getuid() == 0 or not (LIB / "wallet-drill.jar").is_file():
        raise RuntimeError("Cần tài khoản thường và tác vụ :server:services:wallet:drillDist")
    jdk = Path(os.environ["JAVA_HOME"]).resolve(strict=True)
    wal = wal.resolve(strict=True)
    if not wal.is_dir() or min(shutil.disk_usage(p).free for p in (wal, local)) < 3 * 1024 ** 3:
        raise RuntimeError("Cần thư mục tạm có ít nhất 3 GiB trống")
    guard = Guard()
    guard.cool()
    listeners = command("ss", "-ltnpH").splitlines()
    with TemporaryDirectory(dir=local) as data, TemporaryDirectory(dir=wal) as log:
        # Cả PostgreSQL và máy phát chia sẻ đúng một luồng CPU, không dành riêng CPU của máy.
        cpu = max(os.sched_getaffinity(0))
        name = "bzn-wallet-lab-" + secrets.token_hex(12)
        container = None
        thread = None
        try:
            container = command("docker", "run", "--pull=never", "--rm", "-d", "--name", name,
                                "--network=none", f"--cpuset-cpus={cpu}", f"--cpu-period={PERIOD}", f"--cpu-quota={INIT}", "--memory=2g",
                                "--user", f"{os.getuid()}:{os.getgid()}", "-e", "POSTGRES_PASSWORD",
                                "-e", f"POSTGRES_DB={DB}", "-e", "PGDATA=/probe-db/files",
                                "-e", "POSTGRES_INITDB_WALDIR=/probe-wal/files",
                                *mount(data, "/probe-db"), *mount(log, "/probe-wal"),
                                *mount(jdk, "/jdk", True), *mount(LIB, "/test-lib", True), IMAGE,
                                "-c", "listen_addresses=127.0.0.1", "-c", "fsync=on", "-c", "full_page_writes=on",
                                "-c", "synchronous_commit=on", "-c", "min_wal_size=256MB",
                                env=dict(os.environ, POSTGRES_PASSWORD=secrets.token_hex(24)))
            guard.start = time.monotonic()
            thread = threading.Thread(target=guard.watch, args=(container,), daemon=True)
            thread.start()
            result = run_trial(container, seconds, rate, profile, quota)
            result.update(hostListeners=len(listeners), separateWal=local.stat().st_dev != wal.stat().st_dev,
                          peakC=guard.peak, cpuThreads=1, cpuPeriod=PERIOD, cpuQuota=quota, profile=asdict(profile))
            return result
        finally:
            guard.done.set()
            if thread is not None:
                thread.join()
            # Dùng tên ngẫu nhiên để thu dọn cả khi bị ngắt lúc khởi tạo.
            cleanup(container or name)
            if guard.issue:
                raise guard.issue


def cleanup(target):
    # Docker có thể đang tự dọn sau khi bộ ngắt dừng kho, kiểm lại theo tên hoặc ID của chính lượt này.
    removed = subprocess.run(["docker", "rm", "-f", "-v", target], text=True, capture_output=True, timeout=20)
    if removed.returncode == 0:
        return
    for _ in range(20):
        names = command("docker", "ps", "-a", "--no-trunc", "--format", "{{.ID}} {{.Names}}")
        if not any(target in line.split() for line in names.splitlines()):
            return
        time.sleep(.15)
    raise RuntimeError("Chưa dọn được cơ sở dữ liệu thử")


def run_trial(container, seconds, rate, profile, quota):
    def execute(*argv, **kwargs):
        return command("docker", "exec", container, *argv, **kwargs)

    def sql(stmt):
        return execute("psql", "-XAtq", "-U", "postgres", "-d", DB, "-v", "ON_ERROR_STOP=1", "-c", stmt)

    if command("docker", "port", container):
        raise RuntimeError("Không cho phép công bố cổng")
    # Thăm dò trong chính vùng giới hạn CPU, tránh tạo một tiến trình Docker bên ngoài mỗi 250 ms.
    ready = execute("sh", "-ec", """
        for n in $(seq 1 100); do
            if pg_isready -q -h 127.0.0.1 -U postgres; then
                test "$(cat /proc/1/comm)" = postgres
                grep -qE '0100007F:1538 .* 0A ' /proc/net/tcp
                echo ready
                break
            fi
            sleep .25
        done
        """, timeout=35)
    if ready != "ready":
        raise RuntimeError("PostgreSQL chưa sẵn sàng trên cổng nội bộ")
    if sql("SELECT current_database()='bzn_wallet_lab'"
           " AND current_setting('port')='5432' AND current_setting('listen_addresses')='127.0.0.1'"
           " AND current_setting('fsync')='on' AND current_setting('synchronous_commit')='on'"
           " AND current_setting('full_page_writes')='on' AND NOT pg_is_in_recovery()") != "t":
        raise RuntimeError("Kết nối hoặc cấu hình ghi bền không đúng")
    java = ["/jdk/bin/java", "-XX:TieredStopAtLevel=1", "-XX:ActiveProcessorCount=1",
            "-XX:+UseZGC", "-XX:ConcGCThreads=1", "-Xms512m", "-Xmx768m", "-cp", "/test-lib/*"]
    if profile.lanes:
        # Chỉ lấy mật khẩu bên trong vùng thử. Không đọc URL của cụm đang vận hành.
        service = ["sh", "-c", 'export BZN_JDBC_URL="jdbc:postgresql://127.0.0.1:5432/'
                   'bzn_wallet_lab?user=postgres&password=$POSTGRES_PASSWORD"; exec "$@"',
                   "wallet", *java, "bzn.wallet.pg.CellDrill"]
        execute(*service, "setup", "--players", "5000", timeout=90)
    sql(PREP)
    command("docker", "update", f"--cpu-quota={quota}", container)
    limit = execute("cat", "/sys/fs/cgroup/cpu.max")
    if not execute("cat", "/sys/fs/cgroup/cpuset.cpus.effective").isdigit():
        raise RuntimeError("Vùng thử cần đúng một luồng CPU")
    if limit.split() != [str(quota), str(PERIOD)]:
        raise RuntimeError("Sai hạn mức CPU")
    before = usage(execute)
    if profile.lanes:
        output = execute(*service, "run", "--seconds", str(seconds), "--rate", str(rate),
                         "--mix", "balanced", "--max-inflight", "384", "--lanes", str(profile.lanes),
                         timeout=seconds + 120)
        prefix = "DRILL_RESULT "
    else:
        output = execute(*java, "bzn.wallet.pg.JournalDrill", str(seconds), str(rate),
                         str(profile.batch), str(profile.linger_us), timeout=seconds + 65)
        prefix = "LAB_RESULT "
    after = usage(execute)
    rows = [json.loads(line.removeprefix(prefix)) for line in output.splitlines() if line.startswith(prefix)]
    result = dict(runs=rows, cpuSeconds=round((after - before) / 1e6, 3),
                  memoryPeak=int(execute("cat", "/sys/fs/cgroup/memory.peak")))
    if not profile.lanes:
        result["journalBytes"] = int(sql("SELECT pg_total_relation_size('wallet_lab.batches')"))
    return result


def usage(execute):
    counters = dict(line.split() for line in execute("cat", "/sys/fs/cgroup/cpu.stat").splitlines())
    return int(counters["usage_usec"])
