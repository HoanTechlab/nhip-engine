# 0067 · Giới hạn kết nối, phiên và gửi tràn ở gateway

Chấp nhận ngày 17/12/2026. Bổ sung [0002](0002-netty-42-gateway.md) và [0023](0023-bounded-admission.md). Không đổi giao thức.

## Bối cảnh

Rà soát nhánh tích hợp thấy ba chỗ hở. Thứ nhất, bộ đếm vi phạm tần suất bị xoá mỗi khi một khung hợp lệ đi qua. Client chỉ cần đợi token nạp lại cho một khung qua là có thể gửi tràn mãi mà không bị ngắt, và gateway vẫn phải giải mã rồi trả lỗi cho từng khung. Thứ hai, không có giới hạn số kết nối trên một gateway. Thứ ba, một tài khoản có thể mở bao nhiêu phiên cũng được, mỗi phiên giữ bộ đệm sự kiện và đăng ký NATS.

## Quyết định

- Đếm vi phạm tần suất theo cửa sổ cố định 10 giây. Quá 500 lần trong cửa sổ thì đóng kết nối với mã 1008. Khung hợp lệ xen giữa không xoá số đếm. Sau khi đóng, bỏ qua các khung còn trong bộ đệm. Với mức mặc định 30 khung/giây, một kết nối gửi trên khoảng 80 khung/giây sẽ bị ngắt trong vòng 10 giây.
- Mỗi gateway nhận tối đa `BZN_GW_MAX_CONNECTIONS` kết nối WebSocket, mặc định 100 000. Việc đếm diễn ra sau bắt tay WebSocket, nên kênh kiểm tra sức khỏe và kênh chưa nâng cấp không chiếm chỗ. Khi đầy, gateway gửi lỗi `UNAVAILABLE`, đóng với mã 1013. Client lùi thời gian chờ và đổi sang địa chỉ gateway khác.
- Mỗi tài khoản có tối đa `BZN_GW_MAX_SESSIONS_PER_USER` phiên trên một gateway, mặc định 8, tính cả phiên đang chờ nối lại. Khi AUTH tạo phiên mới mà đã đủ, gateway bỏ phiên đang chờ nối lại cũ nhất trước. Nếu mọi phiên còn kết nối, AUTH nhận `RATE_LIMITED` với gợi ý chờ 5 giây và kết nối đóng với mã 1013. Gateway không đá thiết bị đang chơi, nên các thẻ đang mở không đá nhau thành vòng lặp nối lại.
- Thêm số đo `bzn_gateway_rate_abuse_closed_total`, `bzn_gateway_connections_rejected_total` và `bzn_gateway_sessions_rejected_total`.

## Đánh đổi

- Giới hạn phiên chỉ tính trên từng gateway. Hai lần AUTH đồng thời của cùng tài khoản có thể vượt ngưỡng thêm một phiên. Muốn giới hạn toàn cụm thì cần một kho dùng chung, nằm ngoài phạm vi này.
- Kết nối chưa xác thực vẫn chiếm chỗ tối đa 10 giây, theo hạn AUTH. Giới hạn theo địa chỉ IP và chống tràn kết nối thuộc lớp proxy hoặc cân bằng tải phía trước, vì gateway chỉ thấy địa chỉ của proxy.
- Bài đo tải phải đặt `BZN_GW_MAX_CONNECTIONS` lớn hơn số kết nối cần đo. `GatewayLoadTest` đã tự đặt giá trị này.
