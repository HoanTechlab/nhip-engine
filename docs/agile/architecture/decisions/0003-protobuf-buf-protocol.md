# ADR-0003: Protobuf + Buf cho giao thức client và nội bộ

- Trạng thái: Chấp nhận
- Ngày: 2026-12-04
- Liên quan: mục 4.6, 7.2, 9, 10, 13.1 (P0-06) kế hoạch bản 2.1 (`docs/project/GAME_ENGINE_PLAN_V2_2026-11-29.md` trong repo `game-vin-full`); nguyên tắc 9

## Bối cảnh
- Giao thức cũ là byte viết tay, mỗi game chép lại; sự kiện client là chuỗi tuỳ ý (mục 2.2).
- Server và client cần cùng một nguồn sự thật về thông điệp, kiểm tương thích tự động.

## Quyết định
- Dùng Protobuf (định dạng thông điệp nhị phân có lược đồ) cho cả client↔gateway và nội bộ trên NATS.
- Công cụ: Buf (lint, sinh mã, kiểm tương thích); Protobuf Java 4.36, protobuf-es 2.17, Buf 1.7x.
- Client↔gateway: envelope `{op, rid, seq, room, body, error, flags}`.
  - mã lỗi chuẩn;
  - `actionId` UUIDv7 lưu bền;
  - `Balance{currency, amount, epoch, version}` dùng chung cho phản hồi và sự kiện;
  - mốc thời gian tuyệt đối;
  - nén zstd cho ảnh chụp lớn;
  - phiên bản theo từng game.
- **Mã lệnh toàn cục**: mỗi game một khối 1.000. Mỗi khối là một enum `*Op` trong `.proto`, gắn tuỳ chọn
  `op_block` (khối N gồm mã N*1000..N*1000+999). Không dùng file `opcodes.yaml` riêng: enum được sinh mã cho cả hai
  phía, và test hai phía kiểm mã nằm đúng khối và không trùng.
- Nội bộ: Protobuf trên NATS; header mang `traceparent`, user, session, ô. Lệnh dùng request–reply có timeout, sự
  kiện dùng subject.
- **`buf breaking` trong CI cho cả hai loại giao thức**; đổi `.proto` thì CI build lại cả hai phía.
- Cách biểu diễn `int64` trong protobuf-es được chọn ở S4.

## Hệ quả
- Tích cực: mã Java và TypeScript sinh từ một nguồn; phá tương thích bị chặn sớm.
- Tiêu cực: mọi thay đổi trường phải qua quy trình tương thích; `int64` trong JavaScript cần xử lý riêng.
- Việc phải làm:
  - dựng `protocol/` (`.proto`, `buf.yaml`, `testdata/` dùng chung cho test hai phía);
  - giao thức v0 ở P0-06.

## Cách kiểm
- P0-06: `buf generate` ra Java và TS; test khứ hồi mã hoá/giải mã.
- P0-02: PR mẫu phá schema bị chặn bởi `buf breaking`.
- S4: chọn và kiểm cách biểu diễn `int64` (kết quả ghi trong báo cáo S4).
