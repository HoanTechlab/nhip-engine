import { execFileSync, spawnSync } from "node:child_process";
import { existsSync, readdirSync } from "node:fs";
import { homedir } from "node:os";
import { join } from "node:path";
import { runnerImport } from "vite";

// Không thay đổi cấu hình máy. Chỉ dùng JDK do Gradle cài nếu phiên hiện tại chưa có Java.
if (!process.env.JAVA_HOME && spawnSync("java", ["-version"], { stdio: "ignore" }).error?.code === "ENOENT") {
  const cache = join(process.env.GRADLE_USER_HOME || join(homedir(), ".gradle"), "jdks");
  const installed = existsSync(cache) ? readdirSync(cache, { withFileTypes: true }) : [];
  const jdk = installed
    .filter((entry) => entry.isDirectory() && entry.name.startsWith("eclipse_adoptium-25-"))
    .map((entry) => join(cache, entry.name))
    .sort()
    .reverse()
    .find((dir) => existsSync(join(dir, "bin", "java")) && existsSync(join(dir, "bin", "javac")));
  if (!jdk) throw new Error("Cần cài JDK 25 và đặt JAVA_HOME trước khi mở sảnh thử.");
  process.env.JAVA_HOME = jdk;
}

// Chỉ chạy với dữ liệu mẫu, các cổng do hệ điều hành cấp trên loopback.
const { module: build } = await runnerImport("./browser/global-setup.ts");
await build.default();
const { module: support } = await runnerImport("./browser/support.ts");
execFileSync("ss", ["-ltnH"], { stdio: "inherit" });
const harness = await support.Harness.start("round");
const sites = [];
try {
  for (const player of [21, 22]) {
    execFileSync("ss", ["-ltnH"], { stdio: "pipe" });
    const web = await support.serveDist(harness, player);
    sites.push(web);
    const url = `${web.origin}/lobby.html`;
    const response = await fetch(url);
    if (!response.ok) throw new Error("Không mở được sảnh mẫu");
    execFileSync("ss", ["-ltnpH", "sport", "=", `:${new URL(url).port}`], { stdio: "inherit" });
    console.log(`Sảnh thử với người chơi ${player} tại ${url}`);
  }
  console.log("Dùng mỗi địa chỉ cho một người. Dừng bằng Ctrl+C.");
  await new Promise((resolve) => {
    process.once("SIGINT", resolve);
    process.once("SIGTERM", resolve);
  });
} finally {
  for (const site of sites) site.server.close();
  await harness.stop();
}
