# 0053 · Gửi chung lệnh ví khi đã có lô lớn

Chấp nhận ngày 15/12/2026. Phạm vi K5, K7.

Bổ sung cho 0008 và 0052. Giữ nguyên hàm nghiệp vụ PostgreSQL, thứ tự lệnh, giao dịch chứa biến động số dư, khóa phân vùng và rào thế hệ chủ. Mỗi làn lấy những lệnh đã sẵn sàng. Với lô từ tám lệnh, gửi tối đa ba truy vấn liên tiếp qua một lần gọi JDBC, nhận từng kết quả theo đúng thứ tự và kiểm đủ số phản hồi trước khi xác nhận. Không đợi đủ lô. Chỉ ghép giữ, chốt và lượt tức thời thường, tối đa 39 mẫu SQL tĩnh. Dữ liệu luôn truyền bằng tham số. Tách riêng hủy, nạp, trúng quỹ và các lệnh không còn thuộc chủ. Không ghép qua một lệnh bị tách.

Khi lỗi SQL trước lúc xác nhận, hoàn tác toàn lô trước khi thử từng lệnh. Nếu mất kết quả lúc xác nhận, trả trạng thái chưa rõ, bên gọi tra lại cùng mã. Nếu xử lý kết quả gặp lỗi ngoài dự kiến, hoàn tác rồi bỏ kết nối. Bộ đếm `grouped` tính số lệnh đã đọc xong theo nhóm, có thể bao gồm nhóm sau đó bị hoàn tác. Không dùng nó để đếm giao dịch thành công.

Thử ghép cả lô nhỏ làm p99 tăng ở mức 2.000 giao dịch mỗi giây. Chỉ bật từ tám lệnh sau khi so sánh lại. Nếu cần quay lui, dùng đường gửi đơn của `2893796` cùng sơ đồ V13. Không bật lại thử nghiệm gộp nhiều bước bằng hàm mảng SQL.
