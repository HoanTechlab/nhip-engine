import { build, runnerImport } from "vite";

await build({ mode: "trial", build: { outDir: "dev/dist" }, logLevel: "warn" });
const { module: server } = await runnerImport("./dev/server.ts");
const trial = await server.serve();
console.log(`Gián điệp đã sẵn sàng tại ${trial.origin} · Dừng bằng Ctrl+C`);
try {
  await new Promise((resolve) => {
    process.once("SIGTERM", resolve);
    process.once("SIGINT", resolve);
  });
} finally {
  await trial.close();
}
