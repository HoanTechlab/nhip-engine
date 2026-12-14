import { execFileSync } from "node:child_process";
import { runnerImport } from "vite";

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
