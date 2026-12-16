# 0063 · Ghép đối thủ theo trình độ, chat đội và phát lại trận

Chấp nhận ngày 16/12/2026. Phạm vi K2, K3, K3a, K4, K6, K7.

## Quyết định

Mở rộng [phòng có chủ](0062-hosted-rooms.md) ở lớp dùng chung. Bộ luật vẫn quyết định kết quả. Dịch vụ phòng quản lý vé, ghế, đội hình, quyền đọc và vòng đời dữ liệu. Không thêm trò chơi. Di chuyển lược đồ nhật ký lên V24 trước khi chạy dịch vụ mới. Dịch vụ dùng vai trò có quyền chạy các hàm nội bộ của kho. Chỉ quản trị viên cấu hình phòng.

## Hàng chờ một đấu một

- Một vé đang hiệu lực cho mỗi tài khoản. Phòng tham chiếu xác định trò, phiên bản luật và mùa. Chỉ chọn phòng hai ghế có luật tính điểm, chủ nút còn hiệu lực, nhận người và không có bàn ví. Phiên khách không có vé.
- Điểm Elo dùng để tìm người ngang trình. Mặc định 1.500, hệ số K bằng 32. Máy chủ so sánh điểm tổng kết do luật trả về để xác định thắng, hòa, thua. Điểm Elo biến động trái dấu và cùng độ lớn. Bảng điểm tích lũy theo mùa vẫn do luật quy định.
- Cửa sổ bắt đầu ở chênh lệch 100 điểm. Cứ 15 giây tăng 50, tối đa 400. Phải thỏa điều kiện cả hai phía. Ưu tiên gần điểm nhất, rồi đến người chờ lâu hơn. Thứ tự mã tài khoản phá hòa. Tìm hoặc hỏi trạng thái đều có thể kích hoạt ghép. Vé tìm hết hạn sau 120 giây.
- Lời ghép có mã riêng và hiệu lực 20 giây. Mỗi bên phải xác nhận. Một bên hủy sẽ hủy cả lời ghép. Khi thiếu phòng, hai vé đã nhận có thể thử lại bằng lệnh hỏi trạng thái trong hạn còn lại. Khóa tài khoản hoặc hết hạn trước khi mở sẽ không cấp ghế.
- Khóa nhóm trong phạm vi một giao dịch, tách theo trò, phiên bản và mùa. Khóa vé theo tài khoản chặn hai lượt tìm đầu ở hai mùa. Khi mở, khóa người theo thứ tự mã tăng dần, kiểm tra cả phòng mở thủ công. Không giữ kết nối cơ sở dữ liệu trong lúc đợi người chơi trả lời.
- Giao dịch mở cấp ghế, tạo nhóm riêng, chọn ngẫu nhiên chủ và thứ tự chơi, khởi tạo trạng thái. Không thể mời tài khoản thứ ba. Bỏ qua phòng đang bị khóa. Giao dịch kết thúc ghi điểm và đánh dấu cặp đã tính. Chơi lại theo biểu quyết vẫn dùng cặp cũ. Dừng, bỏ hoang và trận bị thay thế không tính Elo. Sau khi chốt cặp, cần tìm lại để đấu xếp hạng tiếp.

## Chat đội

Phòng chủ động bật từ 2 đến 32 đội trong giới hạn số ghế. Trò có thể trả ánh xạ thành viên qua `StateRules.TeamRoster`. Phải phân đủ người và đủ đội. Nếu trò không định nghĩa đội, máy chủ chia luân phiên theo danh sách ban đầu. Bàn tiền không bật chat đội.

Cố định đội ở đầu trận. Mỗi lần gửi, đọc hoặc gỡ đều kiểm tra đúng trận, thành viên và hạn hoạt động. Người quan sát, người ngoài đội và phiên cũ không có quyền. Chỉ gửi đến danh sách mã thành viên đã xác định tại máy chủ. Cổng bỏ sự kiện thiếu danh sách. Người gửi và quản trị viên cùng đội có thể thu hồi. Áp dụng giới hạn tốc độ chung, từ khóa bị chặn và quyền tắt tiếng trong phòng. Giữ 50 tin gần nhất mỗi đội. Xóa nội dung và đội hình khi trận đóng, giữ dấu vết quản trị theo chính sách hiện hành.

## Phát lại

Ghi ảnh công khai cùng giao dịch mở, chuyển trạng thái và kết thúc. Không thực thi lại lệnh trò chơi hoặc lệnh ví. Tách dữ liệu riêng, phản hồi, tin nhắn và nhật ký tài chính khỏi ảnh chung. Với bàn tiền, chỉ bổ sung lựa chọn và chênh lệch của chính người xem từ ván đã quyết toán. Thời gian tương đối của khung không giảm.

Chỉ người có mặt trong danh sách thi đấu ban đầu được tra và xem lại trận kết thúc bình thường. Mỗi lần đọc đều xác thực. Danh sách cá nhân phân trang theo mã UUIDv7, không cần còn trong phòng. Mỗi trang phát tối đa 3 ảnh 16 KiB. Chính sách lưu được chốt khi mở, mặc định 7 ngày, cho phép 0 đến 90 ngày. Giá trị 0 chỉ giữ lịch sử theo cơ chế cũ. Trận đã chạy trước V24 không được tự tạo bản phát lại từ dữ liệu thiếu.

Nếu vượt chỉ số 4.096 hoặc thiếu khung trước, loại toàn bộ bản phát lại của trận và vẫn cho phép kết thúc bình thường. Trận dừng, bỏ hoang hoặc bị thay thế xóa ảnh ngay. Từ chối đọc ngay khi hết hạn, sau đó dọn theo lô. Dữ liệu kế toán và điểm mùa có vòng đời riêng.

## Cách kiểm chứng

Xem [hợp đồng dành cho ứng dụng](../../../LOBBY.md#ghép-đối-thủ-theo-trình-độ) và [bài chạy bền](../../../../tools/bench/engine-local/README.md). So sánh cả số lượt theo lịch, giao tin, lần gửi trùng, mất kết nối, sổ ví sau dựng lại và phân vị độ trễ toàn phiên. Giữ riêng mục tiêu công suất của hạ tầng đích.
