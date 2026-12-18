# Kế hoạch thông báo Firebase cho Mật Hội

**19/12/2026 · Đang lên kế hoạch.** Chưa cài Firebase vào trang, chưa xin quyền thông báo và chưa gửi thông báo thật. Tài khoản vẫn do engine quản lý. Firebase Cloud Messaging (FCM) đảm nhiệm chuyển thông báo tới thiết bị. Đăng nhập Google không đồng nghĩa với cấp quyền nhận thông báo.

## Ai làm gì

| Thứ tự | Người phụ trách | Đầu ra và điều kiện xong |
|---|---|---|
| 1 | Mình chủ động | Định nghĩa sự kiện, danh sách người nhận, hạn gửi, mẫu nội dung, lựa chọn tắt/mở, nhật ký tối thiểu và bộ giả lập gửi. Có thể xây dựng và kiểm thử trước khi có khóa. |
| 2 | Bạn, chủ dự án | Tạo hoặc chọn dự án [Firebase](https://console.firebase.google.com/) cho thử nghiệm và vận hành, thêm ứng dụng web, xác nhận tên miền. Vào Project settings, Cloud Messaging để kiểm tra API và tạo cặp khóa Web Push (VAPID). Cung cấp cấu hình web cùng khóa VAPID công khai cho đúng môi trường. |
| 3 | Bạn, quản trị Google Cloud | Cấp quyền gửi FCM cho danh tính dịch vụ của máy chủ trong đúng dự án. Ưu tiên thông tin xác thực ngắn hạn. Nếu phải dùng tệp khóa, đặt tệp trực tiếp vào vùng bí mật của máy chủ, giới hạn quyền đọc. Không gửi khóa riêng qua trò chuyện, không đưa vào mã web. |
| 4 | Mình chủ động | Viết bộ kết nối FCM, lưu đăng ký thiết bị, xử lý chạy nền, cài đặt thông báo, bảo vệ bí mật, giới hạn gửi, thống kê và công tắc tắt. Kiểm chứng nhận thật với thiết bị đã đồng ý trong dự án thử. |
| 5 | Bạn | Duyệt câu chữ về quyền riêng tư, mục đích và khoảng lưu dữ liệu. Tự bấm cho phép trên điện thoại dùng thử và kiểm tra một lời mời khi khóa màn hình. Đây là quyền của người dùng cuối. |
| 6 | Mình chủ động | Triển khai theo nhóm thử được chọn, đối chiếu người nhận, hạn, số lần trùng và tải. Mở rộng sau khi đạt tiêu chí bên dưới. Giữ phương án tắt riêng thông báo ngoài ứng dụng. |

Xem [điều kiện web và VAPID](https://firebase.google.com/docs/cloud-messaging/web/get-started) cùng [xác thực gửi phía máy chủ](https://firebase.google.com/docs/cloud-messaging/send/v1-api). Khóa đăng nhập Google và khóa gửi thông báo có mục đích, quyền và vòng đời riêng.

## Hành vi theo nhu cầu người chơi

| Sự kiện | Điều kiện nhận | Hạn và hành động khi bấm |
|---|---|---|
| Lời mời phòng | Chỉ tài khoản được mời, còn quyền tham gia, không chặn người mời | Tối đa 5 phút và không muộn hơn hạn vé. Mở lời mời để xác nhận, kiểm tra lại phòng và số ghế |
| Đến lượt | Chỉ đúng người đang chơi, đã bật nhắc lượt, chưa thao tác. Loại khán giả và người đã rời. Ưu tiên phiên đang chơi | Hạn ngắn hơn thời gian còn lại. Bỏ nếu lượt đã hết. Mở phòng, lấy trạng thái hiện tại, không tự thực hiện hành động |
| Đủ người sẵn sàng | Chỉ chủ phòng hiện tại. Hủy khi đổi chủ, có người hủy sẵn sàng hoặc ván đã bắt đầu | Hết hiệu lực theo hạn 45 giây của phòng. Không gửi lại cho chủ cũ |
| Bạn bè, nhắc tên | Đợt sau, theo lựa chọn từng nhóm và danh sách chặn | Gom thông báo theo cuộc trò chuyện. Không đẩy từng tin của sảnh chung |
| Tài khoản và ví | Đợt sau, ưu tiên cảnh báo thay đổi cách đăng nhập. Ngữ cảnh nhạy cảm chỉ xem sau xác thực lại | Mở trang bảo mật hoặc lịch sử. Không chứa số dư, mã xác minh, mã khôi phục hoặc nội dung riêng tư |
| Tin quảng bá | Tắt mặc định. Chỉ triển khai sau khi có đồng ý riêng và cơ chế hủy | Tôn trọng giờ yên lặng, múi giờ và giới hạn tần suất |

1. Người mới vẫn vào sảnh và chơi khi chưa cấp quyền. Chỉ hiện lời giải thích khi họ chọn **Nhận lời mời** hoặc **Nhắc khi đến lượt**. Chỉ gọi hộp xin quyền trình duyệt sau thao tác đồng ý. Khi bị từ chối, giữ thông báo trong trang và chỉ cách bật lại.
2. Khi trang đang mở, ưu tiên sự kiện trực tiếp của engine qua WebSocket. Nếu đúng phiên đang thao tác đã xác nhận, bỏ bản đẩy cho cùng sự kiện. Khi trang chạy nền, chọn một thiết bị chơi phù hợp và dùng tiến trình nền của trình duyệt để hiển thị. Tránh cả trình duyệt và mã ứng dụng cùng hiển thị một lần gửi. Rung phụ thuộc thiết bị và cài đặt hệ điều hành.
3. Người chơi quản lý từng loại thông báo và từng thiết bị trong hồ sơ. Khách chỉ nhận trong phiên. Đăng xuất, đổi người, thu hồi phiên hoặc tắt quyền phải gỡ liên kết cũ. Một người có thể có nhiều thiết bị. Một lượt cài đặt chỉ thuộc một người hoạt động tại một thời điểm.
4. Nút mở thông báo tra cứu mã sự kiện trên máy chủ sau khi xác thực. Đối chiếu lại tài khoản, tư cách thành viên, trạng thái phòng, mã ván và lượt. Nếu hết hạn, báo ngắn gọn và quay lại sảnh. Không chuyển vé mời, thẻ vai, từ khóa bí mật hoặc đường dẫn tùy ý qua thông báo.

## Thiết kế triển khai và kiểm thử

- Engine ghi sự kiện sau khi thay đổi nghiệp vụ đã được chốt, có mã sự kiện bền và hạn tuyệt đối. Tiến trình gửi riêng nhận việc từ hàng đợi bền. Không chặn vòng lặp phòng, lệnh ví hay luồng thoại để chờ Firebase. Không dùng kênh phát chung cho dữ liệu cá nhân.
- Lưu định danh cài đặt, người sở hữu, phiên, phiên bản liên kết, quyền theo loại, thời điểm hoạt động, dự án và phiên bản bộ thư viện. Dữ liệu định tuyến được bảo vệ và không xuất ra nhật ký. Kiểm tra cơ chế đăng ký mà phiên bản SDK web thực tế hỗ trợ, bao gồm chuyển đổi từ token đăng ký sang Firebase Installation ID theo [hướng dẫn quản lý đăng ký](https://firebase.google.com/docs/cloud-messaging/manage-tokens). Không dùng mã thiết bị làm mã người chơi.
- Ràng buộc duy nhất theo sự kiện, người nhận, phiên bản cài đặt và kênh. Kiểm quyền ngay trước lúc gửi. Thu hồi đăng ký không còn hợp lệ, thử lại lỗi tạm thời có giãn cách trong hạn. Gắn hạn gửi theo [thời gian tồn tại thông báo](https://firebase.google.com/docs/cloud-messaging/customize-messages/setting-message-lifespan). Kiểm tra trùng và hạn lần nữa ở thiết bị. Phân biệt đã tiếp nhận, đã hiển thị, đã bấm và đã quay lại phòng. FCM chấp nhận yêu cầu chưa chứng minh người chơi đã thấy.
- Phục vụ tệp xử lý nền tại gốc tên miền qua HTTPS, thu hẹp quyền truy cập mạng và không lưu đệm phản hồi định danh. Kiểm tra [nhận tin khi ứng dụng ở nền](https://firebase.google.com/docs/cloud-messaging/js/receive), Android, máy tính, trình duyệt không hỗ trợ và [ứng dụng trên màn hình chính iOS/iPadOS](https://webkit.org/blog/13878/web-push-for-web-apps-on-ios-and-ipados/).
- Nghiệm thu với 12 người, có khán giả, hai thẻ và hai thiết bị cho một tài khoản. Chỉ người đến lượt được nhắc. Đổi lượt, đổi chủ, từ chối quyền, bật giờ yên lặng, đổi người trên máy chung và đăng xuất khi còn việc chờ đều phải an toàn. Thử gửi lặp, mất mạng, thiết bị ngoại tuyến vượt hạn và FCM không khả dụng.
- Chạy tải hỗn hợp nhiều phòng với dịch vụ gửi giả, đối chiếu thời gian xử lý phòng trước và sau. Không gửi hàng loạt đến thiết bị thật khi thử tải. Điều kiện dừng mở rộng gồm gửi sai người, lộ dữ liệu, gửi trùng đã xác nhận hoặc ảnh hưởng vòng lặp phòng. Tắt bộ gửi, bỏ sự kiện quá hạn và giữ kênh trong game.
