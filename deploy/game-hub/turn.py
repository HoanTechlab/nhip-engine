#!/usr/bin/env python3
"""Cài quyền TURN cho dịch vụ phòng. Không đọc khóa từ tham số, không lưu dữ liệu cuộc gọi."""
from getpass import getpass
from http.client import HTTPSConnection, HTTPException
from pathlib import Path
import json
import os
import re
import subprocess
import sys
import tempfile
import time

ROOT = Path.home() / "apps/bzn-games/current"
STATE = Path(os.getenv("XDG_STATE_HOME", Path.home() / ".local/state")) / "bzn-games"
CONFIG = STATE / "cloudflare-turn"
ROOMS = "bzn-games@rooms.service"


def run(*args):
    return subprocess.check_output(args, text=True, timeout=35).strip()


def validate(key, token):
    if not re.fullmatch(r"[a-zA-Z0-9_-]{8,128}", key) or not re.fullmatch(r"[!-~]{16,2048}", token):
        return False
    http = HTTPSConnection("rtc.live.cloudflare.com", timeout=6)
    try:
        http.request("POST", f"/v1/turn/keys/{key}/credentials/generate-ice-servers",
                     '{"ttl":600}', {"Authorization": "Bearer " + token, "Content-Type": "application/json"})
        r = http.getresponse()
        if r.status not in (200, 201):
            return False
        servers = json.loads(r.read(16384))["iceServers"]
        return any(s.get("username") and s.get("credential") and
                   "turn:turn.cloudflare.com:3478?transport=udp" in s.get("urls", []) for s in servers)
    except (HTTPException, OSError, ValueError, TypeError, AttributeError, KeyError):
        return False
    finally:
        http.close()


def write_config(data):
    with tempfile.NamedTemporaryFile(dir=STATE, delete=False) as tmp:
        tmp.write(data)
        tmp.flush()
        os.fsync(tmp.fileno())
    os.replace(tmp.name, CONFIG)


def restart():
    run("ss", "-ltunpH")
    run("systemctl", "--user", "restart", ROOMS)
    for _ in range(30):
        invocation = run("systemctl", "--user", "show", ROOMS, "-p", "InvocationID", "--value")
        if invocation and "ROOM_NODE_READY" in run("journalctl", "--user", "--no-pager", "-o", "cat",
                                                 "_SYSTEMD_INVOCATION_ID=" + invocation, "-n", "20"):
            run("ss", "-ltunpH")
            return True
        time.sleep(0.5)
    return False


def main():
    os.umask(0o077)
    if sys.argv[1:] == ["--status"]:
        print("Đã cấu hình Cloudflare TURN." if CONFIG.exists() else "Chưa có khóa Cloudflare TURN.")
        return
    if sys.argv[1:] or not sys.stdin.isatty():
        raise SystemExit("Chạy bzn-game-turn tại terminal để nhập khóa riêng tư.")
    if any((STATE / name).exists() for name in ("turn-secret", "turn-urls")):
        raise SystemExit("Đang dùng máy TURN riêng. Hãy giữ một nhà cung cấp duy nhất.")
    if "BZN_VOICE_CLOUDFLARE_FILE" not in (ROOT / "service.sh").read_text():
        raise SystemExit("Bản máy chủ hiện tại chưa hỗ trợ Cloudflare TURN.")
    print("Dùng TURN Key ID và TURN Key API Token của Cloudflare Realtime. Lưu lượng có thể tính phí.")
    key = getpass("TURN Key ID (ẩn): ").strip()
    token = getpass("TURN Key API Token (ẩn): ").strip()
    if not validate(key, token):
        raise SystemExit("Không lấy được quyền tạm thời. Kiểm tra khóa và kết nối. Cấu hình cũ được giữ nguyên.")
    os.environ["BZN_STATE"] = str(STATE)
    occupied = run("docker", "compose", "-f", ROOT / "compose.yaml", "exec", "-T", "db",
                   "psql", "-XAt", "-U", "rooms", "-d", "rooms", "-c",
                   "SELECT count(*) FROM hosted_room WHERE active OR host_id IS NOT NULL")
    if occupied != "0":
        raise SystemExit("Đang có phòng sử dụng. Chạy lại lúc trống phòng để không gián đoạn ván.")
    previous = CONFIG.read_bytes() if CONFIG.exists() else None
    write_config((key + "\n" + token + "\n").encode())
    try:
        if restart():
            print("Đã cấp quyền TURN và khởi động dịch vụ phòng. Mở lại phòng rồi chọn Bật mic.")
            return
    except (subprocess.SubprocessError, KeyboardInterrupt, OSError):
        pass
    if previous is None:
        CONFIG.unlink()
    else:
        write_config(previous)
    if not restart():
        raise SystemExit("Đã trả lại cấu hình cũ. Kiểm tra dịch vụ phòng.")
    raise SystemExit("Không kích hoạt được TURN. Đã khôi phục dịch vụ.")


if __name__ == "__main__":
    main()
