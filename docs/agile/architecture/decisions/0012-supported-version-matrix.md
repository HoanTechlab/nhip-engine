# ADR-0012: Ma trận phiên bản được hỗ trợ (CloudNativePG 1.30 + PostgreSQL 18.7 + Kubernetes 1.36)

- Trạng thái: Chấp nhận
- Ngày: 2026-12-04
- Liên quan: mục 1.5 (nguyên tắc 11), 8, 9 kế hoạch bản 2.1 (`docs/project/GAME_ENGINE_PLAN_V2_2026-11-29.md` trong repo `game-vin-full`); review lượt 2 điểm #5; rủi ro V2-R4; T-S5-1..6

## Bối cảnh
- Tổ hợp phiên bản ngoài ma trận hỗ trợ của nhà phát hành gây lỗi khó chẩn đoán.
- Operator CloudNativePG 1.30 hỗ trợ PostgreSQL 15–18 và Kubernetes 1.34–1.36.
- PostgreSQL 19 và Kubernetes 1.37 chỉ được hỗ trợ từ CloudNativePG 1.31, hiện mới ở bản RC1.

## Quyết định
- Chỉ dùng tổ hợp nằm trong ma trận hỗ trợ chính thức. Cho S5 và P1:
  - **CloudNativePG 1.30.x + PostgreSQL 18.7 + Kubernetes 1.36**.
- Ngoài Kubernetes: Patroni 4.1.5 với `synchronous_mode: quorum`.
- **Điều kiện lên PostgreSQL 19 / Kubernetes 1.37** (cần đủ cả ba):
  1. CloudNativePG 1.31 ra bản chính thức;
  2. PostgreSQL 19.1+ có mặt;
  3. diễn tập chuyển dự phòng chạy lại và đạt.
- Phiên bản khác theo mục 9: NATS 2.15.3, Valkey 9.2.1, ClickHouse 26.8 LTS.
- Chốt bằng version catalog/lockfile; Renovate cập nhật bản vá hằng tháng.
- Môi trường dev: Testcontainers PostgreSQL 18.7, NATS 2.15, Valkey 9.2.

## Hệ quả
- Tích cực: giảm rủi ro lỗi do tổ hợp không được hỗ trợ.
- Tiêu cực: chậm hơn bản mới nhất; PostgreSQL 19 phải chờ operator.
- Việc phải làm: cấu hình Renovate không tự nâng qua ma trận; ghi điều kiện nâng vào runbook.

## Cách kiểm
- CI: kiểm phiên bản trong version catalog khớp ma trận (bước kiểm riêng).
- T-S5-1..6: chạy trên đúng tổ hợp 1.30 + 18.7 + 1.36.
- T-S3-5: migration thật trên PostgreSQL 18.7.
- Khi nâng: chạy lại T-S5-1..3 trước khi chấp nhận ADR mới.
