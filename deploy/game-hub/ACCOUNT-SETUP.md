# Bật đăng ký và đăng nhập Google, Facebook cho Mật Hội

Người chơi có thể đăng ký hoặc đăng nhập ngay từ [sảnh chung](https://game.hoanit.io.vn/). Tài khoản Google, kể cả địa chỉ Gmail, và Facebook đều có thể là cách đăng ký đầu tiên. Chỉ cần liên kết nếu muốn dùng thêm một cách đăng nhập cho người chơi đã có.

## Phần chủ ứng dụng cần làm thủ công

Có thể bật từng nhà cung cấp vào thời điểm khác nhau. Không phải thay tên miền, mở thêm cổng hay đổi Cloudflare Tunnel.

| Mục | Google | Facebook |
|---|---|---|
| Bảng quản trị | [Google Auth Platform](https://console.cloud.google.com/auth/overview) | [Meta for Developers](https://developers.facebook.com/apps/) |
| Tạo ứng dụng | Chọn dự án, thiết lập Branding, Audience, thông tin hỗ trợ và tài khoản thử. Trong Clients tạo OAuth client loại Web application | Tạo hoặc chọn ứng dụng, thêm Facebook Login cho web, thiết lập tên miền và tài khoản thử được phép đăng nhập |
| Địa chỉ trang | `https://game.hoanit.io.vn` | `https://game.hoanit.io.vn/` |
| Địa chỉ nhận kết quả chính xác | `https://game.hoanit.io.vn/identity/oauth/google/callback` | `https://game.hoanit.io.vn/identity/oauth/facebook/callback` |
| Nơi nhập | Authorized redirect URIs | Valid OAuth Redirect URIs. Bật đăng nhập OAuth trên web và khớp chính xác địa chỉ |
| Thông tin cần giữ | Client ID và Client Secret | App ID và App Secret |
| Quyền tối thiểu | `openid`, dùng định danh Google | `public_profile`, dùng mã người dùng trong ứng dụng |

1. Xác nhận chủ sở hữu, địa chỉ hỗ trợ, miền và nhóm thử theo hướng dẫn từng bảng quản trị. Giữ nguyên đường dẫn nhận kết quả ở trên, không thêm dấu gạch chéo cuối.
2. Duyệt và công bố nội dung quyền riêng tư, quy trình yêu cầu xóa dữ liệu, kênh hỗ trợ cùng thông tin ứng dụng thật. Đối chiếu [yêu cầu của Google](https://developers.google.com/identity/protocols/oauth2/production-readiness/policy-compliance) và [hướng dẫn xóa dữ liệu của Meta](https://developers.facebook.com/documentation/development/create-an-app/app-dashboard/data-deletion-callback). Gỡ liên kết chỉ xóa định danh nhà cung cấp tại Mật Hội. Xóa toàn bộ hồ sơ và xử lý nghĩa vụ với ví là quy trình khác.
3. Nhập mã và khóa vào terminal của máy chạy game bằng công cụ bên dưới. Không gửi khóa trong chat, ảnh chụp, tham số dòng lệnh hoặc tệp giao diện.
4. Xác nhận một lần đăng nhập thật bằng tài khoản thuộc nhóm thử. Sau khi đạt, chủ ứng dụng thực hiện các bước xác minh, xét duyệt và chuyển sang công khai theo yêu cầu trên Google hoặc Meta. Nếu đang ở chế độ thử, người ngoài nhóm được phép có thể bị nhà cung cấp từ chối.

## Phần đã chuẩn bị trên máy chủ

Chạy lệnh đầu để xem trạng thái. Chạy lệnh thứ hai hoặc thứ ba khi đã có khóa tương ứng.

```sh
bzn-game-oauth
bzn-game-oauth google
bzn-game-oauth facebook
```

Khi thao tác từ mã nguồn có thể thay `bzn-game-oauth` bằng `python3 deploy/game-hub/oauth.py`. Công cụ yêu cầu người dùng đang vận hành dịch vụ, nhập khóa ẩn, kiểm tra định dạng, lưu tệp riêng với quyền 0600, kiểm tra cổng và cập nhật dịch vụ định danh. Nếu dịch vụ không nhận được cấu hình mới, công cụ khôi phục tệp trước đó. Không tự đổi mã ứng dụng hiện có. Kiểm tra này chưa xác minh khóa có được nhà cung cấp chấp nhận khi đổi mã ủy quyền hay không.

Cấu hình được đọc qua `BZN_ID_GOOGLE_OAUTH_FILE` và `BZN_ID_FACEBOOK_OAUTH_FILE`. Nếu thiếu hoặc sai định dạng ở một nhà cung cấp thì nút của nhà cung cấp đó báo chưa bật. Phương thức tên đăng nhập và mật khẩu vẫn dùng được. Chỉ bật khóa của ứng dụng thử trên môi trường và nhóm thử tương ứng. Dùng ứng dụng riêng khi cần tách môi trường.

## Phần mình chủ động kiểm tra

- Cổng nội bộ, trạng thái định danh, tên miền, đường dẫn nhận kết quả và nội dung web. Không cần nhận hay đọc lại khóa riêng qua chat.
- Kiểm tra tạo hồ sơ OAuth mới không bắt nhập mật khẩu, hủy xác thực, mở lại cùng mã người chơi, gắn phương thức thứ hai và từ chối phương thức đã thuộc người khác.
- Kiểm tra người có mật khẩu vào **Hồ sơ và bảo mật**, chọn **Liên kết**, nhập mật khẩu hiện tại và chọn tài khoản Google hoặc Facebook. Đăng xuất rồi đăng nhập bằng nút đã liên kết phải trở lại đúng mã người chơi.
- Đổi mật khẩu, tạo mã khôi phục, gỡ liên kết và đăng xuất các phiên khác. Chỉ sử dụng tài khoản thử được phép. Khi cần xác minh tài khoản Google hoặc Facebook riêng, chính chủ đăng nhập và xác nhận trên trang của nhà cung cấp.

## Khi gặp lỗi

| Triệu chứng | Kiểm tra |
|---|---|
| Nút ghi chưa bật | Kiểm tra tệp khóa, quyền đọc của dịch vụ và kết quả `bzn-game-oauth`. Tải lại sảnh sau khi cập nhật |
| Nhà cung cấp báo sai địa chỉ nhận kết quả | Đối chiếu đúng HTTPS, tên miền, ứng dụng, đường dẫn và dấu gạch chéo |
| Chỉ tài khoản quản trị đăng nhập được | Kiểm tra nhóm thử, chế độ phát hành và quyền đã được duyệt |
| Xác thực xong nhưng sảnh báo hết hạn | Dùng một thẻ, cho phép cookie của sảnh và thử lại trong 5 phút |
| Thấy đề nghị tạo mới dù đã có tài khoản | Chọn quay lại, đăng nhập tài khoản cũ rồi liên kết trong hồ sơ để giữ ví và lịch sử |
| Liên kết đã thuộc người khác | Chọn đúng tài khoản bên nhà cung cấp. Không tự gộp theo email hoặc chuyển số dư |

Kế hoạch [Firebase Cloud Messaging](../../docs/agile/tasks/FIREBASE-NOTIFICATIONS.md) có bảng phân công riêng. Kích hoạt OAuth không cần Firebase.
