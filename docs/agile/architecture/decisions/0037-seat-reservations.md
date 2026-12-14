# ADR-0037. Giữ và xác nhận ghế theo tài khoản

Ngày 14/12/2026. Mở rộng danh mục ADR-0033.

Một phòng có thể khai báo `room_seating` với số ghế từ 1 đến 256, thời hạn 1 đến 300 giây.
Phòng không khai báo giữ nguyên hành vi. Vị trí bắt đầu từ 0. Mã 33 yêu cầu đã xác thực và
đã vào đúng phòng. Cổng gắn mã người và phòng. Dịch vụ sảnh kiểm lại trước khi truy cập.

Mọi thay đổi xếp theo khoá cấu hình phòng. Giờ PostgreSQL quyết định hết hạn. Mã giữ UUIDv7
không dùng lại sau khi trả hoặc hết hạn. Gửi lại cùng mã và cùng vị trí không kéo dài thời hạn.
Mỗi người có tối đa một ghế trong phòng, mỗi ghế có tối đa một người. Chỉ nhận thêm và xác
nhận khi phòng đang nhận người và chủ còn hiệu lực. Vẫn có thể đọc hoặc trả ghế đã giữ.
Ghế chưa xác nhận sẽ hết hạn, được dọn trong lần truy cập tiếp theo. Ghế đã xác nhận thuộc
tài khoản qua đổi kết nối cho tới khi trả. Xác nhận không tự trừ tiền.

Ảnh chỉ có vị trí, mốc hết hạn của ghế tạm và trạng thái xác nhận. Chỉ người sở hữu thấy mã giữ.
Ứng dụng tra lại ảnh khi mất phản hồi. Tác vụ tới chậm không thể lấy quyền của lượt giữ mới.

Bản này dùng phòng thử không tiền. Việc nối mã nhận ghế đến ký quỹ phải qua quyết định
chơi của chủ bàn. Không cho máy khách tự gọi hàm ký quỹ bằng mã giữ ghế. Khi quay lui,
dừng nhận mới, giữ lịch sử mã và hoàn tất việc trả ghế trước khi tắt cấu hình.
