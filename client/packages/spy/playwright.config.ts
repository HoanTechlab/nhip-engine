import { defineConfig } from "@playwright/test";
export default defineConfig({
  testDir: "browser",
  workers: 1,
  timeout: 100_000,
  retries: 0,
  expect: { timeout: 12_000 },
  reporter: "list",
  projects: [
    {
      name: "chromium",
      use: {
        browserName: "chromium",
        launchOptions: { args: ["--use-fake-device-for-media-stream", "--use-fake-ui-for-media-stream"] },
      },
    },
    { name: "firefox", use: { browserName: "firefox" } },
    { name: "webkit", use: { browserName: "webkit" } },
  ],
});
