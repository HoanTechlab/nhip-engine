# ADR-0006: Ghi ý định vào journal trước khi gọi ví

- Trạng thái: Chấp nhận
- Ngày: 2026-12-04
- Liên quan: mục 1.5 (nguyên tắc 4), 3.4, 4.1, 4.3, 5.2 kế hoạch bản 2.1 (`docs/project/GAME_ENGINE_PLAN_V2_2026-11-29.md` trong repo `game-vin-full`); review lượt 2 điểm #2; T-S1-3/4, T-S3-1

## Bối cảnh
- Nếu phòng gọi ví trước rồi mới ghi journal, ví có thể giữ tiền cho một cược mà phòng không biết (mất điện giữa chừng).
- Ví ở ô khác không biết phòng đang ở thế hệ nào, nên cần một quy tắc không phụ thuộc epoch.

## Quyết định
- Mọi thay đổi tiền (giữ tạm, chốt, huỷ) bắt nguồn từ một quyết định **đã ghi bền** vào journal có rào.
- Ván chung: `BET_INTENT{betId, transferId, actionId, ...}` ghi trước; chỉ sau khi commit mới gọi `hold(transferId)`.
- `transferId` (UUIDv7) do **server** sinh một lần lúc ghi ý định, lưu trong journal, dùng lại khi thử lại.
- Cùng `actionId` gửi lại: trả trạng thái ý định đã có, không tạo ý định mới.
- Chốt: `SETTLEMENT` ghi trước, rồi `post` kèm chuyển thưởng. Huỷ: `BET_EXCLUDE_DECIDED` hoặc `ROUND_VOID_DECIDED` ghi
  trước.
- Game tức thời: `SPIN_INTENT` (đã có kết quả RNG) ghi trước, rồi một lô liên kết nguyên tử.
- Bàn bài: `escrowIn` / chuyển trong ký quỹ / `escrowOut`, quyết định nào cũng ghi journal trước.
- `bzn-wallet-api` chỉ nhận đầu vào có **kiểu "ý định đã ghi"**, ràng buộc ở mức kiểu dữ liệu.
- Actor phòng gọi ví bất đồng bộ; kết quả quay về mailbox.

## Hệ quả
- Tích cực: sau khi bị rào, chủ cũ không tạo được khoản giữ mới; hai chủ không thể có quyết định trái nhau.
- Tiêu cực: mỗi thao tác tiền thêm một lần ghi journal trước.
- Việc phải làm:
  - kiểu `RecordedIntent` trong `bzn-wallet-api`;
  - quy tắc ArchUnit chặn gọi ví bằng kiểu khác.

## Cách kiểm
- ArchUnit trong CI: phòng chỉ gọi ví bằng kiểu "ý định đã ghi".
- T-S1-3, T-S1-4: chủ cũ sau rào.
- T-S3-1: lỗi ngay sau khi ví commit, mất phản hồi, gửi lại đúng lúc khoá cược: kết quả tất định.
