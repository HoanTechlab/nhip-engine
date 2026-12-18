# HUB-2 · Vòng đời tài khoản người chơi

19/12/2026 · [Quyết định 0075](../architecture/decisions/0075-player-access.md) · [Thiết lập Google và Facebook](../../../deploy/game-hub/ACCOUNT-SETUP.md) · [Thông báo Firebase](FIREBASE-NOTIFICATIONS.md)

## Mục tiêu sản phẩm

Người nhận lời mời có thể chơi ngay. Người muốn giữ hồ sơ lâu dài chọn một trong ba cách đăng ký ngay tại sảnh. Khi quay lại từ thiết bị hoặc trò khác, họ tìm thấy chính mình, đúng lịch sử và đúng ví. Người muốn thêm cách đăng nhập phải chứng minh đang sở hữu cả tài khoản hiện tại và danh tính muốn liên kết.

## Hành trình

| Tình huống | Thao tác | Kết quả cần thấy |
|---|---|---|
| Chưa có tài khoản, muốn chơi nhanh | Chọn trò hoặc mở liên kết mời | Vẫn vào bằng phiên khách. Không tự tạo tài khoản lâu dài và không cấp quyền ví |
| Muốn dùng tên và mật khẩu | Chọn Đăng ký, nhập tên, mật khẩu và xác nhận. Biệt danh tùy chọn | Chuyển thẳng sang trạng thái đã đăng nhập. Tên trùng có gợi ý đăng nhập |
| Muốn đăng ký bằng Google hoặc Facebook | Chọn nút tương ứng ngay trong Đăng ký hoặc Đăng nhập. Xác nhận ở nhà cung cấp | Nếu lần đầu thì xác nhận tạo mới và có thể bỏ qua biệt danh. Tên đăng nhập được cấp tự động. Không có bước đăng ký thủ công hay yêu cầu mật khẩu Mật Hội |
| Đã liên kết | Chọn bất kỳ cách nào đã liên kết | Vào thẳng hồ sơ, không hỏi tạo mới, không tạo thêm ví |
| Từng chơi bằng mật khẩu nhưng vừa chọn một danh tính chưa liên kết | Ở màn xác nhận tạo mới chọn Đã có tài khoản | Hủy phiếu tạo mới và quay lại đăng nhập. Trong hồ sơ chọn Liên kết. Không tự suy đoán chủ bằng tên hoặc email |
| Muốn dùng nhiều cách đăng nhập | Mở Hồ sơ và bảo mật, xác nhận mật khẩu hiện tại, sau đó xác nhận ở nhà cung cấp | Thêm phương thức cho đúng phiên và đúng chủ. Trùng liên kết của người khác thì dừng và giữ nguyên cả hai |
| Đăng ký qua nhà cung cấp, muốn dự phòng | Khi vừa đăng nhập, đặt mật khẩu trong vòng 5 phút. Lưu tên được cấp và tạo mã khôi phục | Có thể dùng tên và mật khẩu hoặc liên kết thêm nhà cung cấp. Hết hạn xác thực gần đây thì đăng nhập lại qua nhà cung cấp |
| Quên mật khẩu | Dùng phương thức đã liên kết để vào hồ sơ hoặc chọn Quên mật khẩu và nhập tên cùng mã đã lưu để đặt lại | Mã chỉ dùng một lần. Đặt lại thành công thu hồi các phiên cũ, yêu cầu đăng nhập lại. Đăng nhập OAuth không tự thay mật khẩu |
| Muốn đổi biệt danh | Sửa trong hồ sơ. Lưu tên khác tối đa 16 ký tự | Không đổi tên đăng nhập, mã người chơi và dữ liệu cũ. Lần vào phòng mới dùng tên mới. Tên đã hiển thị trong ván không bị sửa ngược |
| Đang dùng máy chung hoặc mất thiết bị | Đăng xuất tại chỗ hoặc đăng xuất các phiên khác | Thẻ cùng trình duyệt nhận thông báo và đối chiếu với máy chủ. Thu hồi khả năng gia hạn trên thiết bị khác. Mã truy cập đã cấp có thể còn hiệu lực tối đa 5 phút |
| Ngừng dùng Google hoặc Facebook | Đặt mật khẩu trước nếu chưa có, chọn Gỡ, xác nhận bằng mật khẩu | Xóa liên kết của đúng chủ, bảo toàn hồ sơ và ví, thu hồi phiên khác. Gỡ liên kết không đồng nghĩa xóa tài khoản |
| Thiếu cấu hình, người dùng hủy hoặc nhà cung cấp không phản hồi | Có thể dùng phương thức khác, thử lại hoặc chơi khách | Nút chưa cấu hình báo chưa bật. Không đăng nhập thay người khác, không hiện mã bí mật, không tạo hồ sơ dở dang |

## Quyết định nghiệp vụ cần giữ

1. **Một người chơi có thể có nhiều cách xác thực.** Cách đăng nhập độc lập với trò, vị trí ghế, biệt danh và công cụ chuyển thông báo. Mỗi tài khoản chỉ có tối đa một liên kết cho mỗi nhà cung cấp.
2. **Chuyển từ khách sang tài khoản cần tôn trọng ván hiện có.** Không thay người đang chơi giữa ván và không tự nhập dữ liệu của khách vào tài khoản khi trùng tên. Nếu sau này muốn chuyển tiến độ, cần xác thực cả phiên khách và phiên đích, biên nhận chống lặp và quy tắc từng loại dữ liệu.
3. **Bảo mật đi cùng khả năng phục hồi.** Đặt mật khẩu cần 12–256 ký tự. Tên đăng nhập dài 3–16 ký tự, không phân biệt hoa thường. Nhập sai nhiều lần bị hạn chế theo tài khoản và nguồn. Mật khẩu không trả về trình duyệt, mã khôi phục mới thay mã cũ và chỉ hiển thị một lần.
4. **Một ví thuộc một chủ.** Một game có thể không phát sinh giao dịch. Không lấy mỗi liên kết OAuth làm chủ ví mới. Không tự chuyển tiền, cấp quyền giao dịch hoặc bỏ qua xác minh nghiệp vụ khi đăng ký.
5. **Tôn trọng việc từ chối.** Từ chối OAuth không làm mất phiên gốc đang liên kết. Từ chối nhận thông báo không làm mất quyền chơi. Trong phần quản lý, thể hiện phương thức đã liên kết và lý do tạm thời chưa thể thay đổi.

## Phân công

| Phần | Trách nhiệm |
|---|---|
| Sảnh, định danh, dữ liệu, WebSocket và triển khai | Mình triển khai, bảo vệ đường nhận kết quả, nâng cấp dữ liệu, kiểm thử, chuẩn bị phương án quay lui và công cụ cấu hình |
| Ứng dụng nhà cung cấp và quyền sở hữu | Bạn đăng ký ứng dụng, xác nhận miền, nội dung chính sách, khai báo địa chỉ nhận kết quả, nhập khóa riêng tại máy chủ và duyệt công khai khi đủ điều kiện |
| Kiểm chứng sau cấu hình | Mình kiểm tra trạng thái kỹ thuật, bạn đăng nhập bằng tài khoản được phép và tự xác nhận nếu nhà cung cấp yêu cầu. Đối chiếu mã người chơi trước và sau liên kết |
| Thông báo | Mới lên kế hoạch. Phân công từng bước trong [kế hoạch Firebase](FIREBASE-NOTIFICATIONS.md) |

## Phạm vi còn mở trước khi vận hành thương mại

- Trường hợp mất cả mật khẩu, mã khôi phục và quyền truy cập nhà cung cấp cần quy trình chứng minh chủ sở hữu. Chưa có dịch vụ gửi email khôi phục, xác minh qua điện thoại hay nhân viên hỗ trợ có quyền cấp lại. Không khôi phục dựa vào biệt danh hoặc ảnh chụp số dư.
- Tách thao tác gỡ liên kết khỏi yêu cầu xóa hồ sơ. Trước mở công khai cho bên thứ ba cần chốt kênh hỗ trợ, quy trình tiếp nhận, kiểm các khoản đang giữ, quy tắc lưu lịch sử và thông báo hoàn tất. Không tự xóa sổ tiền.
- Ưu tiên tiếp theo là công cụ xem phiên chi tiết, khóa tài khoản, ngắt kết nối từ xa tức thời, nhật ký quản trị có phân quyền và bước xác minh tăng cường cho thao tác tài chính. Chưa bật giao dịch ví trên cụm web.
- Đo tỷ lệ đăng ký thành công theo phương thức, tỷ lệ quay lại đúng hồ sơ, lượt hủy trước khi tạo mới, lỗi liên kết và tỷ lệ khôi phục thành công. Không ghi mật khẩu, mã khôi phục, đường dẫn chứa mã ủy quyền hoặc vé phòng vào thống kê.

## Cách kiểm

[Kịch bản máy chủ](../../../server/services/identity/src/test/java/bzn/identity/IdentityServiceTest.java) kiểm cùng chủ, chống phát lại, liên kết nhầm, thu hồi và khôi phục. [Kiểm thử nhà cung cấp](../../../server/services/identity/src/test/java/bzn/identity/OAuthProviderTest.java) dùng khóa ký thử và phản hồi độc lập. [Kiểm thử giao diện](../../../client/packages/lobby/browser/player-access.spec.ts) đi qua giao diện và API trên cụm riêng. Việc xác minh tại Google hoặc Facebook thật được theo dõi riêng với chủ ứng dụng.

### Kết quả kiểm tra ngày 19/12/2026

| Phạm vi | Bằng chứng |
|---|---|
| Máy chủ | Bản dựng Java đạt. 11 bài định danh và 2 bài nhà cung cấp đạt. Kiểm cả sai chữ ký, sai ứng dụng, hết hạn, đổi phiên khi đang liên kết, mã khôi phục bị thay và liên kết đã có chủ |
| Giao diện và thư viện | 167 bài đạt. Kiểm tra mã, kiểu dữ liệu và giao thức tương thích với nhánh tích hợp đều đạt |
| Cụm riêng | Chromium đạt cả bốn kịch bản, gồm vào phòng và đồng bộ biệt danh giữa hai thẻ. Firefox và WebKit đạt ba kịch bản mới. API, trình duyệt và cơ sở dữ liệu chạy thật. Chỉ nhà cung cấp trả phản hồi mô phỏng trên cụm cục bộ. Các bài đăng ký qua nhà cung cấp chỉ chạy khi đặt `BZN_OAUTH_FIXTURE=1` với máy chủ thử riêng và ánh xạ thử `qa-only`. Không đưa bộ mô phỏng vào dịch vụ phát hành |
| Vận hành | Bản `20261219-034657-player-access` nâng kho định danh lên V4. Trang chủ và Gián Điệp trả đúng tệp đã dựng. Đã tách hạn mức nhận kết quả OAuth sau khi thử liên tiếp gặp HTTP 429. Trên web công khai, kiểm tra ở chiều rộng 320, 390 và 1280 điểm ảnh. Hai khách thử liên kết mời phòng riêng và rời phòng. Không tạo tài khoản kiểm thử trên trang công khai |
| Việc còn phụ thuộc | Hai khóa ứng dụng chưa được cấu hình. Chưa thử đăng nhập với tài khoản thật tại Google hoặc Facebook. Chưa gửi thông báo Firebase |
