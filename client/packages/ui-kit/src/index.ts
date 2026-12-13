import { RoomAvailability } from "@bzn/protocol";

export type Locale = "vi" | "en";

const availability = {
  [RoomAvailability.UNSPECIFIED]: ["Chưa xác định", "Unknown"],
  [RoomAvailability.ONLINE]: ["Đang mở", "Open"],
  [RoomAvailability.MAINTENANCE]: ["Bảo trì", "Maintenance"],
  [RoomAvailability.OFFLINE]: ["Ngoại tuyến", "Offline"],
  [RoomAvailability.FAULTED]: ["Tạm dừng", "Paused"],
  [RoomAvailability.LIMITED]: ["Giới hạn", "Limited"],
} as const;

export function statusText(status: RoomAvailability, locale: Locale): string {
  return (availability[status] ?? availability[RoomAvailability.UNSPECIFIED])[locale === "vi" ? 0 : 1];
}

/** Định dạng trực tiếp số nguyên, kể cả khi vượt phạm vi an toàn của Number. */
export function units(amount: bigint, locale: Locale): string {
  return new Intl.NumberFormat(locale === "vi" ? "vi-VN" : "en-US").format(amount);
}

export function walletText(
  entry: { amount: bigint; held: bigint; needsSync: boolean } | undefined,
  locale: Locale,
): { available: string; held: string; stale: boolean } {
  return {
    available: entry ? units(entry.amount, locale) : "—",
    held: entry ? units(entry.held, locale) : "—",
    stale: !entry || entry.needsSync,
  };
}
