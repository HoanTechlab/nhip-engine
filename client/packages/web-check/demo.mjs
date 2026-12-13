import { execFileSync } from "node:child_process";
import { runnerImport } from "vite";

// Chỉ chạy với dữ liệu mẫu, các cổng do hệ điều hành cấp trên loopback.
const { module: build } = await runnerImport("./browser/global-setup.ts");
await build.default();
const { module: support } = await runnerImport("./browser/support.ts");
execFileSync("ss", ["-ltnH"], { stdio: "inherit" });
const harness = await support.Harness.start("round");
let web;
try {
  web = await support.serveDist(harness);
  const url = `${web.origin}/lobby.html`;
  const response = await fetch(url);
  if (!response.ok) throw new Error("Không mở được sảnh mẫu");
  execFileSync("ss", ["-ltnpH", "sport", "=", `:${new URL(url).port}`], { stdio: "inherit" });
  console.log(`Sảnh thử với người chơi 21 tại ${url}   •   Dừng bằng Ctrl+C`);
  await new Promise((resolve) => {
    process.once("SIGINT", resolve);
    process.once("SIGTERM", resolve);
  });
} finally {
  web?.server.close();
  await harness.stop();
}
