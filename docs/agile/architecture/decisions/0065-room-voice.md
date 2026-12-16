# 0065 · Thoại là khả năng chung của phòng

Chấp nhận ngày 16/12/2026. Mở rộng [0062](0062-hosted-rooms.md) và [0064](0064-match-clock.md) cho phòng có trận.

## Quyết định

Giữ âm thanh ngoài luồng lệnh trận, ngoài sổ tiền và ngoài phát lại. Luật trò chơi có thể triển khai `StateRules.Voice`. Luật chỉ quyết định danh sách người được nói và nghe trong trận. Engine giao danh sách cho các ghế có quyền trong `RoomView.voice_players`. Người ngồi ngoài không thể tự đăng ký bằng cách biết mã phòng.

Máy chủ nhận `ROOM_VOICE` (51) qua cùng kết nối đã xác thực, dùng hàng đợi chat hữu hạn. Phòng kiểm mã tham gia và ghế dưới khóa phòng ở từng lệnh, trước khi chọn người nhận. Sự kiện tức thời `VOICE_EVENT` (52) dùng tập mã tham gia kèm mốc thu hồi phiên. Không đưa sự kiện vào bộ đệm nối lại. Các khách cũ bỏ qua trường mới. Không cần nâng lược đồ cơ sở dữ liệu.

Thư viện `@bzn/voice` dùng tín hiệu có kiểu của `@bzn/net`, quản lý thiết bị và kết nối giữa các trình duyệt. Không cần biết cấu trúc bàn chơi, danh mục từ, người máy hay giao diện của Gián Điệp. Người có mã nhỏ hơn khởi tạo đề nghị. Mỗi lần vào có mã cuộc gọi mới, mỗi lần thương lượng có mã riêng. Thư viện từ chối phản hồi không khớp. Mic mặc định tắt. Mất kết nối, bị mời ra hoặc đổi tài khoản đều đóng cuộc gọi và dừng nguồn thu.

## Đánh đổi

Kết nối theo từng cặp đơn giản cho phòng 2–8 ghế. Ứng dụng phát hành chỉ kết nối qua TURN với quyền tạm thời. Số luồng tăng theo bình phương số người, chi phí chuyển tiếp và tải phát trên điện thoại cần được đo riêng. Kiểm quyền báo hiệu không tương đương với kiểm soát máy chủ ở từng gói âm thanh. Chọn kiến trúc chuyển tiếp chọn lọc từng luồng khi cần cưỡng chế đóng đường truyền hoặc hỗ trợ phòng lớn.

Cách cấu hình, giới hạn và thử lại nằm trong [hướng dẫn thoại](../../../VOICE.md).

Phần báo hiệu dưới khóa phòng và dùng hàng đợi chat được sửa ở [0066](0066-voice-efficiency.md).
