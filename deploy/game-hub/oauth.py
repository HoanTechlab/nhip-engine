#!/usr/bin/env python3
"""Cấu hình OAuth của sảnh tại máy chủ. Không nhận bí mật qua tham số dòng lệnh."""
import argparse
import getpass
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import tempfile
import time
import urllib.request

ORIGIN = "https://game.hoanit.io.vn"
STATE = Path(os.environ.get("XDG_STATE_HOME") or Path.home() / ".local/state") / "bzn-games"
UNIT = "bzn-games@identity"
PATTERNS = {
    "google": r"[a-z0-9-]{5,200}\.apps\.googleusercontent\.com",
    "facebook": r"[0-9]{5,32}",
}


def installed(name):
    return STATE / f"oauth-{name}.json"


def status():
    for name in PATTERNS:
        path = installed(name)
        state = "chưa có khóa"
        if path.is_file():
            state = "có tệp riêng" if path.stat().st_mode & 0o077 == 0 else "cần kiểm tra quyền đọc"
        print(f"{name} · {state} · {ORIGIN}/identity/oauth/{name}/callback")


def verify_owner():
    ports = subprocess.check_output(["ss", "-ltunpH"], text=True)
    pid = subprocess.check_output(["systemctl", "--user", "show", "-p", "MainPID", "--value", UNIT],
                                  text=True).strip()
    if not pid.isdigit() or pid == "0" or not any(
        "127.0.0.1" in row and ":3088 " in row and f"pid={pid}," in row for row in ports.splitlines()
    ):
        raise RuntimeError("Cổng 3088 chưa thuộc dịch vụ định danh đang chạy.")


def restart(expected):
    subprocess.run(["ss", "-ltunpH"], check=True, stdout=subprocess.DEVNULL)
    subprocess.run(["systemctl", "--user", "restart", UNIT], check=True)
    client = urllib.request.build_opener(urllib.request.ProxyHandler({}))
    for _ in range(40):
        try:
            base = "http://127.0.0.1:3088/identity"
            with client.open(base + "/health", timeout=2) as response:
                if not json.load(response).get("ready"):
                    time.sleep(0.5)
                    continue
            verify_owner()
            req = urllib.request.Request(base + "/account/providers", b"{}",
                                        headers={"Origin": ORIGIN, "Content-Type": "application/json"})
            with client.open(req, timeout=2) as response:
                if expected and expected not in json.load(response)["providers"]:
                    raise RuntimeError("Dịch vụ chưa nhận cấu hình.")
            return
        except OSError:
            time.sleep(0.5)
    raise RuntimeError("Dịch vụ chưa trả lời.")


def save(path, raw):
    fd, name = tempfile.mkstemp(dir=STATE, prefix=".oauth-")
    try:
        with os.fdopen(fd, "wb") as stream:
            os.fchmod(stream.fileno(), 0o600)
            stream.write(raw)
            stream.flush()
            os.fsync(stream.fileno())
        os.replace(name, path)
    finally:
        Path(name).unlink(missing_ok=True)


def configure(name):
    if not sys.stdin.isatty() or not STATE.is_dir() or STATE.is_symlink() or STATE.stat().st_uid != os.geteuid():
        raise RuntimeError("Chạy tương tác bằng tài khoản vận hành sảnh.")
    path = installed(name)
    if path.is_symlink():
        raise RuntimeError("Từ chối ghi qua liên kết.")
    before = path.read_bytes() if path.exists() else None
    client = input("Client ID hoặc App ID > ").strip()
    if not re.fullmatch(PATTERNS[name], client):
        raise RuntimeError("Mã ứng dụng chưa đúng định dạng.")
    if before and json.loads(before)["clientId"] != client:
        raise RuntimeError("Đổi ứng dụng cần đối chiếu các tài khoản đã liên kết trước.")
    secret = getpass.getpass("Client Secret hoặc App Secret (ẩn) > ").strip()
    if not re.fullmatch(r"[A-Za-z0-9._~-]{12,256}", secret):
        raise RuntimeError("Khóa chưa đúng định dạng.")
    verify_owner()
    save(path, json.dumps(dict(clientId=client, clientSecret=secret)).encode())
    try:
        restart(name)
    except Exception:
        if before is None:
            path.unlink(missing_ok=True)
        else:
            save(path, before)
        restart(None)
        raise RuntimeError("Cấu hình mới chưa dùng được. Đã hoàn tác.")
    print("Máy chủ đã nhận cấu hình. Hãy đăng nhập bằng tài khoản thử được nhà cung cấp cho phép.")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("provider", nargs="?", choices=tuple(PATTERNS))
    args = parser.parse_args()
    try:
        status()
        if args.provider:
            configure(args.provider)
    except RuntimeError as error:
        sys.exit(str(error))
    except (ValueError, OSError, KeyError, subprocess.SubprocessError, EOFError):
        sys.exit("Chưa hoàn tất cấu hình. Kiểm tra quyền tệp và trạng thái dịch vụ.")
