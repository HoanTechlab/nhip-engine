# Vận hành và thử sảnh

## Thử trên máy phát triển

Dùng bộ công cụ của kho, Docker, lệnh `ss` và JDK 25. Từ gốc kho chạy

```bash
pnpm install --frozen-lockfile
pnpm --filter @bzn/web-check demo:lobby
```

Lệnh tôn trọng `JAVA_HOME` hoặc Java sẵn có trên đường dẫn thực thi. Nếu cả hai đều thiếu,
chương trình thử dùng Temurin 25 đã được Gradle cài trong bộ nhớ đệm của người chạy.
Thiết lập này chỉ tồn tại trong tiến trình thử. Khi chưa có JDK, cài JDK 25 và đặt `JAVA_HOME`.

Lệnh kiểm tra các cổng đang lắng nghe rồi dùng cổng động trên loopback. Dùng hai địa chỉ có đuôi
`lobby.html` được in sau khi kiểm tra kết nối. Chương trình dùng hai cổng WebSocket Java, NATS,
PostgreSQL và dữ liệu thử tách biệt. Chỉ môi trường mẫu cấp trực tiếp phiên thử cho hai người chơi 21 và 22.
Dừng bằng Ctrl+C. Không dùng máy chủ thử hoặc mã cấp phiên mẫu làm máy chủ công cộng.

1. Mở địa chỉ của người chơi 21 trên hai thẻ trình duyệt. Khi nhận đủ thông tin hiện diện, sảnh đếm một người trực tuyến.
2. Ở thẻ đầu, vào cả **Ván chung** và **Bộ đếm**. Tăng bộ đếm và xác nhận ví giữ nguyên.
3. Chọn **Chơi 10 VIN** một lần. Cả hai thẻ chuyển từ 1.000 thành 990 VIN khả dụng và 10 VIN đang giữ.
   Số dư XU vẫn bằng 80. Phòng ván chung thủ công dùng để quan sát giữ tiền, không tự kết thúc ván.
4. Vào cùng phòng ở thẻ thứ hai. Gửi tin, kiểm tra phòng kia không nhận. Mỗi tài khoản gửi tối đa
   một tin mỗi giây, mỗi tin tối đa 240 ký tự. Rời phòng dừng nhận tin tại thẻ đó.
5. Dùng **Làm mới** để lấy lại số dư và danh mục. Khung ứng dụng cũng lấy lại khi trở về trang
   và sau mỗi 15 giây khi đã kết nối. Đăng xuất xoá dữ liệu hiển thị, giữ lệnh dở trong kho riêng
   đúng môi trường và tài khoản đến khi đăng nhập lại.

Hai thẻ để quan sát số dư và tin nhắn. Khi thử lệnh tiền, chỉ dùng một thẻ ghi vào cùng kho lệnh chờ.
Môi trường mẫu dùng cổng WebSocket làm một phần tên môi trường lưu trữ. Khi tích hợp, dùng định danh
ổn định của môi trường và kho lưu bền do nền tảng cung cấp.

## Thử ghế, hũ và bàn

- Trong **Bộ đếm**, giữ ghế ở một thẻ, xác nhận từ thẻ thứ hai của cùng người. Trả ghế
  trước khi thử lại. Ghế chưa xác nhận hết hạn sau 15 giây, không trừ tiền.
- Trong **Tức thời**, chơi 10 VIN. Luật thử ghi nhận lựa chọn 2, trả 2 VIN, góp 1 VIN.
  Cả hai thẻ thấy số dư khả dụng giảm ròng 8 VIN. Hũ tăng sau khi ví đã cộng tiền.
- Trong **Đấu trí**, dùng hai địa chỉ riêng cho người 21 và 22. Chọn hai ghế khác nhau.
  Mỗi người xác nhận ký quỹ 20 VIN. Sau khi cả hai đã ngồi, mỗi người chọn đá, giấy hoặc
  kéo trong bốn giây. Giấy thắng đá. Người thắng nhận lại 29 VIN, người còn lại 10 VIN
  và phí là 1 VIN. Hoà hoặc hết hạn khi chưa đủ hai lựa chọn thì mỗi người nhận lại 20 VIN.
  Đóng màn hình không huỷ ván. Vào lại cùng địa chỉ để xem kết quả. Khi chờ đối thủ,
  có thể yêu cầu rời để lấy lại tiền. Phòng hoàn tiền sau 60 giây nếu chưa đủ người.

## Tích hợp ứng dụng

Cấu hình máy chủ định danh với `BZN_ID_WALLET_REGION` và `BZN_ID_WALLET_NATS_URLS`. Tên vùng
phải khớp bên ví. `BZN_ID_STANDALONE=true` bỏ bước mở ví, chỉ dành cho kiểm thử định danh riêng.
Dùng thông tin xác thực NATS riêng, chỉ cho dịch vụ nội bộ xuất bản trên các kênh định danh,
ví, hiện diện và lệnh sảnh. Chỉ cổng đã xác thực gắn mã người chơi và quyền tham gia phòng.

Tải và kiểm chữ ký cấu hình bằng `loadAppConfig` hoặc `verifyAppConfig`. Mã trò trong `games` phải khớp
`room_module.module_id`. Tạo `AppShell` với cấu hình đó, hàm cung cấp mã đăng nhập, môi trường và kho lệnh.
`start()` kết nối và lấy danh mục. `enter(roomId)` trả về đối tượng phòng, với `client` tương ứng
`RoundKit`, `InstantKit`, `StateRoom` hoặc `TableKit`. Các phòng chia sẻ một kết nối. Gọi `leave()` khi rời
một phòng, `onForeground()` khi quay lại ứng dụng và `close()` trước khi đổi tài khoản. Ví dụ dùng
thật nằm ở `client/packages/web-check/page/lobby.ts`. Mẫu cục bộ dùng danh mục cố định.

Tiền là số nguyên theo đơn vị nhỏ nhất. `amount` là số dư còn dùng được, `held` là phần tạm giữ riêng.
Không trừ khoản giữ lần thứ hai. `needsSync` bật khi số dư có thể đã cũ. Quyết định cho phép chi
nằm ở ví. Lệnh tiền dùng UUIDv7 ổn định cho cả lần thử lại và tra kết quả. Gặp quá tải, chờ theo
hướng dẫn của máy chủ. Khi mất phản hồi, giữ nguyên cả mã và nội dung. Gói mạng thực hiện điều này
qua `sendAction`. Không tạo mã mới cho cùng lần nhấn.

## Tạm dừng một phòng

Với bản có bàn hai người, áp dụng đủ lược đồ phòng đến V15 và ví đến V10 trước khi nâng dịch vụ. Dùng kết nối quản trị được phép vào đúng
cơ sở dữ liệu journal. Ví dụ trong psql dưới đây dùng phòng thử 17. Kiểm tra mã phòng, tên module
và phiên bản bằng câu đọc đầu tiên trước khi chọn thay đổi. Mỗi lần cập nhật cần trả về đúng một dòng.

```sql
\set room 17
SELECT room_id, module_id, rules_version, accepting, notice
FROM room_module WHERE room_id = :room;

UPDATE room_module SET accepting = false, notice = 'Đang bảo trì'
WHERE room_id = :room AND accepting RETURNING room_id, accepting, notice;

-- Chỉ mở lại sau khi kiểm tra chủ phòng, nhật ký và các khoản dở.
UPDATE room_module SET accepting = true, notice = ''
WHERE room_id = :room AND NOT accepting RETURNING room_id, accepting, notice;
```

Sảnh hiển thị trạng thái khi đọc lại. Lệnh chơi mới bị chặn tại giao dịch ghi nhật ký. Khoản đã ghi
ý định vẫn có thể được giải quyết. Không xoá lịch sử, đổi cấu hình luật, sửa số dư hay chuyển chủ bằng tay.
Xem `room_faulted` để phân biệt phòng bị cô lập với bảo trì. Không hiển thị chi tiết lỗi nội bộ cho người chơi.

Danh mục dùng phân trang 50 phòng. Số người là số tài khoản khác nhau trên các cổng cùng miền NATS.
Ảnh hiện diện hết hiệu lực sau sáu giây. Con số có thể chậm cập nhật hoặc thấp tạm thời khi mất bản tin.
Không dùng số người trực tuyến để tính tiền, phân quyền hay giữ ghế. Tin nhắn trong khung ứng dụng
chỉ giữ 50 dòng gần nhất trong bộ nhớ cho từng phòng.
