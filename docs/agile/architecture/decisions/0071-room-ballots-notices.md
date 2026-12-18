# 0071 · Sửa phiếu trước hạn và thông báo của phòng

Ngày 18/12/2026. Bổ sung [0062](0062-hosted-rooms.md) và [0064](0064-match-clock.md).

## Bối cảnh

Người chơi cần bầu trực tiếp, đổi ý cho đến hạn và vẫn gửi được khi có người khác vừa bầu. Phòng cũng cần ghi nhận người vào, người rời và cơ cấu vai đầu ván. So sánh danh sách ghế trên trình duyệt có thể bỏ sót một người vào rồi rời giữa hai lần nhận trạng thái.

## Quyết định

- Mặc định mỗi người chỉ trả lời một lần ở lượt chung. Luật có thể trả về `true` từ `Timed.revisable` cho lượt cần sửa. Định danh lệnh vẫn chống gửi trùng. Phiên bản gửi lên thuộc lượt hiện tại và phải bao gồm lệnh gần nhất của chính người gửi. Khi xử lý dưới khóa phòng, máy chủ tra chỉ mục V27 theo phòng, ván, người, phiên bản. Lượt sửa được lưu biên nhận với `shared_turn` rỗng. Chỉ số duy nhất cũ vẫn bảo vệ lượt trả lời một lần.
- Gián Điệp chỉ bật quyền sửa cho bầu chính và bầu phụ. Bản đồ phiếu riêng giữ mỗi người tối đa một lựa chọn. Đến hạn, chính máy chủ kiểm phiếu. Việc sửa không đổi số lượt và hạn. Sẵn sàng thảo luận và biểu quyết dừng hoặc chơi lại giữ nguyên quy tắc cũ.
- Phòng có luật `StateRules.Notices` bật thông báo từ lúc tạo nhóm. V28 ghi thay đổi tư cách thành viên trong cùng giao dịch, kể cả khi hết hạn hoặc bị mời ra. Lời mở ván chỉ nhận dữ liệu công khai. Dòng hệ thống có tác giả rỗng trong kho và mã người dùng 0 trên mạng. Người chơi luôn gửi bằng mã đã xác thực dương.
- Máy chủ gửi mốc `RoomView.last_notice_id`. Khi mốc tăng, giao diện đồng bộ các dòng hệ thống qua lịch sử hiện có, ghép theo mã tin. Mỗi nhóm chỉ đọc được tối đa 50 dòng mới nhất kể cả thông báo. Việc đổi ghế và kết nối lại với cùng tư cách thành viên không tạo sự kiện.

## Hệ quả

Mỗi lần sửa hợp lệ thêm một biên nhận. Mỗi đợt thay đổi thành viên có thể phát sinh một lần đọc lịch sử trên mỗi thiết bị đang theo dõi phòng. Luật của trò khác giữ mặc định. Cần áp dụng V27, V28 và cập nhật dịch vụ phòng trước khi mở nhóm mới dùng luật 4.
