# 0075 · Ba cách vào cùng tài khoản

**Áp dụng ngày 19/12/2026** cho sảnh web và dịch vụ định danh. Bổ sung [quyết định 0074](0074-player-account.md). [Luồng người dùng và nghiệm thu](../../tasks/PLAYER-ACCESS.md) · [Triển khai](../../../../deploy/game-hub/ACCOUNT-SETUP.md).

## Quyết định

Người mới chọn tên và mật khẩu, Google hoặc Facebook ngay ở bước đầu. Cùng một trình xử lý cho nút Google và Facebook trên cả hai màn. Gặp danh tính đã liên kết thì mở đúng hồ sơ. Gặp danh tính mới thì cho chọn tạo hồ sơ hoặc quay lại liên kết hồ sơ đã có. Việc đăng ký qua nhà cung cấp không yêu cầu mật khẩu Mật Hội.

- Giữ `identity_account.user_id` làm chủ hồ sơ, lịch sử, thành viên và ví. Một tài khoản có tối đa một liên kết cho mỗi nhà cung cấp. Một bộ `(provider, client_id, subject)` chỉ thuộc một tài khoản. Thay ứng dụng OAuth cần đối chiếu định danh trước khi triển khai. Không gộp người theo email, tên, ảnh, thiết bị hoặc biệt danh.
- V4 giữ nguyên tài khoản mật khẩu và mã xác minh một lần. Tài khoản qua OAuth có thể chưa có mật khẩu. Cấp tên duy nhất tự động để dùng cho đăng nhập thủ công sau này. Khi thiết lập mật khẩu lần đầu, kiểm phiên vừa xác thực bằng nhà cung cấp trong năm phút. Đổi mật khẩu, tạo mã khôi phục, thêm và gỡ liên kết sau đó cần mật khẩu hiện tại.
- Mọi lệnh sửa hồ sơ lấy chủ từ phiên. Khi liên kết, ghi nhớ mã phiên đã xác minh mật khẩu. Kiểm tra lại phiên lúc hoàn tất. Không cho đăng nhập thay chủ giữa chừng, liên kết trùng sang tài khoản khác hoặc gỡ khi không có mật khẩu thay thế. Thay đổi mật khẩu, khôi phục và gỡ liên kết hủy các yêu cầu liên kết còn chờ.
- Tạo tài khoản và liên kết trong một giao dịch. Chốt chủ trước khi gọi dịch vụ ví. Nếu mất phản hồi, đăng nhập lại bằng cùng nhà cung cấp sẽ tìm đúng mã đã cấp. Chế độ độc lập của trang công khai vẫn giữ nguyên. Đăng nhập thành công không tự cấp quyền giao dịch.
- Google dùng quy trình mã ủy quyền kèm PKCE S256 (ràng buộc bí mật của lần bắt đầu với lần đổi mã). Máy chủ kiểm chữ ký, khóa, bên phát hành, ứng dụng nhận, thời gian và nonce. Chỉ dùng `sub`. Facebook dùng mã ủy quyền, kiểm token qua Graph API, đối chiếu ứng dụng, loại, hiệu lực, hạn và ID người dùng. Không lưu token nhà cung cấp, không đọc thư, danh bạ, ảnh hay danh sách bạn bè.
- Máy chủ gắn mỗi lần bắt đầu với giá trị ngẫu nhiên chống giả mạo và cookie HttpOnly chỉ dành cho bước chuyển hướng. So khớp giá trị băm, nhà cung cấp và ứng dụng trước khi đổi mã. Tiêu thụ một lần. Sau xác minh dùng phiếu mới, tối đa năm phút, rồi chuyển về sảnh với cờ kết quả. Web gọi POST cùng nguồn để hoàn tất. Cookie gia hạn bình thường vẫn là Strict. Chỉ bước chuyển hướng dùng Lax. Hủy, hết hạn hoặc hai thẻ chạy song song đều có thể bắt đầu lại.
- Mã khôi phục 128 bit ngẫu nhiên chỉ hiển thị khi tạo, lưu dạng băm, không ghi vào nhật ký. Tạo mới thay mã cũ. Đổi mật khẩu hoặc dùng mã xong thì xóa mã. Khôi phục yêu cầu đăng nhập lại. Đăng xuất thiết bị khác thu hồi quyền gia hạn. Mã truy cập đã cấp còn hạn tối đa năm phút. Đây chưa phải cơ chế ngắt tức thời mọi kết nối đang mở từ xa.
- Không dùng dịch vụ thông báo để xác thực tài khoản. [Kế hoạch Firebase](../../tasks/FIREBASE-NOTIFICATIONS.md) quy định liên kết thiết bị theo phiên, quyền nhận và thời gian hiệu lực.

Tham khảo [Google OpenID Connect](https://developers.google.com/identity/openid-connect/openid-connect), [quy trình đăng nhập Facebook](https://developers.facebook.com/documentation/facebook-login/guides/advanced/manual-flow), [RFC 9700](https://www.rfc-editor.org/rfc/rfc9700.html) và [khôi phục tài khoản theo OWASP](https://cheatsheetseries.owasp.org/cheatsheets/Forgot_Password_Cheat_Sheet.html).

## Vận hành và quay lui

Tắt từng lựa chọn chưa đủ khóa tại máy chủ. Không cho trình duyệt chọn URL đổi mã hay tự khai báo subject đã xác minh. Giữ tệp bí mật ngoài kho mã và vùng phục vụ web. Khi quay lui, giữ dữ liệu V4 và khóa ứng dụng. Phiên bản trước chưa hiểu người dùng chỉ đăng nhập qua nhà cung cấp. Giữ dịch vụ định danh V4 nếu đã có tài khoản như vậy và ưu tiên sửa tiếp trên bản mới để không khóa người dùng.
