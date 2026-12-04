# ADR-0001: Java 25 LTS cho server (luồng ảo; chưa dùng Structured Concurrency)

- Trạng thái: Chấp nhận
- Ngày: 2026-12-04
- Liên quan: mục 9 kế hoạch bản 2.1 (`docs/project/GAME_ENGINE_PLAN_V2_2026-11-29.md` trong repo `game-vin-full`); mục 4.1, 8; nguyên tắc 11

## Bối cảnh
- Engine mới cần runtime có hỗ trợ dài hạn (LTS, bản hỗ trợ lâu dài), chạy hàng chục nghìn actor phòng.
- Actor phòng không được chờ I/O (mục 4.2); cần luồng rẻ để mỗi mailbox (hàng đợi thông điệp) có một luồng.
- JDK 27 (9/2026) không phải LTS. JDK 29 LTS dự kiến 2027.
- Structured Concurrency (điều phối tác vụ đồng thời có cấu trúc) còn là bản xem trước (preview).

## Quyết định
- Server dùng Java 25 LTS (bản Temurin), cố định bằng toolchain (bộ công cụ biên dịch) của Gradle.
- Dùng: luồng ảo (virtual threads, luồng nhẹ do JVM quản lý), Scoped Values (giá trị gắn theo phạm vi), AOT cache
  (bộ nhớ đệm nạp lớp trước), ZGC thế hệ, Compact Object Headers (đầu đối tượng gọn).
- **Chưa dùng Structured Concurrency ở production** cho tới khi hết trạng thái preview.
- Image chạy: Temurin 25 JRE + AOT cache.
- Lên JDK 29 LTS khi ra bản chính thức (dự kiến 2027), qua một ADR mới.

## Hệ quả
- Tích cực:
  - mailbox trên luồng ảo, mã đồng bộ dễ đọc;
  - có LTS để vá bảo mật lâu dài.
- Tiêu cực:
  - phải tránh khoá `synchronized` giữ luồng ảo quá lâu (pinning);
  - tính năng preview bị cấm trong mã production.
- Việc phải làm:
  - cấu hình toolchain Java 25 trong Gradle 9.9 (xem ADR-0014);
  - bật cờ cấm preview khi biên dịch;
  - Renovate cập nhật bản vá hằng tháng.

## Cách kiểm
- P0-01: clone sạch, `./gradlew build` xanh với toolchain Java 25.
- CI: biên dịch không có `--enable-preview`; bước kiểm cờ này chặn merge.
- ArchUnit: không luồng tự tạo (`new Thread`, executor riêng) trong mã game (mục 10).
- T-S2-1: gateway 100.000 kết nối/pod trên runtime này.
