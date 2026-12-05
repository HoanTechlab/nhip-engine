/**
 * Giá trị int64/uint64 đi vào từ mã sinh protobuf-es. Kiểu khai báo là `bigint`, nhưng protobuf-es chuyển sang
 * chuỗi thập phân khi môi trường thiếu BigInt hoặc `DataView.getBigInt64` (ví dụ Safari 14). Mọi giá trị đi qua
 * `toBigInt` ở biên của gói này nên phần còn lại luôn làm việc với `bigint` thật (xem ADR-0015).
 */
export type Int64Like = bigint | number | string;

export function toBigInt(value: Int64Like): bigint {
  return typeof value === "bigint" ? value : BigInt(value);
}
