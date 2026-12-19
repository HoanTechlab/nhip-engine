# 0076 · Hộp thư theo người chơi và kênh báo theo thiết bị

**Áp dụng ngày 19/12/2026** cho người dùng ở [quyết định 0074](0074-player-account.md). [Tiêu chí và giới hạn](../../tasks/FIREBASE-NOTIFICATIONS.md) · [Vận hành](../../../../deploy/game-hub/NOTIFICATIONS.md).

## Quyết định

Một người có thể mở nhiều trò chơi và dùng nhiều thiết bị. Mọi phiên cùng đọc một hộp thư. Tín hiệu gây chú ý chỉ được nhận một lần cho mỗi sự kiện. Đặt mô-đun hộp thư cạnh dịch vụ định danh để kiểm tra, thu hồi phiên và ghi cảnh báo tài khoản trong cùng giao dịch. Phần gửi ra ngoài chạy độc lập với vòng lặp xử lý phòng. Trò chơi không phụ thuộc nhà cung cấp thông báo.

1. Cổng kết nối phát danh sách phiên theo đợt. Sảnh chỉ đếm mỗi mã người chơi một lần, bỏ dữ liệu nguồn mất liên lạc sau 6 giây. Trang chung đọc số người khi kết nối, khi hiện lại và định kỳ 15 giây lúc đang mở. Không công bố danh sách định danh.
2. Nguồn tài khoản ghi thông báo ngay trong giao dịch. Nguồn phòng chuyển lời mời đích danh, mời ra và hết thời gian hoạt động qua NATS, hệ thống chuyển tin nội bộ. Chỉ lưu loại, mã sự kiện, mã phòng, thời điểm và các cờ đọc, nhận. Lệnh rời phòng chủ động không tạo tin. Bỏ qua khách không có tài khoản bền. Không lưu khóa mời, vai bí mật, nội dung thoại, mã xác thực hoặc số dư trong hộp thư.
3. PostgreSQL chặn trùng theo người nhận và mã sự kiện. Bảng chờ phát được cập nhật cùng lúc với hộp thư. Mỗi lần phát gộp theo người nhận và chỉ gửi mã báo tin mới nhất trên kênh WebSocket riêng. Cổng kết nối chuyển tiếp mã lệnh 53. Ứng dụng truy vấn nội dung qua phiên hiện tại, kiểm tra chủ và tải lại khi kết nối lại. Đồng bộ thao tác đọc và tùy chọn dùng mã báo bằng 0.
4. Thời hạn giữ lịch sử là 30 ngày, mỗi trang 20 mục. Mốc đọc toàn bộ dừng ở bản ghi mới nhất đã hiện. Tùy chọn âm thanh, rung và không làm phiền dùng chung. Nhắc lượt chỉ phát khi màn chơi xác định đúng lượt của mình và người dùng đã bật nhắc. Khóa lượt gồm người, phòng, ván, lượt, tự dọn sau 10 phút. Không biến từng lượt thành thông báo bền.
5. Cập nhật có điều kiện trên cùng một bản ghi đảm bảo tối đa một bên giành quyền báo. Sau 4 giây, nếu chưa có phiên đang hiện nhận tín hiệu, có thể chọn một đăng ký đang hiệu lực từ trước lúc có tin. Ưu tiên đăng ký mới nhất. Không gửi khi đã đọc, bị tắt làm phiền, hết hạn hoặc phiên đã bị thu hồi. Khóa định tuyến được mã hóa bằng thư viện Nimbus, tách khóa lưu trữ khỏi khóa ký Web Push. Một lượt cài đặt chỉ gắn với một phiên. Khi đăng xuất, cơ sở dữ liệu gỡ đăng ký trong cùng giao dịch.
6. Chỉ gửi ra ngoài nội dung chung và mã thông báo. Thao tác mở quay về hộp thư, xác thực lại. Dùng Web Push trực tiếp cho web, Firebase Cloud Messaging cho ứng dụng di động khi cấu hình. Thư viện dùng chung của web là `client/packages/notifications`. Mỗi game dùng kết nối đã có.

## Giới hạn và hướng mở rộng

- Đảm bảo tối đa một lần nhận quyền báo. Nếu thiết bị gặp lỗi sau khi được cấp quyền, người chơi còn bản trong hộp thư. Không tự gửi lại khi chưa biết bên ngoài nhận thành công hay chưa. Việc hệ điều hành có phát âm hay rung phụ thuộc cài đặt máy.
- Kênh phòng hiện có chuyển tin tức thời. Nếu dịch vụ tiếp nhận ngừng hoạt động lúc sự kiện phòng được phát, có thể thiếu bản ghi đó. Khi cần đảm bảo phát lại cả nguồn phòng thì thêm hàng đợi bền ngay trong giao dịch phòng. Cảnh báo tài khoản và hàng đợi sau khi đã lưu trong hộp thư có tính bền.
- Mỗi lô gửi nền tối đa 16 tin. Đo tải và độ trễ nhận trước khi mở cho quy mô lớn. Việc mở quyền, khóa định tuyến và nhà cung cấp có thể tắt độc lập với khả năng đọc hộp thư.
