# 0049 · Dừng, trả quyền và mở lại phòng an toàn

Chấp nhận ngày 15/12/2026. Phạm vi K4.

## Quyết định

Bổ sung 0044. Dùng V20 cho kho phòng. `DRAIN` là yêu cầu ngừng nhận, giải phóng ghế giữ và trả quyền phòng khi xong. Một phòng chỉ tạm ngừng nhận vẫn có thể giữ chủ. Bộ điều phối đọc yêu cầu dừng cùng thế hệ trong một lần quét. Ván tự động hoàn tất theo luật và không mở ván mới khi chủ đã nhận yêu cầu. Ván thủ công khóa nhận mới và chờ quyết toán của trò nếu còn tiền giữ.

Dấu trao chủ cũ chỉ cho phép chuyển việc xử lý tiếp. Dấu loại 4 với hai byte `01 01` xác nhận chủ đã kiểm tra không còn lệnh dở hay vé giữ chưa có quyết toán. Chủ lưu dấu trước khi trả phòng. Phòng chưa ghi gì có thể trả và đóng khi hết chủ và không còn ghế, ván hoặc khoản dở. Bàn hai người còn được kiểm tra riêng qua bảng trạng thái. Chỉ nhận dấu ở đúng thế hệ và số thứ tự cuối. Bộ phát lại cũ vẫn hiểu loại 4.

Lọc phòng đóng hoặc đã dừng an toàn khi tìm chủ và kiểm lại dưới khóa ở hàm chung sau bước kiểm mã luật. Khi đã trả quyền, không cho ghi tiếp bằng thế hệ cũ dù chưa chọn chủ mới. Phòng mất chủ giữa chừng mà chưa có xác nhận sạch vẫn phải được nhận để xử lý tiếp. OPEN cho phép nhận lại theo cơ chế tăng thế hệ hiện hành. DRAIN gửi nhầm vào phòng đóng không được làm phòng xuất hiện trở lại.

Mốc thu hồi phiên lấy sau khi có khóa quản lý tài khoản, tránh để lọt phiên phát trong lúc chờ lệnh được nhận trước đó. Giữ phạm vi thu hồi quyền chơi của 0044.

## Nâng cấp và quay lui

Chạy V20 trước khi nâng máy chủ. Hoàn tất nâng toàn bộ máy chủ trước khi dùng chu trình đóng mới. Nếu đã dừng bằng V19 và còn dữ liệu, yêu cầu DRAIN lại để chủ mới xác minh. Dừng lệnh vận hành, kiểm kê phòng dở và chuyển hết công việc trước khi hạ phiên bản. Máy chủ cũ không tự tạo dấu đã xử lý hết tiền. Không gỡ điều kiện đóng hoặc tự chèn dấu để vượt kiểm tra. Xem [hướng dẫn sảnh](../../../LOBBY.md).
