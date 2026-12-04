# ADR-0010: NATS 2.15 + JetStream chỉ để chuyển tin; nguồn sự thật là PostgreSQL

- Trạng thái: Chấp nhận
- Ngày: 2026-12-04
- Liên quan: mục 1.5 (nguyên tắc 6), 3.1, 5.3, 5.7, 6, 9 kế hoạch bản 2.1 (`docs/project/GAME_ENGINE_PLAN_V2_2026-11-29.md` trong repo `game-vin-full`); review lượt 2 điểm #4, #10

## Bối cảnh
- Cần tin nhắn xuyên cụm với độ trễ thấp giữa gateway, node game và các dịch vụ.
- Nếu quyền sở hữu phòng hoặc tiền nằm trong NATS, mất NATS của một ô sẽ mất dữ liệu hoặc sinh hai chủ.

## Quyết định
- Dùng NATS 2.15.3 + JetStream (lớp lưu tin bền, R3 là 3 bản sao) cho định tuyến lệnh (request–reply), phát sự kiện
  và relay outbox. Supercluster nối các ô.
- **JetStream không phải nơi giữ tiền.** NATS KV (kho khoá–giá trị của NATS) chỉ là bản sao tra nhanh (directory
  cache); **không giữ quyền sở hữu**.
- **Nguồn sự thật luôn là PostgreSQL:** `room_head` (ai sở hữu), `node_lease` (node nào sống), tiền và journal.
- **Outbox** (bảng sự kiện chờ gửi, ghi cùng transaction DB) phát sang JetStream; mất NATS thì phát lại từ outbox.
- Mỗi sự kiện có `event_id` (UUIDv7); **mọi bên nhận chống trùng theo `event_id`**. History/Audit dùng khoá duy nhất
  `event_id` ở nơi lưu.
- Sự kiện số dư mang `Balance{currency, amount, epoch, version}`; client nhận nếu `(epoch, version)` ≥ giá trị đang giữ.
- Subject chính: `room.<id>.in`, `room.<id>.out`, `user.<id>.out`, `wallet.<partition>`.

## Hệ quả
- Tích cực: mất NATS một ô không mất quyền sở hữu hay tiền; phát lại an toàn.
- Tiêu cực: sự kiện có thể giao trùng, nên mọi consumer phải chống trùng; thêm một thành phần phải vận hành.
- Việc phải làm: outbox relay trong Wallet Service; chống trùng ở History, Presence, gateway.

## Cách kiểm
- T-S1-3: bản sao directory sai không dẫn tới ghi sai.
- T-S4-1: số dư hiển thị đúng sau khi nối lại dù mất sự kiện.
- T-S5-3, T-S5-4: mất zone và giả lập mất ô; phát lại từ outbox.
- Test: phát lại cùng `event_id` hai lần, History chỉ có một bản ghi.
