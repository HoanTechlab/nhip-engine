import { RoomAvailability } from "@bzn/protocol";
import { expect, it } from "vitest";
import { statusText, walletText } from "../src/index.js";

it("giữ chính xác số dư và khoản giữ kể cả khi vượt 2^53", () => {
  const row = { amount: 9007199254740993n, held: 12000n, needsSync: true };
  expect(walletText(row, "vi")).toEqual({ available: "9.007.199.254.740.993", held: "12.000", stale: true });
  expect(walletText(row, "en").held).toBe("12,000");
  expect(walletText(undefined, "vi").available).toBe("—");
  expect(statusText(RoomAvailability.MAINTENANCE, "vi")).toBe("Bảo trì");
  expect(statusText(RoomAvailability.LIMITED, "en")).toBe("Limited");
});
