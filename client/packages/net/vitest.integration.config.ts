import { defineConfig } from "vitest/config";

// Test tích hợp với gateway Java THẬT (cần Docker + JDK). Tách khỏi `pnpm test` mặc định.
export default defineConfig({
  test: {
    include: ["test-integration/**/*.it.ts"],
    testTimeout: 90_000,
    hookTimeout: 300_000,
    fileParallelism: false,
  },
});
