# ADR-0025. Sảnh, quyền trong phòng và bảo trì

Ngày 14/12/2026. Bổ sung 0002, 0006, 0010, 0021 và 0022.

Sảnh dùng cùng phiên đã xác minh với phòng và ví. Cấu hình ứng dụng đã ký xác định các trò được hiển thị.
Danh mục trực tuyến lấy mã trò, phiên bản luật và chủ phòng từ journal. Sảnh chỉ công bố tổng số người,
không phát danh sách người dùng hay chi tiết lỗi. Gateway chỉ tính các phiên đang kết nối và phòng đã vào
thành công. Mỗi tài khoản tính một lần trên mọi cổng, kể cả khi chơi đồng thời nhiều trò. Các bản tin hiện diện
qua NATS hết hạn sau sáu giây. Mất kết nối có thể làm số đếm tạm thấp, không ảnh hưởng sổ tiền và quyền vào phòng.

Bảo trì ngăn lệnh thay đổi mới ngay trong giao dịch ghi ý định của phòng. Vẫn cho vào lại, lấy ảnh chụp,
nhận biên nhận, chốt và huỷ. Phòng mất chủ hoặc bị cô lập được đánh dấu riêng. Tin nhắn phòng chỉ phát tới
thành viên, kiểm độ dài và giới hạn theo tài khoản trên các cổng. Không dùng kênh trò chuyện cho lệnh tiền.
Tách số dư khả dụng và số tiền tạm giữ trên cả ảnh chụp và sự kiện, giữ nguyên số trường cũ.

Khi quay lui máy khách cũ bỏ qua trường mới. Máy chủ phòng cần lược đồ V10 trước khi khởi động.
Để tiếp tục xử lý sau bảo trì, mở lại chế độ nhận lệnh trong bảng cấu hình phòng. Không thay tài khoản và luật.
