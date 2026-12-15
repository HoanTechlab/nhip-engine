# 0052 · Ràng buộc khoản giữ với đúng người chơi

Chấp nhận ngày 15/12/2026. Phạm vi K5.

Bổ sung cho 0008. Khi hủy và chốt, kiểm tra người chơi, mã tài khoản ghi nợ và phân vùng trong cùng giao dịch đã khóa bản ghi và thế hệ chủ. Mã lệnh đúng nhưng sai người trả về `MISMATCH`, không trả số dư, không phát biến động. Khi hủy trước lúc nhận lệnh giữ, V13 ghi mã người chơi trong dấu hủy để đối chiếu các lần gọi lại. Dấu hủy cũ chỉ biết phân vùng vẫn chặn việc trừ tiền đến muộn. Từ chối số loại tiền vượt phạm vi mã hóa và mã người chơi không hợp lệ trước khi đưa vào hàng chờ.

## Chuyển phiên bản

Chạy trong đợt bảo trì sau khi dừng nhận mới, xử lý hết các lô đã nhận và dừng tiến trình ví cũ. Áp dụng V13 trước khi chạy ví mới. Hủy chữ ký hàm cũ thiếu danh tính người chơi. Máy ví cũ không được chạy với V13. Các khoản giữ cũ, lịch sử và thông báo không cần chuyển đổi. Nếu có lỗi, dừng nhận mới, bảo toàn các mã chờ và sửa tiến bằng phiên bản vẫn kiểm chủ. Không khôi phục hàm cho phép chốt bằng mã đơn lẻ.
