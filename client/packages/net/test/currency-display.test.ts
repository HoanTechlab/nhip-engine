import { Currency } from "@bzn/protocol";
import { expect, it } from "vitest";
import { currencyLabel, readCurrencies } from "../src/currency-display.js";

const gold = { currency: Currency.VIN, nameVi: "Vàng", nameEn: "Gold", symbol: "G", icon: "🪙" };
const gems = { currency: Currency.XU, nameVi: "Ngọc", nameEn: "Gems", symbol: "N", icon: "💎" };

it("tra theo mã ổn định và giữ nhãn cũ khi máy chủ chưa cấp danh mục", () => {
  const rows = readCurrencies([gems, gold]);
  expect(currencyLabel(rows, Currency.VIN, "en")).toEqual({ name: "Gold", symbol: "G", icon: "🪙" });
  expect(currencyLabel(rows, Currency.XU, "vi").name).toBe("Ngọc");
  expect(currencyLabel(readCurrencies([]), Currency.VIN, "vi").symbol).toBe("VIN");
  expect(currencyLabel(undefined, Currency.XU, "en").name).toBe("XU");
});

it("không nhận nhãn thiếu, trùng mã hoặc lạ", () => {
  for (const rows of [
    [gold],
    [gold, gold],
    [gold, { ...gems, currency: Currency.UNSPECIFIED }],
    [gold, { ...gems, symbol: " " }],
    [gold, { ...gems, symbol: "g" }],
    [gold, { ...gems, icon: "<img>" }],
  ])
    expect(() => readCurrencies(rows)).toThrow();
});
