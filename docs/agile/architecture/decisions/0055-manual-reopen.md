# 0055 · Mở ván thủ công sau khi trả phòng sạch

Chấp nhận ngày 15/12/2026. Phạm vi K4.

Sau khi quản lý cho phép nhận người, chủ mới đọc xác nhận dừng sạch tại đúng số thứ tự cuối của nhật ký ngay trong giao dịch phục hồi. Kiểm tra thế hệ ghi dấu thấp hơn thế hệ hiện tại. Không giả sử hai thế hệ liên tiếp vì có thể mất thêm một chủ trước khi kịp mở. Không chỉ dựa vào phần sự kiện sau ảnh chụp vì dấu trả phòng có thể nằm trong ảnh.

Chỉ mở tự động cho phòng thủ công đã khóa, không còn vé chưa xử lý hoặc khoản giữ chưa trả và có xác nhận dừng sạch. Ghi `ROUND_OPENED` qua hàng ghi có rào chủ. Chưa nhận vé cho tới khi sự kiện được xác nhận. Lần phục hồi tiếp theo sẽ thấy bản ghi mới và không tự nhảy thêm ván. Bàn giao thường, phòng tự chạy, yêu cầu dừng còn hiệu lực và ván đang nợ không nhận quyền này. Không tự quyết toán ván thủ công hoặc thay đổi luật.
