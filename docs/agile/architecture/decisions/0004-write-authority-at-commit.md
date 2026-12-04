# ADR-0004: Quyền ghi kiểm tại nơi commit (`room_head.owner_epoch`)

- Trạng thái: Chấp nhận
- Ngày: 2026-12-04
- Liên quan: mục 1.5 (nguyên tắc 2), 3.1, 4.3, 4.7 kế hoạch bản 2.1 (`docs/project/GAME_ENGINE_PLAN_V2_2026-11-29.md` trong repo `game-vin-full`); review lượt 2 điểm #1; T-S1-1..7

## Bối cảnh
- Mỗi phòng (actor, đối tượng xử lý tuần tự thông điệp) phải có đúng một chủ ghi.
- Cách cũ dùng lease (quyền có hạn, phải gia hạn) làm nguồn quyền. Reviewer chỉ ra lỗi: node B đã có lease thế hệ 43
  nhưng nơi ghi mới thấy 42, nên chủ cũ vẫn ghi được.
- Đồng hồ các node lệch nhau; không thể tin lease để bảo đảm an toàn ghi.

## Quyết định
- **Tách điều phối khỏi quyền ghi.**
  - `node_lease(node_id, cell, expires_at)` chỉ cho biết node nào còn sống. Mỗi node gia hạn mỗi 2 giây; hết hạn tính
    bằng đồng hồ của DB.
  - `room_head(room_id, owner_node, owner_epoch, last_seq)` là quyền ghi, nằm trong PostgreSQL của ô.
- `owner_epoch` (thế hệ chủ) chỉ tăng khi đổi chủ, không tăng khi gia hạn.
- Mỗi lần ghi journal là một transaction: `UPDATE room_head SET last_seq = last_seq + 1 WHERE room_id = :r AND
  owner_epoch = :e AND last_seq = :expected`, rồi `INSERT` vào `room_journal`. 0 dòng bị đổi nghĩa là đã mất quyền:
  actor dừng ngay.
- **So sánh BẰNG** `owner_epoch = :e`, không dùng "lớn hơn hoặc bằng".
- NATS KV chỉ là bản sao tra nhanh `room → node`; bản sao sai không bao giờ dẫn tới ghi sai.
- Phụ: node không gia hạn được lease trong nửa thời hạn thì tự ngừng; an toàn thật vẫn nằm ở kiểm epoch ở DB.
- Partition ví dùng cùng mô hình: `partition_head(partition_id, owner_epoch)` kiểm trong mỗi transaction.

## Hệ quả
- Tích cực: chủ cũ không thể commit sau khi bị rào; dễ chứng minh vì chỉ một điểm kiểm.
- Tiêu cực: mỗi lần ghi journal cập nhật một hàng `room_head`; phụ thuộc PostgreSQL của ô.
- Việc phải làm:
  - lược đồ `room_head`, `room_journal` (P0-08);
  - mô-đun `bzn-journal`, `bzn-cluster`.

## Cách kiểm
- T-S1-1: chủ mới có lease nhưng chưa rào, chủ cũ còn ghi được; sau rào và phục hồi không mất, không trùng.
- T-S1-2: đã rào, chủ mới chưa xử lý lệnh nào: mọi lần ghi của chủ cũ bị từ chối; chủ cũ tự dừng.
- T-S1-5: ghi qua nửa đêm rồi phát lại, `seq` liền mạch.
- T-S1-6: DST từ 10.000 seed.
