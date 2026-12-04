# ADR-0002: Netty 4.2 cho gateway (io_uring, WebSocket nhị phân, một kết nối đa game)

- Trạng thái: Chấp nhận
- Ngày: 2026-12-04
- Liên quan: mục 4.5, 9 kế hoạch bản 2.1 (`docs/project/GAME_ENGINE_PLAN_V2_2026-11-29.md` trong repo `game-vin-full`); G6; phép thử T-S2-1, T-S2-2

## Bối cảnh
- Hệ thống cũ mở 3–5 WebSocket cho mỗi client, mỗi socket đăng nhập lại (mục 2.1).
- Mục tiêu: ≥ 50.000 kết nối mỗi pod gateway (4 vCPU, 8 GB); S2 thử 100.000 kết nối/pod.
- Netty 4.1 hết hỗ trợ 7/2027. io_uring (giao diện I/O bất đồng bộ của nhân Linux) là module chính thức ở 4.2.

## Quyết định
- Gateway dùng Netty 4.2.x (4.2.21) với transport io_uring.
- WebSocket nhị phân; TCP chỉ là phương án phụ trong `bzn-net`.
- **Một kết nối cho mọi game.** Định tuyến theo mã lệnh toàn cục và `room` (ADR-0003).
- JWT 5–15 phút kiểm cục bộ (JWKS, tập khoá công khai); làm mới qua chính kết nối; có danh sách thu hồi.
- Resume (nối lại không mất sự kiện) bằng bộ đệm sự kiện trong RAM gateway.
- Đồng bộ lại bắt buộc khi resume thất bại, đổi gateway, app trở lại tiền cảnh hoặc thiếu `seq`:
  lấy ảnh chụp phòng và lấy lại số dư mọi loại tiền.
- Chống quá tải theo session, IP thật, nhóm lệnh; backpressure (nén áp lực ngược); ngắt client chậm.
- Deploy gateway: báo `SERVER_DRAINING`, client tự chuyển và resume.

## Hệ quả
- Tích cực: một kết nối, ít tài nguyên; client dùng chung mã mạng.
- Tiêu cực:
  - io_uring phụ thuộc nhân Linux; môi trường dev khác có thể phải dùng epoll;
  - bộ đệm resume nằm trong RAM nên mất khi gateway chết (đã có đồng bộ lại).
- Việc phải làm:
  - module `bzn-net`;
  - cấu hình HPA/KEDA theo số kết nối.

## Cách kiểm
- T-S2-1: 100.000 kết nối/pod; 5.000 lệnh/giây qua NATS; chi phí gateway p99 < 5 ms.
- T-S2-2: gateway chết, client sang gateway khác; resume thất bại thì ảnh chụp và lấy lại số dư.
- T-S4-1: số dư hiển thị đúng sau khi nối lại ở sảnh.
