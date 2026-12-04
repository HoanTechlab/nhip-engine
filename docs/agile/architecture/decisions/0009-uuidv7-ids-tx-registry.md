# ADR-0009: UUIDv7 cho mã ngoài và chống trùng; `tx_registry` phân vùng theo chính `tx_id`

- Trạng thái: Chấp nhận
- Ngày: 2026-12-04
- Liên quan: mục 3.5, 5.2 (mã dẫn xuất), 5.3 kế hoạch bản 2.1 (`docs/project/GAME_ENGINE_PLAN_V2_2026-11-29.md` trong repo `game-vin-full`); D-V2-14; review lượt 2 điểm #3; T-S3-5

## Bối cảnh
- Bảng chống trùng phân vùng theo thời gian thì ràng buộc duy nhất theo `tx_id` không hợp lệ trên bảng cha, và giao
  dịch gửi lại sang tháng sau có thể bị thực hiện lần hai.
- Thời hạn giữ sổ (D-V2-14) còn chờ chốt ở cổng P0; cơ chế dưới đây không đổi.

## Quyết định
- **UUIDv7** (mã duy nhất có 48 bit thời gian ở đầu) cho mã ra ngoài và mã chống trùng: `actionId`, `transferId`,
  `eventId`, `roundId`.
- `transferId` do server sinh một lần lúc ghi ý định, dùng lại khi thử lại.
- `actionId` do client sinh; server từ chối mã lệch thời gian quá ±24 giờ so với đồng hồ server.
- Số 64 bit có cấu trúc (thời gian | ô | node | tuần tự) chỉ dùng cho định danh nóng nội bộ: phòng, phiên.
- `tx_registry(tx_id uuid PRIMARY KEY, …) PARTITION BY RANGE (tx_id)`:
  - mỗi phân vùng là một khoảng thời gian; khoá phân vùng **chính là `tx_id`** nên ràng buộc duy nhất hợp lệ;
  - giao dịch gửi lại sang tháng sau rơi đúng phân vùng và bị nhận là trùng;
  - lịch sử chuyển khoản và bút toán cũng phân vùng theo thời gian của mã.
- **Mã dẫn xuất** (mã thưởng, mã bù khi hết hạn) vẫn là UUIDv7: giữ 48 bit thời gian của `transferId`, phần còn lại
  lấy từ SHA-256 của `transferId` + loại thao tác, đặt đúng bit phiên bản và biến thể. **Không dùng UUIDv5**, vì nó
  không mang thời gian và rơi sai phân vùng.
- Mã cũ hơn phân vùng trực tuyến cũ nhất bị từ chối với **`TX_EXPIRED`**, không bao giờ thực hiện như giao dịch mới.
- `action_registry` (`actionId` → `transferId`, băm nội dung, kết quả): cùng cách phân vùng, giữ trực tuyến 90 ngày;
  quá hạn trả `ACTION_EXPIRED`; cùng mã khác nội dung trả `DUPLICATE_ACTION_MISMATCH`.
- Đề xuất ở D-V2-14: `tx_registry` trực tuyến 13 tháng rồi lưu trữ (chốt ở cổng P0).

## Hệ quả
- Tích cực: chống trùng đúng qua ranh giới tháng; chống trùng bằng khoá duy nhất của DB.
- Tiêu cực: mọi mã bắt buộc UUIDv7; cần job tạo và lưu trữ phân vùng.
- Việc phải làm: migration Flyway tạo phân vùng tự động (P0-08); thư viện sinh mã dẫn xuất.

## Cách kiểm
- T-S3-5: ghi cuối tháng, gửi lại đầu tháng (migration thật trên PostgreSQL 18.7): một biến động, một kết quả.
- Test thuộc tính (jqwik): mã dẫn xuất luôn là UUIDv7 hợp lệ và cùng phân vùng với mã gốc.
- Test: mã quá cũ trả `TX_EXPIRED`.
