#!/usr/bin/env python3
"""Khởi động và kiểm thử Nhip Engine bằng dữ liệu tạm thời, chỉ trên máy cục bộ."""
import argparse
import contextlib
import hashlib
import http.server
import json
import os
import platform
import queue
import secrets
import select
import shutil
import signal
import socket
import subprocess
import sys
import tempfile
import threading
import time
import urllib.parse
from pathlib import Path

BASE = Path(__file__).resolve().parent
HOST = "127.0.0.1"


def inventory():
    """Đếm các cổng đang lắng nghe trước mỗi lần bind. Kernel sẽ cấp và kiểm lại cổng cụ thể."""
    if shutil.which("ss"):
        scan = subprocess.run(["ss", "-ltnH"], capture_output=True, timeout=5)
        if scan.returncode == 0:
            return len(scan.stdout.splitlines())
    return sum(1 for f in [Path("/proc/net/tcp"), Path("/proc/net/tcp6")] if f.exists()
               for line in f.read_text().splitlines()[1:] if line.split()[3] == "0A")


def free_port(port=0):
    inventory()
    with socket.socket() as sock:
        sock.bind((HOST, port))
        return sock.getsockname()[1]


def verify():
    manifest = BASE / "SHA256SUMS"
    if not manifest.is_file():
        raise RuntimeError("Cần giải nén đầy đủ gói ZIP trước khi chạy.")
    listed = set()
    for line in manifest.read_text(encoding="utf8").splitlines():
        expected, name = line.split("  ", 1)
        file = BASE / name
        if (file.resolve() != file or BASE not in file.parents or not file.is_file()
                or file.relative_to(BASE).as_posix() != name or name in listed):
            raise RuntimeError("Thiếu hoặc sai đường dẫn " + name)
        if hashlib.sha256(file.read_bytes()).hexdigest() != expected:
            raise RuntimeError("Sai mã băm " + name + ". Hãy giải nén lại.")
        listed.add(name)
    # Cả Java và máy chủ web đều đọc thư mục. Tránh nạp thêm tệp ngoài danh mục.
    actual = {p.relative_to(BASE).as_posix() for sub in ("runtime", "web")
              for p in (BASE / sub).rglob("*") if p.is_file() or p.is_symlink()}
    if not actual or listed != actual | {"run.py", "DOT.md"}:
        raise RuntimeError("Có tệp ngoài danh mục. Hãy giải nén vào thư mục trống.")
    print("SHA-256 khớp", len(listed), "tệp.", flush=True)


def host_check():
    print("Hệ điều hành", platform.system(), platform.machine(), "Python", platform.python_version(), flush=True)
    if sys.version_info < (3, 9) or sys.platform != "linux" or platform.machine().lower() not in ("x86_64", "amd64"):
        raise RuntimeError("Gói này cần Linux x86-64 và Python 3.9+. Xem DOT.md.")
    libc, ver = platform.libc_ver()
    if libc != "glibc" or tuple(map(int, ver.split(".")[:2])) < (2, 34):
        raise RuntimeError("Cần glibc 2.34 trở lên. Xem DOT.md.")
    if shutil.disk_usage(tempfile.gettempdir()).free < 512 * 1024 * 1024:
        raise RuntimeError("Cần ít nhất 512 MiB trống ở vùng tạm.")
    print("glibc", ver, "· Cổng TCP đang lắng nghe", inventory(), flush=True)
    free_port()


def child_environment(work):
    return {"LANG": "C", "LC_ALL": "C", "TZ": "UTC", "PATH": os.defpath, "HOME": str(work),
            "TMPDIR": str(work), "LD_LIBRARY_PATH": str(BASE / "runtime/pg/lib")}


def with_currency_display(env):
    # Chỉ chuyển biến nhãn công khai qua bước hạ quyền và tới máy chủ sảnh.
    if "BZN_CURRENCY_DISPLAY" not in os.environ:
        return env
    return {**env, "LC_ALL": "C.UTF-8", "BZN_CURRENCY_DISPLAY": os.environ["BZN_CURRENCY_DISPLAY"]}


def runtime_check(work):
    env = child_environment(work)
    for name, arg in [("pg/bin/initdb", "--version"), ("pg/bin/postgres", "--version"),
                      ("nats-server", "--version"), ("java/bin/java", "-version")]:
        exe = BASE / "runtime" / name
        if not os.access(exe, os.X_OK):
            exe.chmod(exe.stat().st_mode | 0o100)
        res = subprocess.run([str(exe), arg], env=env, cwd=work, capture_output=True, timeout=15)
        if res.returncode:
            raise RuntimeError("Không chạy được " + name + " " + (res.stdout + res.stderr).decode(errors="replace")[:240])
        print((res.stdout + res.stderr).decode().splitlines()[0], flush=True)


def log_tail(path, private):
    if not path.exists():
        return ""
    lines = path.read_text(errors="replace").splitlines()[-24:]
    result = "\n".join(line for line in lines if "TOKEN " not in line)
    for secret in private:
        result = result.replace(secret, "***")
    return result[-2400:]


class Demo:
    def __init__(self, work, stack):
        self.work, self.stack = work, stack
        self.env = child_environment(work)
        self.db_pass = secrets.token_hex(24)
        self.nats_pass = secrets.token_hex(24)
        self.children = []
        self.messages = queue.Queue()
        self.channel = threading.Lock()
        self.gateways = ()

    @staticmethod
    def shutdown(proc, name):
        if proc.poll() is not None:
            return
        try:
            if name == "engine":
                proc.stdin.close()
            else:
                proc.send_signal(signal.SIGINT if name == "postgres" else signal.SIGTERM)
            proc.wait(timeout=12)
        except (OSError, subprocess.TimeoutExpired):
            if proc.poll() is None:
                with contextlib.suppress(ProcessLookupError):
                    os.killpg(proc.pid, signal.SIGKILL)
                proc.wait(timeout=5)

    def launch(self, name, cmd):
        inventory()
        log = self.stack.enter_context((self.work / (name + ".log")).open("wb"))
        engine = name == "engine"
        env = with_currency_display(self.env) if engine else self.env
        proc = subprocess.Popen(list(map(str, cmd)), cwd=self.work, env=env,
                                stdin=subprocess.PIPE if engine else subprocess.DEVNULL,
                                stdout=subprocess.PIPE if engine else log, stderr=log, start_new_session=True)
        self.children.append(proc)
        self.stack.callback(self.shutdown, proc, name)
        if engine:
            def collect():
                for line in proc.stdout:
                    if line.startswith(b"BZN_DOT "):
                        self.messages.put(line[8:].decode("utf8").strip())
                    else:
                        log.write(line)
                        log.flush()
                self.messages.put(None)
            threading.Thread(target=collect, daemon=True).start()
        return proc

    def receive(self, timeout):
        try:
            value = self.messages.get(timeout=timeout)
        except queue.Empty:
            raise RuntimeError("Quá thời gian chờ engine.") from None
        if not value:
            raise RuntimeError("Engine đã ngừng trước khi sẵn sàng.")
        return value

    def request(self, command):
        with self.channel:
            self.engine.stdin.write((command + "\n").encode())
            self.engine.stdin.flush()
            return self.receive(5)

    def wait_service(self, proc, port, nats=False):
        for _ in range(250):
            if proc.poll() is not None:
                break
            try:
                with socket.create_connection((HOST, port), timeout=1) as conn:
                    if nats:
                        if not conn.recv(5).startswith(b"INFO "):
                            continue
                    else:
                        # Yêu cầu SSL chuẩn của PostgreSQL. Máy chủ thử chỉ dùng kết nối cục bộ.
                        conn.sendall(bytes.fromhex("0000000804d2162f"))
                        if conn.recv(1) not in (b"N", b"S"):
                            continue
                    if proc.poll() is None:
                        return
            except OSError:
                pass
            time.sleep(.08)
        raise RuntimeError("Không khởi động được dịch vụ " + ("NATS" if nats else "PostgreSQL"))

    def start(self, test):
        rt = BASE / "runtime"
        pg = rt / "pg/bin"
        data = self.work / "db"
        secret = self.work / "pw"
        secret.write_text(self.db_pass + "\n")
        try:
            with (self.work / "init.log").open("wb") as init:
                subprocess.run([str(pg / "initdb"), "-D", str(data), "--locale=C", "-E", "UTF8",
                                "-U", "dot", "--auth=scram-sha-256", "--pwfile", str(secret)],
                               env=self.env, cwd=self.work, timeout=90, check=True, stdout=init, stderr=init)
        finally:
            secret.unlink(missing_ok=True)
        dbport = free_port()
        proc = self.launch("postgres", [pg / "postgres", "-D", data, "-h", HOST, "-p", dbport, "-k", "",
                                         "-c", "fsync=on", "-c", "synchronous_commit=on", "-c", "shared_buffers=32MB"])
        self.wait_service(proc, dbport)
        mqport = free_port()
        conf = self.work / "nats.conf"
        conf.write_text('host: "127.0.0.1"\nport: ' + str(mqport) +
                        '\njetstream { store_dir: "jetstream" }\nauthorization { user: dot, password: "' +
                        self.nats_pass + '" }\n')
        broker = self.launch("nats", [rt / "nats-server", "-c", conf])
        self.wait_service(broker, mqport, True)
        self.engine = self.launch("engine", [rt / "java/bin/java", "-Xmx512m", "-XX:ActiveProcessorCount=4",
            "-Djava.net.preferIPv4Stack=true", "-Djava.io.tmpdir=" + str(self.work),
            "--enable-native-access=ALL-UNNAMED", "-cp", rt / "lib/*", "bzn.gateway.dev.DotMain",
            mqport, dbport, "test" if test else "demo"])
        self.engine.stdin.write((self.nats_pass + "\n" + self.db_pass + "\n").encode())
        self.engine.stdin.flush()
        line = self.receive(120)
        if test:
            if not line.startswith("PASS ") or self.engine.wait(timeout=30):
                raise RuntimeError("Giao dịch thử thất bại.")
            print(line, flush=True)
            return
        if not line.startswith("READY "):
            raise RuntimeError("Sai tín hiệu sẵn sàng.")
        self.gateways = tuple(map(int, line.split()[1:]))
        if not self.healthy():
            raise RuntimeError("Không đủ hai cổng trò chơi.")

    def healthy(self):
        return len(self.gateways) == 2 and all(p.poll() is None for p in self.children) and self.request("HEALTH") == "OK"


class Site(http.server.BaseHTTPRequestHandler):
    server_version = "NhipEngineDemo"
    protocol_version = "HTTP/1.1"
    timeout = 15

    def log_message(self, *args):
        pass

    def send_content(self, data, mime="text/plain; charset=utf-8", status=200):
        body = data if isinstance(data, bytes) else data.encode("utf8")
        self.send_response(status)
        for name, value in [("Content-Type", mime), ("Cache-Control", "no-store"),
                            ("X-Content-Type-Options", "nosniff"), ("Referrer-Policy", "no-referrer"),
                            ("Content-Length", str(len(body)))]:
            self.send_header(name, value)
        self.end_headers()
        self.wfile.write(body)

    def address(self, require_origin=False):
        host = self.headers.get("Host", "")
        origin = self.headers.get("Origin")
        hosts = self.server.hosts
        if host not in hosts or (require_origin and origin not in self.server.origins):
            self.send_content("Từ chối nguồn yêu cầu.", status=403)
            return None
        if require_origin and origin != self.server.external and urllib.parse.urlsplit(origin).netloc != host:
            self.send_content("Sai nguồn.", status=403)
            return None
        return origin or host

    def do_GET(self):
        path = urllib.parse.urlsplit(self.path).path
        if not self.address(path in ("/ws/a", "/ws/b")):
            return
        if path == "/health":
            try:
                ok = self.server.demo.healthy()
            except Exception:
                ok = False
            self.send_content(json.dumps({"ready": ok, "demo": True}), "application/json", 200 if ok else 503)
        elif path in ("/ws/a", "/ws/b"):
            self.tunnel(path)
        elif path in self.server.files:
            data, mime = self.server.files[path]
            self.send_content(data, mime)
        else:
            self.send_content("Không có trang này.", status=404)

    def do_POST(self):
        origin = self.address(True)
        if not origin:
            return
        self.close_connection = True
        if self.path not in ("/demo-session/21", "/demo-session/22"):
            self.send_content("Không có phiên này.", status=404)
            return
        try:
            token = self.server.demo.request(self.path[-2:])
            if not token.startswith("TOKEN "):
                raise RuntimeError("Chưa có vé vào sảnh.")
            base = origin.replace("https://", "wss://").replace("http://", "ws://")
            urls = [base + "/ws/a", base + "/ws/b"]
            if self.path.endswith("22"):
                urls.reverse()
            self.send_content(json.dumps({"token": token[6:], "urls": urls, "runId": self.server.run_id}),
                              "application/json")
        except (RuntimeError, OSError):
            self.send_content("Engine chưa sẵn sàng.", status=503)

    def tunnel(self, path):
        self.close_connection = True
        key = self.headers.get("Sec-WebSocket-Key", "")
        if (self.headers.get("Upgrade", "").lower() != "websocket"
                or len(key) != 24 or not all(c.isalnum() or c in "+/=" for c in key)):
            self.send_content("Cần WebSocket.", status=400)
            return
        port = self.server.demo.gateways[int(path == "/ws/b")]
        try:
            with socket.create_connection((HOST, port), timeout=8) as gateway:
                gateway.sendall(("GET /ws HTTP/1.1\r\nHost: 127.0.0.1:" + str(port) +
                                 "\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Version: 13"
                                 "\r\nSec-WebSocket-Key: " + key + "\r\n\r\n").encode("ascii"))
                while True:
                    ready, _, _ = select.select([self.connection, gateway], [], [], 30)
                    if not ready:
                        return
                    for src in ready:
                        block = src.recv(65536)
                        if not block:
                            return
                        (gateway if src is self.connection else self.connection).sendall(block)
        except OSError:
            return


def serve(demo, opts, work):
    inventory()
    with http.server.ThreadingHTTPServer((HOST, opts.port), Site) as site:
        port = site.server_port
        local = "http://127.0.0.1:" + str(port)
        site.demo = demo
        site.run_id = secrets.token_hex(12)
        site.external = opts.origin
        site.origins = {local, "http://localhost:" + str(port)}
        if opts.origin:
            site.origins.add(opts.origin)
        site.hosts = {urllib.parse.urlsplit(o).netloc for o in site.origins}
        site.files = {}
        web = BASE / "web"
        for p in web.rglob("*"):
            if p.is_file() and p.suffix in (".css", ".html", ".js"):
                mime = {".css": "text/css", ".html": "text/html", ".js": "text/javascript"}[p.suffix]
                site.files["/" + p.relative_to(web).as_posix()] = (p.read_bytes(), mime + "; charset=utf-8")
        site.files["/"] = site.files["/index.html"]
        site.files["/p/21"] = site.files["/p/22"] = site.files.pop("/lobby.html")
        site.timeout = .5
        print("SẢNH SẴN SÀNG", local + "/", flush=True)
        print("Kiểm tra", local + "/health", flush=True)
        if opts.origin:
            print("Địa chỉ xem trước riêng cần được Dot chuyển tiếp", opts.origin + "/", flush=True)
        print("Dùng Ctrl+C để dừng. Dữ liệu thử sẽ được dọn.", flush=True)
        while all(child.poll() is None for child in demo.children):
            site.handle_request()
        raise RuntimeError("Một dịch vụ thử đã dừng.")


def main():
    parser = argparse.ArgumentParser(description="Nhip Engine · môi trường thử cục bộ")
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--check", action="store_true", help="kiểm nền tảng, mã băm và phiên bản")
    mode.add_argument("--self-test", action="store_true", help="chơi bằng hai WebSocket rồi kiểm sổ và dừng")
    parser.add_argument("--port", type=int, default=0, help="cổng web trống trên 127.0.0.1, mặc định tự chọn")
    parser.add_argument("--origin", default="", help="nguồn HTTPS chính xác của bản xem trước riêng có WebSocket")
    opts = parser.parse_args()
    os.umask(0o077)
    if not (0 <= opts.port < 65536):
        raise RuntimeError("Cổng không hợp lệ.")
    if opts.origin:
        u = urllib.parse.urlsplit(opts.origin)
        if u.scheme != "https" or not u.hostname or opts.origin != "https://" + u.netloc or u.username is not None:
            raise RuntimeError("Cần nguồn HTTPS riêng, chỉ gồm giao thức và tên miền, không có dấu / cuối.")
    verify()
    host_check()
    if os.geteuid() == 0:
        return unprivileged()
    if opts.port:
        try:
            free_port(opts.port)
        except OSError as error:
            raise RuntimeError(f"Không thể dùng cổng {opts.port}. Bỏ --port để tự chọn cổng trống.") from error
    with tempfile.TemporaryDirectory(prefix="bzn-") as folder:
        work = Path(folder)
        runtime_check(work)
        if opts.check:
            print("CHECK OK", flush=True)
            return
        with contextlib.ExitStack() as stack:
            demo = Demo(work, stack)
            try:
                demo.start(opts.self_test)
                if not opts.self_test:
                    serve(demo, opts, work)
            except Exception:
                for name in ("init", "postgres", "nats", "engine"):
                    print(log_tail(work / (name + ".log"), [demo.db_pass, demo.nats_pass]), file=sys.stderr)
                raise


def unprivileged():
    # initdb không chạy với uid 0. Chỉ sao chép tệp trong danh mục sang thư mục riêng của phiên thử.
    import pwd
    user = pwd.getpwnam("nobody")
    if not user.pw_uid:
        raise RuntimeError("Cần tài khoản không có quyền quản trị.")
    with tempfile.TemporaryDirectory(prefix="bzn-user-") as d:
        folder = Path(d)
        names = [line.split("  ", 1)[1] for line in (BASE / "SHA256SUMS").read_text().splitlines()]
        for name in names + ["SHA256SUMS"]:
            target = folder / name
            target.parent.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(BASE / name, target)
            target.chmod(0o644)
        for path in folder.rglob("*"):
            if path.is_dir():
                path.chmod(0o755)
        for name in ("java/bin/java", "pg/bin/postgres", "pg/bin/initdb", "nats-server"):
            (folder / "runtime" / name).chmod(0o755)
        folder.chmod(0o751)
        cmd = [sys.executable, "-I", "-B", str(folder / "run.py"), *sys.argv[1:]]
        env = with_currency_display({"LANG": "C.UTF-8", "PATH": os.defpath})
        child = subprocess.Popen(cmd, cwd=folder, user=user.pw_uid, group=user.pw_gid, extra_groups=[],
                                 env=env, start_new_session=True)
        try:
            return child.wait()
        finally:
            if child.poll() is None:
                child.terminate()
                child.wait(timeout=50)


def stop(*_):
    raise KeyboardInterrupt


if __name__ == "__main__":
    signal.signal(signal.SIGTERM, stop)
    try:
        sys.exit(main() or 0)
    except KeyboardInterrupt:
        print("Đã dừng sảnh thử.")
    except Exception as exc:
        print("Không chạy được:", exc, file=sys.stderr)
        sys.exit(1)
