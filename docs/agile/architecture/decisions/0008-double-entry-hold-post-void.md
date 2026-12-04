# ADR-0008: Sổ cái kép và giữ tạm (hold/post/void), `cancel(transferId)` một ý nghĩa

- Trạng thái: Chấp nhận
- Ngày: 2026-12-04
- Liên quan: mục 1.5 (nguyên tắc 5), 5.1, 5.2 kế hoạch bản 2.1 (`docs/project/GAME_ENGINE_PLAN_V2_2026-11-29.md` trong repo `game-vin-full`); D-V2-13; review lượt 2 điểm #6; T-S3-1..3

## Bối cảnh
- Tiền phải kiểm toán được từng đồng: không tiêu hai lần, không âm.
- "Hoàn" bằng một khoản cộng độc lập cho vé chưa xác nhận có thể làm tiền thừa nếu khoản trừ gốc đến muộn.
- Tham số hết hạn khoản giữ (D-V2-13) còn chờ chốt ở cổng P0; cơ chế dưới đây không đổi.

## Quyết định
- **Sổ cái kép (double-entry):** mỗi chuyển khoản có mã duy nhất; tổng mọi tài khoản bằng 0 theo từng loại tiền.
- **Giữ tạm (hold):** cược trước hết là `hold` (chuyển khoản đang chờ), sau đó `post` (chốt) hoặc `void` (huỷ).
- **`cancel(transferId)` có một ý nghĩa duy nhất**, luôn gắn mã gốc:
  - đang giữ: huỷ (void);
  - mã chưa từng tới: ghi **bia mộ (tombstone)** để `hold` đến muộn bị từ chối;
  - đã từ chối, huỷ hoặc hết hạn: không làm gì, trả OK;
  - đã chốt: trả `ALREADY_POSTED`, là lỗi và phải báo động.
- Không bao giờ hoàn bằng khoản cộng độc lập. Ba thứ tự (giữ rồi huỷ; giữ bị từ chối; huỷ tới trước) đều cho tổng
  biến động bằng 0.
- **Hết hạn khoản giữ:** `expiresAt` = hạn chốt của ván + 24 giờ, là lưới an toàn. Chủ phân vùng xử lý `post`, `void`,
  hết hạn tuần tự; trạng thái kết thúc không đổi lại (`POSTED`, `VOIDED`, `REJECTED`, `EXPIRED`, `CANCELLED`).
- Khi chốt nhận `EXPIRED`, phòng ghi `BET_EXPIRED`: vé thắng chuyển `house → player` phần thắng ròng (mã dẫn xuất);
  vé hoà và vé thua không làm gì; mọi trường hợp ghi sự cố.
- Cảnh báo khi khoản giữ tồn quá 2 lần thời lượng ván.
- Vòng đời đầy đủ ở mục 5.2 kế hoạch (Round, Instant, Table).

## Hệ quả
- Tích cực: không có đường tiền thừa; trạng thái kết thúc rõ, kiểm toán được.
- Tiêu cực: ví phải lưu bia mộ và trạng thái kết thúc; logic hết hạn cần sự cố thủ công.
- Việc phải làm: `hold/post/void/cancel` trong Wallet Service; mã dẫn xuất theo ADR-0009.

## Cách kiểm
- T-S3-1: vé bị loại thì tổng biến động bằng 0 dù lỗi và gửi lại.
- T-S3-2: ba thứ tự huỷ, tổng bằng 0.
- T-S3-3: chốt đua với hết hạn: đúng một trạng thái kết thúc; phòng xử lý `EXPIRED` theo quy tắc.
- DST: bất biến tổng sổ bằng 0 theo từng loại tiền.

## Ghi chú triển khai S3 (04/12/2026)
- `cancel` trên khoản đã kết thúc khác `POSTED` (huỷ, từ chối, hết hạn, bia mộ) trả `DUPLICATE` kèm trạng thái kết
  thúc, không phải `OK` trần: cùng nghĩa "không làm gì", nhưng phòng biết trạng thái mà không phải tra lại.
- `hold` tới sau bia mộ trả `DUPLICATE` + `CANCELLED`; `settle` cho khoản đã hết hạn trả `NOT_PENDING` + `EXPIRED`,
  phòng trả phần thắng ròng bằng chuyển khoản một pha mã `derive(transferId, "expiry-comp")`.
- Bằng chứng: `server/services/wallet/src/test/java/bzn/wallet/pg/WalletServiceTest.java`, báo cáo
  `docs/agile/sprints/P0.2-S3.md`.
