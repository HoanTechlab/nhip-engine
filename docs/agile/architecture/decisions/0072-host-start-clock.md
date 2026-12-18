# 0072 · Hạn bắt đầu ván và đổi chủ phòng

Ngày 19/12/2026. Bổ sung [0062](0062-hosted-rooms.md) và [0071](0071-room-ballots-notices.md).

## Bối cảnh

Chủ phòng đã chủ động bấm bắt đầu. Yêu cầu thêm một lần xác nhận gây nhầm lẫn. Khi chủ bỏ quên phòng, cả nhóm đang sẵn sàng phải chờ đến hạn vắng mặt. Cần giới hạn thời gian chờ ngay cả khi mọi người đóng giao diện chat hoặc chuyển thẻ trình duyệt.

## Quyết định

- Luật có thể triển khai `StateRules.HostStart` để khai báo số người tối thiểu cho nhóm chơi vui mới. Gián Điệp chọn ba. Giữ nguyên cơ chế của phòng dùng ví, phòng xếp hạng và luật chưa bật tính năng này.
- V29 lưu điều kiện và thời hạn trên phòng. Trong lúc chờ, ghế chủ phòng tự sẵn sàng. Tính các ghế đang dùng như lệnh bắt đầu. Khi đủ ghế và mọi người đã sẵn sàng, tính hạn 45 giây bằng đồng hồ máy chủ. Đọc trạng thái, kết nối lại, gửi lại xác nhận và thay đổi khán giả đều giữ hạn đang chạy.
- Thời hạn bị xóa khi không còn đủ điều kiện hoặc khi vào ván. Mỗi ván mới cần lại xác nhận của các ghế khác. Gửi `RoomView.start_deadline_ms` cho cả phòng để hiển thị thời gian còn lại. Giá trị 0 nghĩa là chưa đếm.
- Lệnh người chơi và tác vụ quét kiểm tra hạn dưới cùng khóa phòng. Khi hết hạn, chọn ngẫu nhiên một người chơi sẵn sàng còn hiệu lực trên ghế khác. Thu hồi vé chưa dùng, đổi chủ, báo trong chat và cấp hạn mới trong cùng giao dịch. Chủ cũ giữ ghế và quyền hủy sẵn sàng. Lệnh bắt đầu của chủ cũ đến muộn bị từ chối.

## Hệ quả

Tác vụ quét dùng chỉ mục thời hạn trên các phòng đang chờ, không cần hẹn giờ riêng cho từng người. Việc nhận thông báo có thể chậm một nhịp quét hoặc do độ trễ mạng. Quyền bắt đầu được kiểm tra trên máy chủ tại lúc xử lý lệnh. Đồng hồ lượt chơi, thảo luận và biểu quyết trong ván giữ nguyên.
