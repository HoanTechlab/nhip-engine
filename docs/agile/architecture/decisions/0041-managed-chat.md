# 0041 · Phân quyền trò chuyện theo kênh

Chấp nhận ngày 15/12/2026. Phạm vi K3a.

Kênh 0 dành cho tài khoản đã đọc danh mục, kênh dương cho phiên đã vào đúng phòng. Tin sảnh phát trên `lobby.chat.v1` bằng khung không đánh số như ảnh hũ để tránh chiếm bộ đệm phát lại giao dịch. Tin phòng đi trên luồng sự kiện của phòng. Lưu 50 tin gần nhất mỗi kênh vào cơ sở dữ liệu nhật ký, đọc lại khi kết nối lại. Sắp theo mã, khử trùng và loại bỏ tin đã thu hồi. Nếu mất phát trực tiếp sau khi đã ghi, cần đọc lại lịch sử. Thu hồi không xóa được bản sao người nhận đã lưu.

Chạy V16 trước khi mở giao thức mới. Người vận hành cấp và thu quyền bằng cách thêm hoặc xóa đúng cặp `(room_id,user_id)` ở `chat_moderator`. Chỉ cấp cho tài khoản tin cậy. Không tự cấp quyền trong máy chủ thật. Danh sách cụm từ cấm `chat_blocked_phrase` dùng chuỗi thuần, không phân biệt hoa thường theo cơ sở dữ liệu. Mỗi tài khoản gửi tối đa một tin mỗi giây trên mọi kênh, tối đa 240 ký tự sau chuẩn hóa. Ghi và kiểm duyệt tuần tự trong từng kênh, kiểm tra quyền trong giao dịch, chỉ phát khi đã ghi xong.

Lệnh kiểm duyệt cần lý do, thời hạn tắt tiếng từ 1 giây đến 24 giờ. Giao diện chọn 5 phút. Không thể tự tắt tiếng hay tắt tiếng quản lý khác. Mở lại sớm theo mã người chơi. Thu hồi dùng mã tin trong kênh, xóa nội dung khỏi lịch sử, lưu thông tin xử lý trong `chat_audit`. Giữ quyền ghi bảng quản lý riêng với người chơi. Khi quay lui, đóng chức năng gửi trước, giữ nguyên dữ liệu để nâng lại.
