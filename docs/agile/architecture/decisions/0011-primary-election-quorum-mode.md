# ADR-0011: Chế độ bầu DB chính theo quorum (Q1 hay Q2)

- Trạng thái: Đề xuất – chốt ở cổng P0
- Ngày: 2026-12-04
- Liên quan: mục 1.3, 5.7, 8 kế hoạch bản 2.1 (`docs/project/GAME_ENGINE_PLAN_V2_2026-11-29.md` trong repo `game-vin-full`); D-V2-11; review lượt 2 điểm #8; T-S5-1, T-S5-2

## Bối cảnh
- Cam kết "mất một zone không mất tiền" (mục 1.3) chỉ đúng khi bản sao được nâng có mọi giao dịch đã báo thành công.
- Chế độ ưu tiên của Patroni (`on`, sinh `FIRST`) không tương ứng với `ANY 1`; cần chế độ quorum.
- Kế hoạch chưa chốt giữa hai phương án; quyết ở cổng P0.

## Quyết định
- **Đề xuất Q1:** `synchronous_standby_names = 'ANY 1 (s1, s2)'`.
  - CloudNativePG bật failover quorum.
  - Patroni (nếu chạy ngoài Kubernetes) dùng `synchronous_mode: quorum`; không dùng `on`.
  - Mất một bản sao vẫn ghi được. Chỉ nâng bản sao khi **chứng minh** nó có giao dịch đã báo thành công cuối cùng.
- **Phương án Q2:** `ANY 2 (s1, s2)`: bản sao nào cũng đủ dữ liệu, nhưng mất một bản sao là dừng ghi trừ khi có quy
  tắc hạ cấp được duyệt.
- **Chốt ở cổng P0 (D-V2-11): chọn Q1 nếu T-S5-1 và T-S5-2 đạt**; không thì Q2 hoặc đổi thiết kế có ghi nhận.
- Bất kể phương án: **không chứng minh được an toàn thì dừng ghi** (fail closed), không tự rơi về bất đồng bộ. Hai
  bản PostgreSQL cùng hỏng thì ví dừng ghi tới khi có người duyệt.
- 3 bản ở 3 zone; từ P2 bản sao đồng bộ ở ô khác.

## Hệ quả
- Tích cực: không nâng nhầm bản thiếu dữ liệu; cam kết theo miền lỗi giữ được.
- Tiêu cực:
  - Q1: bầu chọn phức tạp hơn, cần bằng chứng;
  - Q2: mất một bản sao là dừng ghi;
  - cả hai: dừng ghi gây mất doanh thu (rủi ro V2-R8).
- Việc phải làm: runbook có người duyệt; báo động sớm; ghi kết luận ở P0-09.

## Cách kiểm
- T-S5-1: làm chậm một bản sao, ghi, dừng DB chính: mọi giao dịch đã báo thành công có trên máy được nâng.
- T-S5-2: thiếu bằng chứng an toàn, hệ thống từ chối nâng và ví dừng ghi.
- T-S5-3: mất một zone dưới tải.
- T-S5-5: giao dịch/giây và p99 ở từng chế độ.
