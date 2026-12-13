import { fileURLToPath } from "node:url";
import { build } from "vite";

// Đóng gói trang client bằng Vite (ES2020, như bundle sảnh) vào dist/page; test phục vụ thư mục này qua HTTP loopback.
export default async function globalSetup(): Promise<void> {
  const root = fileURLToPath(new URL("../page", import.meta.url));
  await build({
    root,
    configFile: false,
    logLevel: "warn",
    build: {
      outDir: fileURLToPath(new URL("../dist/page", import.meta.url)),
      rolldownOptions: { input: [`${root}/index.html`, `${root}/lobby.html`] },
      emptyOutDir: true,
      target: "es2020",
      minify: false,
    },
  });
}
