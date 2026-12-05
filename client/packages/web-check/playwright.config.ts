import { defineConfig } from "@playwright/test";

// Chạy cùng một bộ test trên ba engine thật. Mỗi file test tự dựng harness Java (NATS thật + hai gateway thật), nên
// chỉ một worker và không chạy song song giữa các project.
export default defineConfig({
  testDir: "browser",
  testMatch: "*.spec.ts",
  globalSetup: "./browser/global-setup.ts",
  workers: 1,
  fullyParallel: false,
  retries: 0,
  timeout: 90_000,
  reporter: [["list"]],
  projects: [
    { name: "chromium", use: { browserName: "chromium" } },
    { name: "firefox", use: { browserName: "firefox" } },
    { name: "webkit", use: { browserName: "webkit" } },
  ],
});
