# 0074 · Tài khoản và ví chung của người chơi

**Áp dụng từ 19/12/2026.** Bổ sung [0024 về mở ví](0024-player-wallet.md) và làm rõ phạm vi [0073 về game nhóm](0073-social-game-engine.md).

## Quyết định

Người chơi đăng ký một lần ở sảnh chung. Định danh cấp một `user_id` cố định. Phiên đăng nhập, thành viên phòng, lịch sử ván và chủ ví đều tham chiếu mã này. Biệt danh, vai, ghế, phòng và trò đang mở có thể thay đổi. Mã phiên được thay khi đăng nhập lại. Các thay đổi đó đều giữ nguyên chủ ví.

Một người có **một ví**. Trong sổ, mỗi cặp `(user_id, currency)` xác định tài khoản của người chơi cho loại tiền tương ứng. VIN và XU có số dư, phần đang giữ và phiên bản riêng. Mã trò, phòng và ván chỉ ghi nguồn phát sinh nghiệp vụ. Các tài khoản đối ứng như hũ hoặc quỹ của trò có mục đích kế toán riêng, không đại diện người chơi.

| Tình huống | Tác động |
|---|---|
| Đăng ký ở sảnh, đăng nhập lại hoặc gia hạn | Trên cụm có ví, dịch vụ định danh yêu cầu mở đủ hai loại tiền theo cùng mã. Gọi lại giữ nguyên số dư và phiên bản. |
| Chuyển từ Gián Điệp sang một trò khác | Phiên mới vẫn có cùng chủ sở hữu. Chuyển màn hình, đổi ghế hay đổi biệt danh không tạo giao dịch. |
| Chơi vui, quan sát, xếp hạng | Dùng danh tính chung. Bản thân điểm, vai và kết quả này không tạo bút toán. |
| Tham gia bàn có giao dịch | Máy chủ kiểm quyền cùng điều kiện của bàn. Ghi ý định trước khi giữ, chốt hoặc hoàn. Gửi lại dùng cùng mã giao dịch. |
| Đăng xuất hoặc đổi tài khoản | Thu hồi phiên làm mới, xóa dữ liệu hiển thị của tài khoản cũ. Số dư, khoản giữ và lịch sử trên máy chủ được bảo toàn. |
| Khách | Mã tạm thuộc dải khách. Không cấp quyền dùng ví. Không tự gộp lịch sử hoặc chuyển tài sản theo biệt danh. |

## Phạm vi triển khai

- Dùng chung bảng `identity_account`, tên đăng nhập duy nhất và mã người chơi trong trường `sub` của mã truy cập. Đăng nhập bằng mật khẩu là phương thức của tài khoản. Tài khoản trước bản nâng cấp giữ yêu cầu mã xác minh một lần. Không cho phép đổi phương thức bằng cách gọi đường dẫn khác.
- Sảnh chỉ đọc hồ sơ để khôi phục giao diện. Trang trò chơi đổi mã làm mới lấy mã truy cập ngắn hạn của cùng người. JavaScript không đọc được cookie làm mới. Dữ liệu dùng để báo thay đổi giữa các thẻ chỉ chứa một giá trị ngẫu nhiên.
- `autoSyncBalances` chọn thời điểm lấy số dư trên ứng dụng. Bỏ qua lần tải tự động vẫn cho phép yêu cầu xem ví và không xóa ảnh số dư đã nhận. Trường `RoomView.wallet` hiện có chỉ mô tả nghiệp vụ tiền của phòng. Máy chủ quyết định quyền cho từng lệnh.
- Cụm web công khai hiện chạy dịch vụ định danh độc lập. Cụm này chưa kết nối sổ ví và không hiển thị số dư giả. Trước khi kết nối môi trường tài chính, phải đối chiếu miền định danh, quyền giao dịch, quy tắc xác minh và ánh xạ dữ liệu cũ. Không ghép hai chủ ví chỉ vì hai cơ sở dữ liệu cùng sinh ra một số.
- Giữ cơ chế đăng nhập hiện có cho môi trường dùng mã xác minh một lần. Đăng ký ở sảnh chưa có khôi phục mật khẩu qua email hay điện thoại. Mở ví kỹ thuật và cấp quyền giao dịch là hai nghiệp vụ riêng.

## Bằng chứng kiểm tra

- [Kiểm thử định danh và ví](../../../../server/services/identity/src/test/java/bzn/identity/IdentityServiceTest.java) dùng PostgreSQL và NATS tạm thời. Ghi có 137 đơn vị thử vào loại tiền thứ nhất, đăng nhập lại và làm mới. So cả hai loại tiền, phiên bản và số dư của người khác.
- [Kiểm thử kết nối](../../../../client/packages/net/test/connection.test.ts) bỏ qua tự động tải số dư rồi gọi xem ví trực tiếp.
- [Kiểm thử trình duyệt](../../../../client/packages/lobby/browser/account.spec.ts) tạo tài khoản thử trên cụm riêng, vào Gián Điệp, đăng xuất liên thẻ, đăng nhập lại và kiểm tra đường vào khách.
