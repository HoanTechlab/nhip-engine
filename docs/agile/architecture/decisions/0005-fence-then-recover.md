# ADR-0005: Rào rồi mới phục hồi (fence-then-recover) khi giành phòng và phân vùng ví

- Trạng thái: Chấp nhận
- Ngày: 2026-12-04
- Liên quan: mục 1.5 (nguyên tắc 3), 4.3 kế hoạch bản 2.1 (`docs/project/GAME_ENGINE_PLAN_V2_2026-11-29.md` trong repo `game-vin-full`); T-S1-1..4, T-S1-7

## Bối cảnh
- Nếu chủ mới đọc journal trước khi chặn chủ cũ, chủ cũ có thể commit thêm sau lúc đọc và chủ mới bỏ sót.
- Cần một thứ tự bước chặt khi một node (B) giành phòng R từ node A.

## Quyết định
- Giao thức giành phòng gồm năm bước, theo đúng thứ tự:
  1. B đọc `room_head`, thấy `owner_epoch = 42`.
  2. **Rào (fence):** `UPDATE room_head SET owner_node='B', owner_epoch=43 WHERE room_id=R AND owner_epoch=42`.
     Không đổi dòng nào nghĩa là node khác đã giành trước; B bỏ qua.
  3. **Phục hồi:** B đọc journal tới `last_seq` (đọc **sau** rào, nên thấy mọi thứ A đã commit) và dựng trạng thái.
  4. **Giải quyết việc dở:** với mỗi ý định tiền chưa kết thúc, B ghi quyết định (tiếp tục hoặc huỷ) bằng epoch 43,
     rồi thực hiện idempotent (gọi lặp vẫn một kết quả).
  5. B ghi directory cache và bắt đầu nhận lệnh.
- Trao phòng có kế hoạch: chủ cũ ghi ảnh chụp và `HANDOFF_READY`; chủ mới rào (epoch + 1) rồi nạp ảnh chụp. Trao
  giữa hai ván (ván chung) hoặc giữa hai ván bài (bàn).
- Cùng nguyên tắc cho phân vùng ví: chủ phân vùng mới tăng `partition_head.owner_epoch` trước khi nhận việc.
- Ví ở ô khác không cần biết epoch của phòng, vì phòng chỉ gọi ví cho ý định đã ghi journal (ADR-0006).

## Hệ quả
- Tích cực: không còn khe hở giữa đọc và ghi; chủ cũ bị loại cứng.
- Tiêu cực: giành phòng thêm một lần ghi; phải giữ thứ tự bước trong mã.
- Việc phải làm: cài trong `bzn-cluster`; placement băm rendezvous (chọn node bằng băm có trọng số).

## Cách kiểm
- T-S1-1, T-S1-2: thứ tự rào và phục hồi.
- T-S1-3: chủ cũ gửi lệnh ví cho ý định ghi trước rào tới ví ở ô khác: đúng một hiệu lực.
- T-S1-4: chủ cũ tạo ý định mới sau rào không tới được ví.
- T-S1-7: trao phòng có kế hoạch giữa hai ván, không mất kết nối, không mất cược.
- DST (T-S1-6): bất biến "mỗi phòng chỉ một chủ ghi được commit".

## Ghi chú triển khai S1 (04/12/2026)
Không đổi quyết định; chỉ cụ thể hoá. Chi tiết trong [báo cáo S1](../../sprints/P0.2-S1.md).
- Bước 3 đọc `room_head`, ảnh chụp và journal trong **một** transaction REPEATABLE READ (`JournalStore.load`).
- Bước 4: ý định chưa có kết quả thì **tiếp tục** (gọi lại ví với cùng `transferId`, kết quả ghi bằng epoch mới); vé
  đã bị khoá cược quyết định loại thì **huỷ** (`cancel(transferId)`). Quyết định loại ghi một lần cho cả ván
  (`BETS_LOCKED`), không ghi từng vé.
- Trao phòng có kế hoạch thêm bước **trả phòng** sau ảnh chụp: `bzn_room_release` đặt `owner_node = NULL`, giữ nguyên
  epoch; node được băm rendezvous chọn rào với epoch đó (epoch + 1) rồi nạp ảnh chụp.
- Mỗi bản ghi journal có `record_id` (UUIDv7): sau một lần ghi không rõ kết quả, chủ phòng đọc lại và nhận ra bản ghi
  của chính mình.
