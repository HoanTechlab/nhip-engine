"""Tạo bản thử cục bộ và kiểm tra với một dự án bên ngoài workspace."""
import argparse
import hashlib
import json
from pathlib import Path
import re
import shutil
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[2]
CLIENT = ROOT / "client/packages"
LOCAL = ROOT / "local"
EXAMPLE = ROOT / "tools/sdk/example"
# Biên dịch theo thứ tự phụ thuộc và chỉ cho phép các gói đã khai báo.
LIBRARIES = ("protocol", "state", "net", "voice", "social-room", "platform", "game-sdk", "ui-kit", "app-shell")


def run(*args, cwd=ROOT):
    subprocess.run(args, cwd=cwd, check=True)


def write_json(path, content):
    path.write_text(json.dumps(content, ensure_ascii=False, indent=2, sort_keys=True) + "\n")


def archive(src, name, dest):
    run("tar", "--sort=name", "--owner=0", "--group=0", "--numeric-owner",
        "--mtime=@0", "-czf", dest, "-C", src, name)


def compile_ts(project, typescript, entry):
    write_json(project / "tsconfig.json", {
        "compilerOptions": {
            "module": "NodeNext", "target": "es2023", "lib": ["es2023", "dom", "dom.iterable"],
            "types": [], "strict": True, "skipLibCheck": False, "verbatimModuleSyntax": True,
            "noUncheckedIndexedAccess": True, "exactOptionalPropertyTypes": True,
            "rootDir": str(Path(entry).parent), "outDir": "dist", "declaration": True,
        },
        "files": [entry],
    })
    run(typescript, "-p", "tsconfig.json", cwd=project)


def package_client(stage, output, version):
    packages = {}
    tsc = CLIENT / "net/node_modules/.bin/tsc"
    for lib in LIBRARIES:
        src = CLIENT / lib
        package = json.loads((src / "package.json").read_text())
        name = package["name"]
        work = stage / lib
        deps = work / "node_modules"
        deps.mkdir(parents=True)
        dependencies = {}
        for dep, spec in package.get("dependencies", {}).items():
            if spec == "workspace:*":
                dependency = stage / dep.split("/")[1] / "package"
                if dep not in packages:
                    raise ValueError(f"Chưa có gói {dep}")
                dependencies[dep] = version
            else:
                dependency = src / "node_modules" / dep
                if json.loads((dependency / "package.json").read_text())["version"] != spec:
                    raise ValueError(f"Sai phiên bản {dep}")
                dependencies[dep] = spec
            (deps / dep).parent.mkdir(exist_ok=True)
            (deps / dep).symlink_to(dependency.resolve(), target_is_directory=True)
        write_json(work / "package.json", {"type": "module"})
        shutil.copytree(src / "src", work / "src")
        compile_ts(work, tsc, "src/index.ts")
        dest = work / "package"
        dest.mkdir()
        (work / "dist").rename(dest / "dist")
        if lib == "voice":
            # Tệp chạy trong AudioWorklet phải được phục vụ cạnh mã của thư viện.
            shutil.copy(src / "src/capture.js", dest / "dist/capture.js")
        exports = {".": {"types": "./dist/index.d.ts", "import": "./dist/index.js"}}
        if lib == "social-room":
            shutil.copy(src / "src/chat.css", dest / "dist/chat.css")
            exports["./chat.css"] = "./dist/chat.css"
        write_json(dest / "package.json", {
            "name": name, "version": version, "type": "module", "dependencies": dependencies,
            "exports": exports,
        })
        filename = f"bzn-{lib}-{version}.tgz"
        packages[name] = {"file": filename, "dependencies": dependencies}
        archive(work, "package", output / filename)

    # Tạo tệp khóa từ các gói vừa dựng. Thư mục giải nén phải tự chọn đúng pnpm.
    consumer = stage / "consumer"
    consumer.mkdir()
    files = {name: "file:" + item["file"] for name, item in packages.items()}
    for item in packages.values():
        shutil.copy(output / item["file"], consumer)
    root_package = json.loads((ROOT / "package.json").read_text())
    write_json(consumer / "package.json", {
        "name": "bzn-consumer", "private": True, "type": "module", "dependencies": files,
        "packageManager": root_package["packageManager"], "engines": root_package["engines"],
    })
    (consumer / "pnpm-workspace.yaml").write_text(
        'packages: ["."]\nminimumReleaseAge: 10080\noverrides: ' + json.dumps(files) + "\n")
    run("pnpm", "install", "--offline", "--ignore-scripts", "--lockfile-only", "--no-frozen-lockfile", cwd=consumer)
    for filename in ("package.json", "pnpm-workspace.yaml", "pnpm-lock.yaml"):
        shutil.copy(consumer / filename, output)
    return packages


def verify_bundle(path, directory, api):
    # Kiểm chính tệp sẽ bàn giao, bên ngoài cây dự án và không cho cập nhật tệp khóa.
    with tempfile.TemporaryDirectory(prefix="nhip-sdk-") as scratch:
        run("tar", "-xzf", path, "-C", scratch)
        project = Path(scratch) / directory
        run("sha256sum", "-c", "SHA256SUMS", cwd=project)
        run("bash", "example/build.sh", api, "local", cwd=project)
        expected = json.loads((ROOT / "package.json").read_text())["packageManager"]
        actual = subprocess.check_output(["pnpm", "--version"], cwd=project, text=True).strip()
        if "pnpm@" + actual != expected:
            raise ValueError(f"Gói giải nén cần {expected}, đang chạy pnpm@{actual}")
        run("pnpm", "install", "--offline", "--frozen-lockfile", "--ignore-scripts", cwd=project)
        compile_ts(project, CLIENT / "net/node_modules/.bin/tsc", "example/client.mts")
        run("node", "dist/client.mjs", cwd=project)
        if ((project / "node_modules/@bzn/social-room/dist/chat.css").read_bytes()
                != (CLIENT / "social-room/src/chat.css").read_bytes()):
            raise ValueError("Thiếu hoặc sai giao diện trò chuyện")
        capture = project / "node_modules/@bzn/voice/dist/capture.js"
        if capture.read_bytes() != (CLIENT / "voice/src/capture.js").read_bytes():
            raise ValueError("Thiếu hoặc sai bộ thu âm trong gói cài")


def build(version):
    LOCAL.mkdir(exist_ok=True)
    run("pnpm", "--filter", "@bzn/protocol", "generate")
    run("./gradlew", "--offline", "--max-workers=3", ":server:engine:bzn-archetypes:jar",
        ":server:services:cell:installDist")
    with tempfile.TemporaryDirectory(prefix="sdk-", dir=LOCAL) as scratch:
        stage = Path(scratch)
        output = stage / f"bzn-{version}"
        output.mkdir()
        (output / "example").mkdir()
        for filename in ("SignalModule.java", "HighChoiceModule.java", "WordChainModule.java", "Probe.java", "client.mts", "build.sh"):
            shutil.copy(EXAMPLE / filename, output / "example")
        sample = CLIENT / "social-room/example"
        shutil.copy(sample / "word-chain.ts", output / "example/word-chain.mts")
        shutil.copy(sample / "word-chain.css", output / "example")
        shutil.copy(ROOT / "server/engine/bzn-social/src/main/java/bzn/social/SocialTurns.java", output / "example")
        shutil.copy(ROOT / "docs/ENGINE-SDK.md", output / "README.md")
        shutil.copy(ROOT / "docs/VOICE.md", output / "VOICE.md")
        api = output / f"bzn-archetypes-{version}.jar"
        shutil.copy(ROOT / "server/engine/bzn-archetypes/build/libs/bzn-archetypes.jar", api)
        runtime = ROOT / "server/services/cell/build/install/cell"
        archive(runtime.parent, runtime.name, output / f"cell-{version}.tgz")
        packages = package_client(stage, output, version)
        write_json(output / "manifest.json", {
            "version": version, "java": 25, "api": api.name, "apiDependencies": [],
            "serverLibraries": sorted(jar.name for jar in (runtime / "lib").glob("*.jar")),
            "client": packages, "protocol": {"min": 1, "max": 2},
        })
        checks = [f"{hashlib.sha256(p.read_bytes()).hexdigest()}  {p.relative_to(output)}\n"
                  for p in sorted(output.rglob("*")) if p.is_file()]
        (output / "SHA256SUMS").write_text("".join(checks))
        bundle = output.name + ".tar.gz"
        archive(stage, output.name, stage / bundle)
        verify_bundle(stage / bundle, output.name, api.name)
        (stage / bundle).replace(LOCAL / bundle)
        print("Đã kiểm tra", (LOCAL / bundle).relative_to(ROOT))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("version", nargs="?", default="0.1.0-dev.10")
    args = parser.parse_args()
    if not re.fullmatch(r"(0|[1-9]\d*)\.(0|[1-9]\d*)\.(0|[1-9]\d*)(-dev\.[1-9]\d*)?", args.version):
        parser.error("Cần phiên bản x.y.z hoặc x.y.z-dev.n")
    build(args.version)
