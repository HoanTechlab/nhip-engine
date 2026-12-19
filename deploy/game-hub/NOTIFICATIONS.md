# Thông báo tại sảnh và trong game

[Quyết định kiến trúc](../../docs/agile/architecture/decisions/0076-notifications.md) · [Nghiệm thu và phần việc của chủ ứng dụng](../../docs/agile/tasks/FIREBASE-NOTIFICATIONS.md)

## Cập nhật

1. Kiểm tra cổng và dịch vụ theo [hướng dẫn triển khai](README.md). Dùng lại cổng của web, dịch vụ định danh, cổng WebSocket, PostgreSQL và NATS. Sao lưu kho định danh và xác minh danh mục bản sao. Không thay khóa tài khoản hoặc khởi động lại cụm phòng.
2. Chạy các bộ kiểm tra chuẩn cùng `pnpm proto:breaking`. Đóng gói dịch vụ định danh và hai trang như quy trình chung. Web cần cả `www/notify-sw.js` ở gốc. Cập nhật mẫu cấu hình Nginx và `service.sh`. Kiểm tra cấu hình trước khi chuyển bản.
3. Khi khởi động dịch vụ định danh, Flyway tự áp dụng [V5](../../server/services/identity/src/main/resources/db/identity/V5__notifications.sql) và [V6](../../server/services/identity/src/main/resources/db/identity/V6__push_devices.sql). V5 bổ sung hộp thư, tùy chọn và hàng đợi. V6 bổ sung đăng ký đẩy gắn với phiên và gỡ đăng ký khi thu hồi.
4. Khi các phòng trống, chuyển bản, kiểm tra tiến trình, cổng, tình trạng sẵn sàng và quyền truy cập API. Đảm bảo truy vấn không có phiên bị từ chối, nguồn lạ bị chặn. Chạy kiểm tra trình duyệt riêng với hai phiên, sau đó thử trang công khai bằng khách.
5. Khi cần quay lui, dừng kênh nền, chuyển về bộ web và định danh trước rồi kiểm tra lại. Giữ nguyên dữ liệu và khóa trong vùng riêng. Phần nâng cấp chỉ thêm cấu trúc. Không ghi đè cơ sở dữ liệu đang nhận giao dịch bằng bản sao cũ.

## Web Push tùy chọn

Chuông hoạt động khi chỉ có WebSocket. Để bật kênh nền, tạo thư mục `push` trong bản phát hành từ gói `@bzn/push` và dùng Node theo phiên bản của dự án. Chạy từ gốc kho với `RELEASE` chỉ bản mới, `BZN_STATE` là vùng bí mật và `ORIGIN` là nguồn HTTPS của trang. Không để thư mục `push` dưới `www`.

```bash
pnpm --filter @bzn/push deploy --legacy --prod "$RELEASE/push"
install -m 700 "$(command -v node)" "$RELEASE/push/node"
if test ! -e "$BZN_STATE/push.json"; then
  "$RELEASE/push/node" "$RELEASE/push/send.mjs" init "$ORIGIN" "$BZN_STATE/push.json"
fi
```

Tệp `push.json` chỉ chủ dịch vụ được đọc, chứa cặp khóa VAPID xác thực máy chủ gửi và khóa riêng để mã hóa địa chỉ thiết bị. Khởi tạo không ghi đè. Giữ tệp qua các lần phát hành. Chỉ khóa VAPID công khai đi tới trình duyệt. Khi thiếu tệp hoặc bộ gửi, kênh nền tắt. Để tắt có chủ đích, bỏ cấu hình `BZN_ID_PUSH_FILE` trong bản chạy và khởi động lại dịch vụ định danh theo quy trình chung.

- `account/notifications` là tuyến POST cùng nguồn bên trong API định danh. Luôn gửi `owner` dạng chuỗi để phát hiện chuyển tài khoản và `action` chọn lệnh. Quyền lấy từ phiên đã xác thực. Không dùng mã người nhận trong yêu cầu để định tuyến.
- `list` nhận `before` tùy chọn. `read`, `readAll`, `claim` nhận `id` dạng chuỗi. `set` nhận `name` thuộc `quiet`, `sound`, `vibration` và `value` dạng chuỗi boolean. `turn` nhận khóa lượt do ứng dụng lấy từ màn chơi. Lệnh này chỉ được dùng để chống nhắc trùng cho chính phiên chơi.
- `device`, `subscribe`, `unsubscribe` nhận `platform`. Với `web`, đăng ký gửi thêm `endpoint`, `auth`, `p256dh` từ [PushManager](https://developer.mozilla.org/en-US/docs/Web/API/PushManager/subscribe). Địa chỉ bị giới hạn cả ở đầu vào lẫn bộ gửi. Chỉ bấm bật mới xin quyền. Nếu đã chặn, hộp thư vẫn dùng được. Thông báo hệ điều hành chỉ mở lại sảnh với tùy chọn mở hộp thư.
- Gửi qua [web-push](https://github.com/web-push-libs/web-push) với thời hạn tối đa 30 giây, không quá mốc hết hạn. Lỗi đăng ký không còn tồn tại làm mất liên kết cũ. Khi không chắc nhà cung cấp đã nhận, không tự gửi lần thứ hai. Không lưu dữ liệu định tuyến trong nhật ký.

## Firebase cho Android và iOS

Bật riêng sau khi có ứng dụng thật. Chủ dự án đặt tệp thông tin xác thực dịch vụ có quyền gửi tối thiểu vào `firebase.json` trong vùng riêng, quyền 0600. Tách dự án thử khỏi dự án thật. Không sử dụng khóa đăng nhập Google thay cho dữ liệu này. Cần cấu hình APNs để giao tới iOS.

Ứng dụng dùng phiên đăng nhập hợp lệ, gửi lệnh đăng ký với `platform` là `android` hoặc `ios` và `fid` là [mã cài đặt đang hoạt động](https://firebase.google.com/docs/cloud-messaging/manage-tokens). Đồng bộ lại khi đăng nhập, FID thay đổi hoặc thu hồi cấp quyền. Bộ gửi dùng [Firebase Admin SDK](https://firebase.google.com/docs/cloud-messaging/send/admin-sdk). Trên Android tạo bốn kênh `inbox_00`, `inbox_01`, `inbox_10`, `inbox_11` theo hai cờ âm thanh và rung. Khi bấm thông báo, kiểm tra phiên và mở hộp thư, không tự thực hiện thao tác trò chơi.

## Thử mà không gửi ra ngoài

Chạy `pnpm --filter @bzn/push test`, các kiểm thử dịch vụ định danh và trình duyệt như [hướng dẫn chung](README.md). Kiểm thử quyền bật nền dùng biến `BZN_QA_PUSH_SINK=1` chỉ ở cụm HTTPS tạm có bộ nhận giả. Nếu dùng chứng chỉ tự ký, `BZN_QA_LOCAL_SPKI` chứa mã băm SHA-256 ở dạng Base64 của khóa công khai chứng chỉ thử. Kịch bản chỉ chấp nhận máy chủ cục bộ. Không dùng cấu hình hoặc thiết bị thật trong kiểm thử tự động.
