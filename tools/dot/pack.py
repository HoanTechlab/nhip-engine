#!/usr/bin/env python3
"""Tạo gói Dot chỉ từ các thành phần cần khi chạy, không đưa dữ liệu đang dùng vào gói."""
import hashlib
import shutil
import tempfile
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
HERE = ROOT / "tools/dot"
LOCAL = ROOT / "local"
NAME = "Nhip-Engine-Dot-r2"
LIB = ROOT / "server/services/cell/build/install/cell/lib"
WEB = ROOT / "client/packages/web-check/dist/page"


def assemble(app):
    runtime = app / "runtime"
    lib = runtime / "lib"
    assets = app / "web/assets"
    lib.mkdir(parents=True)
    assets.mkdir(parents=True)
    for name in ("DOT.md", "run.py"):
        shutil.copyfile(HERE / name, app / name)
    for name in ("pg", "java"):
        shutil.copytree(LOCAL / "dot-native" / name, runtime / name)
    for name in ("nats-server", "nats-LICENSE", "postgresql-COPYRIGHT"):
        shutil.copyfile(LOCAL / "dot-native" / name, runtime / name)
    for source in [*LIB.glob("*.jar"), LOCAL / "dot-demo.jar"]:
        shutil.copyfile(source, lib / source.name)
    for name in ("cell", "gateway", "wallet", "bzn-runtime"):
        if not (lib / (name + ".jar")).is_file():
            raise RuntimeError("Thiếu gói dịch vụ " + name)
    for name in ("index.html", "dot.css"):
        shutil.copyfile(HERE / name, app / "web" / name)
    lobby = (WEB / "lobby.html").read_text(encoding="utf8")
    for pattern in ("lobby-*.css", "lobby-*.js", "session-store-*.js"):
        source, = (WEB / "assets").glob(pattern)
        if "/assets/" + source.name not in lobby:
            raise RuntimeError("Thiếu tham chiếu " + source.name)
        shutil.copyfile(source, assets / source.name)
    (app / "web/lobby.html").write_text(lobby.replace(
        "</head>", '  <link rel="stylesheet" href="/dot.css">\n  </head>'), encoding="utf8")


def archive(app, path):
    executables = {"run.py", "runtime/pg/bin/postgres", "runtime/pg/bin/initdb",
                   "runtime/nats-server", "runtime/java/bin/java", "runtime/java/bin/keytool",
                   "runtime/java/lib/jspawnhelper"}
    files = sorted(f for f in app.rglob("*") if f.is_file())
    hashes = []
    home = str(Path.home()).encode()
    for file in files:
        data = file.read_bytes()
        name = file.relative_to(app).as_posix()
        if file.is_symlink() or str(ROOT).encode() in data or (len(home) > 1 and home + b"/" in data):
            raise ValueError("Còn liên kết hoặc đường dẫn máy dựng trong " + name)
        hashes.append(hashlib.sha256(data).hexdigest() + "  " + name + "\n")
    manifest = app / "SHA256SUMS"
    manifest.write_text("".join(hashes), encoding="utf8")
    with zipfile.ZipFile(path, "w") as z:
        for file in files + [manifest]:
            name = file.relative_to(app).as_posix()
            item = zipfile.ZipInfo(app.name + "/" + name)
            item.create_system = 3
            item.external_attr = (0o100755 if name in executables else 0o100644) << 16
            z.writestr(item, file.read_bytes(), compress_type=zipfile.ZIP_DEFLATED, compresslevel=7)
    with zipfile.ZipFile(path) as z:
        if z.testzip() is not None:
            raise RuntimeError("Không đọc đủ các tệp trong ZIP.")


def main():
    LOCAL.mkdir(exist_ok=True)
    with tempfile.TemporaryDirectory(dir=LOCAL) as d:
        app = Path(d) / "Nhip-Engine-Dot"
        path = Path(d) / (NAME + "-linux-x64.zip")
        assemble(app)
        archive(app, path)
        doc = LOCAL / (NAME + ".md")
        shutil.copyfile(app / "DOT.md", doc)
        dest = path.replace(LOCAL / path.name)
        for out in (dest, doc):
            print(hashlib.sha256(out.read_bytes()).hexdigest(), out.relative_to(ROOT), out.stat().st_size)


if __name__ == "__main__":
    main()
