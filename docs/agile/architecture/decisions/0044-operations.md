# 0044 · Kiểm quyền chơi và ngừng nhận tại phòng

Chấp nhận ngày 15/12/2026. Phạm vi K4.

Chạy V19 trước khi nâng cổng và máy chủ. Lệnh của người chơi mang thời điểm cấp từ mã đăng nhập đã kiểm chữ ký. Kiểm quyền trong lần đọc chủ phòng trước khi đưa lệnh vào hàng. Lệnh ghế, bàn và chat giữ khóa đọc theo người cho tới cuối giao dịch. Với mã chưa có thời điểm cấp, chỉ cho chơi nếu chưa có mốc thu hồi. Đăng nhập mới sau mốc mới có thể chơi tiếp. Thu hồi quyền chơi không hủy mã làm mới danh tính, không cắt kết nối đọc sảnh hoặc quyền xem số dư. Lệnh đã nhận trước khi chặn có thể hoàn tất.

Chỉ cấp EXECUTE hai hàm quản lý cho vai trò vận hành riêng, không dùng chung đăng nhập cấp chủ dữ liệu với dịch vụ. Dùng schema do quản trị tin cậy sở hữu. Xem `engine_room_status` và tra `engine_control_audit`. Gọi bằng tham số liên kết trong công cụ SQL nội bộ, không mở đường ghi công khai.

```sql
SELECT bzn_control_player($1, $2, $3);
SELECT bzn_control_room($1, $2, $3, $4);
```

Hàm đầu nhận mã người, thao tác SUSPEND, RESTORE hoặc REVOKE và lý do. Hàm sau nhận mã phòng, DRAIN, CLOSE hoặc OPEN, thông báo và lý do. DRAIN ngừng nhận mới và trả ghế chưa mua, yêu cầu bàn xử lý tiền đã vào. Người vắng mặt trong ván đã chơi chịu luật hết giờ của bàn. CLOSE chỉ ẩn phòng đã dừng nhận, không có ghế, tiền bàn hoặc ván dở và đã trả quyền chủ. Nhật ký có dữ liệu phải kết thúc bằng mốc trao phòng cùng thế hệ. Đây là đóng ở sảnh. Cần rút phòng khỏi lịch phân công để tránh nhận chủ trở lại. OPEN công bố lại, chỉ nhận người khi chủ hợp lệ. Chặn quyền mới không ngăn tiến trình đối soát nội bộ. Nếu phải quay lui, cô lập lưu lượng trước để bản cũ không bỏ qua lệnh chặn.
