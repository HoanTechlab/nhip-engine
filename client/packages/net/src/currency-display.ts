import { Currency, type CurrencyDisplay } from "@bzn/protocol";

export type CurrencyInfo = Readonly<Pick<CurrencyDisplay, "currency" | "nameVi" | "nameEn" | "symbol" | "icon">>;

/** Trang đầu quyết định toàn bộ nhãn. Máy chủ cũ gửi danh sách trống. */
export function readCurrencies(rows: readonly CurrencyInfo[]): readonly CurrencyInfo[] {
  if (!rows.length) return [];
  const first = rows[0];
  const second = rows[1];
  if (
    rows.length !== 2 ||
    !first ||
    !second ||
    first.currency === second.currency ||
    first.nameVi.toLowerCase() === second.nameVi.toLowerCase() ||
    first.nameEn.toLowerCase() === second.nameEn.toLowerCase() ||
    first.symbol.toLowerCase() === second.symbol.toLowerCase()
  )
    throw new Error("Danh mục tiền tệ không hợp lệ");
  for (const row of rows) {
    if (
      (row.currency !== Currency.VIN && row.currency !== Currency.XU) ||
      !row.nameVi.trim() ||
      !row.nameEn.trim() ||
      !row.symbol.trim() ||
      [...row.nameVi].length > 40 ||
      [...row.nameEn].length > 40 ||
      [...row.symbol].length > 8 ||
      [...row.icon].length > 12 ||
      /[<>\p{Cc}\u2028-\u202e\u2066-\u2069]/u.test(row.nameVi + row.nameEn + row.symbol + row.icon)
    )
      throw new Error("Nhãn tiền tệ không hợp lệ");
  }
  return rows;
}

/** Tra bằng mã sổ. Ký hiệu và tên chỉ để hiện chữ, không dùng làm giá trị của lệnh. */
export function currencyLabel(rows: readonly CurrencyInfo[] | undefined, code: Currency, locale: "vi" | "en") {
  const row = rows?.find((item) => item.currency === code);
  if (!row) {
    const label = code === Currency.VIN || code === Currency.XU ? Currency[code] : `#${code}`;
    return { name: label, symbol: label, icon: "" };
  }
  return { name: locale === "vi" ? row.nameVi : row.nameEn, symbol: row.symbol, icon: row.icon };
}
