# 0043 · Tìm và giữ ghế đúng điều kiện

Chấp nhận ngày 15/12/2026. Phạm vi K3.

Mỗi phòng có ghế trả nhóm điều kiện gồm mã trò, phiên bản luật, loại tiền, mức chơi, tiền vào bàn và phí. Khách chỉ hiển thị nhóm nằm trong danh mục đã xác thực. Giao thức giữ nhanh yêu cầu đọc sảnh trước. Máy chủ chọn phòng theo thứ tự mã, bỏ qua phòng lỗi, không có chủ còn hạn, bảo trì, thiếu chỗ hoặc chặn nhận tiền. Đặt tay và đặt nhanh khóa chung dòng cấu hình ghế. Đọc lại chỗ trống sau khóa.

Mỗi yêu cầu dùng mã UUIDv7, lưu điều kiện ở V18. Phát lại cùng mã và cùng người trả ghế ban đầu, sai điều kiện bị từ chối. Một người chỉ được có một lần giữ nhanh còn hiệu lực mỗi nhóm. Trả kết quả giữ chỗ không cấp quyền xem phòng. Người chơi vẫn phải vào phòng và xác nhận việc mua bằng thao tác riêng. Hết hạn trước khi xác nhận thì chỗ được tái sử dụng. Quay lui bằng cách tắt nút tìm và giữ nguyên cột mới.
