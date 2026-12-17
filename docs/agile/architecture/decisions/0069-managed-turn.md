# 0069 · Cấp quyền TURN qua nhà cung cấp

Ngày 17/12/2026. Bổ sung lựa chọn triển khai cho [0065](0065-room-voice.md) và [0066](0066-voice-efficiency.md).

## Bối cảnh

Đường hầm HTTP phục vụ web, API và WebSocket. Để các trình duyệt trao đổi âm thanh WebRTC mà không công khai địa chỉ mạng của nhau, bản phát hành cần máy chuyển tiếp TURN. Một số môi trường chỉ có cổng web qua đường hầm.

## Quyết định

Giữ cấu hình ký quyền coturn hiện có. Cụm không có máy TURN riêng có thể chọn dịch vụ [Cloudflare Realtime TURN](https://developers.cloudflare.com/realtime/turn/generate-credentials/). Dịch vụ phòng đọc khóa riêng, chỉ xin thông tin kết nối sau khi kiểm tra người chơi, mã tham gia và quyền đang có. Không gửi tên người chơi, từ khóa hay mã phòng cho nhà cung cấp. Không cấp quyền nếu không nhận được máy chuyển tiếp hợp lệ.

Mỗi người chơi có thông tin kết nối riêng trong 600 giây. Dùng lại khi còn hơn nửa thời hạn. Giữ tối đa 1.024 mục trong bộ nhớ. Tối đa tám yêu cầu cấp quyền đồng thời, giới hạn 1.650 mili giây mỗi yêu cầu và tạm ngừng xin mới năm giây sau lỗi. Không giữ kết nối cơ sở dữ liệu trong khi gọi nhà cung cấp. Việc này không thay đổi giao thức trên đường truyền hoặc yêu cầu chuyển tiếp bắt buộc của bản phát hành.

## Hệ quả và kiểm tra

Nhà vận hành lựa chọn nhà cung cấp, theo dõi chi phí chuyển tiếp và tự quản lý khóa. Khi chưa có cấu hình, tắt kênh thoại và cho phép thử thiết bị riêng. Lỗi cấp quyền không cản trở thao tác ván hoặc chat. Kiểm thử tự động dùng phản hồi giả định để đo thời hạn, tách người dùng, giới hạn miền chuyển tiếp và phục hồi sau lỗi. Cần khóa thực và hai đường mạng để nghiệm thu cuộc gọi Internet.
