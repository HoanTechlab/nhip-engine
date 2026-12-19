# HUB-3 · Thông báo theo người chơi

**19/12/2026** · [Kiến trúc 0076](../architecture/decisions/0076-notifications.md) · [Hướng dẫn vận hành và cấu hình](../../../deploy/game-hub/NOTIFICATIONS.md)

## Luồng chơi

| Tình huống | Hành vi |
| --- | --- |
| Vào web | Có thể chơi khách như trước. Sảnh báo kết nối và số người trực tuyến. Một tài khoản mở nhiều phiên chỉ được đếm một lần. |
| Đăng nhập | Chuông cạnh tài khoản trong sảnh chung và Gián Điệp. Hiện số tin chưa đọc, từ 100 hiển thị 99+. Không xin quyền thông báo hệ điều hành khi vào trang. |
| Nhấn chuông | Xem lịch sử 30 ngày, 20 tin mỗi trang. Bấm một tin để đánh dấu đã đọc hoặc chọn **Đọc tất cả**. Tin đến sau mốc đang xem vẫn chưa đọc. |
| Mở cài đặt | Chọn âm thanh, rung hoặc không làm phiền cho tài khoản. Chế độ không làm phiền vẫn lưu tin. Tùy chọn nhận nền chỉ áp dụng cho phiên đăng nhập trên máy đó. |
| Đến lượt | Nút đồng hồ trong Gián Điệp điều khiển nhắc lượt riêng của thẻ. Chỉ người thực sự đến lượt và đã bật mới được nhắc. Khách giữ cách nhắc cục bộ. Người đăng nhập dùng cài đặt tài khoản và quyền báo một lần. Khán giả không nhận. |
| Đổi thiết bị, mất mạng | Các phiên đang mở nhận tín hiệu trên kênh riêng. Khi kết nối lại, ứng dụng lấy lại hộp thư và chỉ báo số tin còn thiếu. Nếu phiên bị thu hồi thì ngừng đọc, gỡ đăng ký nền và kiểm tra lại tài khoản. |

## Phân chia theo ưu tiên

- **P0 đã triển khai** gồm trạng thái kết nối, dịch vụ hộp thư chung, kênh WebSocket, chuông, số chưa đọc, lịch sử, đọc riêng hoặc toàn bộ, thiết lập cá nhân và kiểm soát phát trùng. Áp dụng cho đăng nhập mới, đổi mật khẩu, tạo mã khôi phục, liên kết và gỡ liên kết, đăng xuất phiên khác, mời đích danh, mời ra và rời vì không hoạt động. Sao chép một đường dẫn mời chưa xác định người nhận nên không tạo thông báo cho cả sảnh. Không chuyển chat thành tin hộp thư.
- **P1 đã có Web Push** gồm xin quyền sau thao tác, đăng ký có mã hóa tại máy chủ, xử lý nền của trình duyệt, gửi dự phòng khi không có phiên nhận và đi về hộp thư. Hỗ trợ địa chỉ dịch vụ đẩy thuộc Google, Mozilla và Apple theo danh sách cho phép. Không yêu cầu dự án Firebase cho web. Cần nghiệm thu giao tin thật trên thiết bị đã đồng ý. Nếu bị từ chối, hộp thư vẫn hoạt động.
- **P2 đã có phần máy chủ** gồm đăng ký FID (mã cài đặt Firebase) cho Android và iOS, ghép với phiên, chọn một thiết bị, cấu hình thời hạn gửi, bỏ đăng ký bị thu hồi và chuyển qua Firebase Admin. Tắt khi chưa có cấu hình. Chưa có ứng dụng di động tích hợp hoặc kết quả giao nhận thật. Không coi phản hồi chấp nhận từ nhà cung cấp là bằng chứng người chơi đã xem.

## Trách nhiệm còn lại

| Chủ thể | Phần việc |
| --- | --- |
| Engine và web | Tự lo khóa Web Push, xử lý nền, mẫu tin chung không chứa bí mật, xác thực, đồng bộ, lọc trùng và dọn dữ liệu. Không cần chủ dự án đổi DNS hoặc mở thêm cổng. |
| Người chơi | Tự chọn **Thông báo nền trên máy này** và cho phép khi muốn nhận. Sau khi đăng xuất cần bật lại cho phiên mới. Trên iOS hoặc iPadOS, dùng [ứng dụng web trên màn hình chính](https://webkit.org/blog/13878/web-push-for-web-apps-on-ios-and-ipados/). |
| Chủ dự án di động | Khi có ứng dụng, tạo dự án thử và thật trong [Firebase Console](https://console.firebase.google.com/), thêm đúng định danh gói Android, iOS, cấp quyền gửi, cấu hình APNs của Apple, đặt bí mật máy chủ trong vùng riêng. Chốt nội dung xin phép và thử khi khóa máy. Không gửi khóa qua trò chuyện. |
| Kỹ thuật di động | Tích hợp SDK, đăng ký lại FID khi thay đổi, đồng bộ tùy chọn và phiên, tạo kênh âm thanh Android, mở đúng hộp thư và xác nhận phiên khi bấm. Thử nhiều thiết bị thực trước khi mở rộng. |

## Kiểm tra và giới hạn

- Kiểm thử PostgreSQL và NATS thật trong cụm tạm. Bao gồm chủ hộp thư, đăng xuất, đổi người, lệnh lặp, phân trang, dọn lịch sử, cùng nhận quyền phát ở hai tiến trình, một người nhận lời mời hai lần, kênh dự phòng khi phiên web không xác nhận và gỡ thiết bị.
- Kiểm thử hai ngữ cảnh Chromium độc lập cho sảnh và game. Ghi nhận số lần gọi rung bằng thiết bị mô phỏng. Thử mất mạng, đọc một hoặc tất cả, cài đặt yên lặng, phiên mới. Hành vi phần cứng còn phụ thuộc trình duyệt và hệ điều hành.
- Kiểm thử bộ gửi tạo yêu cầu Web Push mã hóa thật, bộ nhận Firebase mô phỏng và không gọi dịch vụ ngoài khi chạy thử tự động. Không có thông báo quảng bá.
- Việc còn lại gồm thử giao qua nhà cung cấp thật, kiểm thử tải bền riêng cho lượng thông báo lớn, nhắc chủ khi mọi người sẵn sàng bằng kênh riêng và hoàn thiện lưu bền nguồn sự kiện phòng. Không gửi nhắc lượt hay chốt ván ra ngoài khi không xác thực được trạng thái hiện hành.

## Kết quả ngày 19/12/2026

- Đạt bản dựng Gradle, gồm 16 kiểm thử định danh. Một lần thử chuyển sang nút dự phòng quá hạn khi đang chạy đồng thời nhiều bộ. Chạy lại bản dựng độc lập đạt với ngưỡng chờ gốc.
- Đạt kiểm tra định dạng, kiểu dữ liệu, 167 kiểm thử thư viện và giao diện, 3 kiểm thử bộ gửi, kiểm tra cú pháp và tương thích giao thức. Hai ứng dụng web đóng gói thành công.
- Cụm HTTPS tạm đạt 4 kịch bản Chromium, gồm hai phiên trên sảnh và trong game. Thử quyền bằng mô phỏng ở trình duyệt, đăng ký trình xử lý nền thật với chứng chỉ của cụm thử. Thử riêng thông báo chờ người nhận ngoài trang qua một bộ nhận cục bộ, xác nhận ứng dụng không nhận quyền báo lần nữa. Thử thêm trường hợp trình duyệt chặn quyền mà hộp thư vẫn hoạt động.
- Đã sao lưu và kiểm tra danh mục bản sao trước khi nâng cấp. Bản phát hành `20261219-095409-notifications` đã áp dụng V5 và V6, giữ nguyên dịch vụ phòng và cổng kết nối. Đối chiếu trang, tệp ứng dụng và trình xử lý nền qua tên miền công khai. Đã kiểm tra từ chối yêu cầu thiếu phiên và nguồn lạ. Hai khách vào được cùng phòng riêng qua vé mời và đã rời phòng sau thử. Không tạo tài khoản kiểm thử trên dịch vụ công khai.
