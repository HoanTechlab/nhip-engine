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

## Quản lý sảnh và phòng

Nâng lược đồ phòng đến V20 và ví đến V13 trước khi dùng bản này. V13 cần dừng tiến trình ví cũ sau khi xử lý các lô đã nhận và trước khi nâng cơ sở dữ liệu. Xem [quy trình nâng ví](agile/architecture/decisions/0052-hold-owner.md). Khi vận hành trên nhiều nút, chờ tất cả máy chủ phòng hỗ trợ dấu xác nhận mới trước khi yêu cầu đóng. Dùng vai trò vận hành được cấp quyền thực thi hàm quản lý. Các câu dưới đây minh họa từng bước với phòng thử 17 trong psql. Chỉ thực hiện bước kế tiếp khi điều kiện đã đủ.

```sql
\set room 17
SELECT s.*,m.draining,m.notice FROM engine_room_status s JOIN room_module m USING(room_id)
WHERE room_id=:room;
```

1. Kiểm tra đúng phòng và phiên bản luật. Dừng cấp chỗ và nhận lệnh chơi mới bằng `SELECT bzn_control_room(:room,'DRAIN','Đang bảo trì','Bảo trì theo lịch');`. Phòng đang chơi vẫn xử lý kết quả và hoàn trả. Chạy lại câu đọc trạng thái ở trên để theo dõi.
2. Chờ `seats`, `active_entries` và `pending_hands` về 0, `owner_node` trống. Kiểm tra thêm bằng `SELECT bzn_room_drained(room_id,owner_epoch,last_seq) FROM engine_room_status WHERE room_id=:room;`. Ván thủ công còn giữ tiền cần được chốt qua luật của trò. Chỉ dấu trao chủ thông thường chưa đủ cho phép đóng.
3. Khi điều kiện đã đủ, dùng `SELECT bzn_control_room(:room,'CLOSE','','Đã xử lý xong');`. Phòng đóng không hiện ở sảnh và không được cấp chủ. Nếu còn khoản dở, để tiến trình xử lý tiếp và kiểm tra lại. Không sửa tay quyền chủ.
4. Khi cho chơi trở lại, dùng `SELECT bzn_control_room(:room,'OPEN','','Kết thúc bảo trì');`. Đợi chủ mới có hiệu lực trước khi công bố sẵn sàng. Với phòng thủ công đã trả sạch, chủ mới ghi mở đúng một ván kế tiếp trước khi nhận vé. Có thể dùng OPEN để hủy yêu cầu dừng đang chờ. Khi chưa có xác nhận trả sạch, luật trò chơi vẫn quyết định chốt tiền và mở ván.

## Quản lý người chơi và trò chuyện

Dùng `bzn_control_player` với mã người chơi, hành động và lý do. `REVOKE` chặn quyền chơi của phiên cũ. `SUSPEND` ngăn chơi cả khi đăng nhập mới. `RESTORE` cho phép đăng nhập lại sau mốc khôi phục. Lệnh đã nhận trước khi thu hồi có thể hoàn tất. Việc thu hồi quyền chơi vẫn cho phép xem sảnh và số dư. Tra lịch sử quản lý tại `engine_control_audit`.

Kênh số 0 là sảnh, mã dương là từng phòng. Cấp quyền theo cặp kênh và tài khoản trong `chat_moderator`. Quyền sảnh độc lập với quyền phòng. Chỉ thành viên đã vào phòng mới có thể dùng kênh của phòng đó. Thư viện cung cấp `chat`, `history`, `watchChat` và `moderate`. Hủy theo dõi khi rời kênh, đọc lại lịch sử khi nối lại. Mỗi kênh giữ 50 tin gần nhất, mỗi tài khoản gửi tối đa một tin mỗi giây tính chung các kênh.

Khi dùng `AppShell`, lấy kênh sảnh ở `shell.lobbyChat` và kênh phòng ở `handle.conversation`, với `handle` là kết quả của `shell.enter(id)`. Dùng `messages.get()` trong hàm cập nhật giao diện. `handle.messages` vẫn trỏ tới cùng danh sách. Kênh đã đăng ký nhận tin trực tiếp và tự đọc lịch sử khi sẵn sàng. Nếu chỉ một phòng chưa kết nối lại, kênh của nó đợi phòng đó phục hồi. Rời phòng sẽ hủy đăng ký và xóa tin trong bộ nhớ. Không cần đăng ký nhận tin lần nữa cho mỗi thành phần giao diện.

Danh sách sắp theo mã tin. Trùng mã thì chỉ hiện một lần. Dấu thu hồi có hiệu lực kể cả khi tin gốc hay lịch sử tới sau. Hai trường `moderator` và `muted` phản ánh kết quả đọc lịch sử gần nhất, máy chủ kiểm lại quyền khi có thao tác. Nếu `historyError.get()` có lỗi, các tin trực tiếp vẫn có thể tới nhưng nội dung trước đó có thể thiếu. Kết nối lại sẽ tải lịch sử mới.

Người kiểm duyệt có thể tắt tiếng từ 1 đến 86.400 giây, mở tiếng hoặc thu hồi một tin bằng mã. Ghi lý do từ 1 đến 160 ký tự. Kiểm tra `chat_audit` để tra ai thao tác và `chat_mute` để kiểm thời hạn. Danh sách cụm từ bị chặn nằm trong `chat_blocked_phrase`. Không dùng quyền vận hành ví cho kiểm duyệt.

Khi nhiều yêu cầu cùng đến, sảnh tách hàng xem danh sách, chat và thao tác ghế. Trong cùng một máy, gửi tin, kiểm duyệt và đọc lịch sử cùng kênh giữ thứ tự. Hàng đầy trả `RATE_LIMITED` kèm thời gian chờ. Hết thời gian đợi trả `UNAVAILABLE`. Nếu mất phản hồi, đọc lại lịch sử trước khi gửi lại tin, hoặc dùng lại đúng mã đặt ghế. Xem [giới hạn và cách xử lý](agile/architecture/decisions/0054-lobby-queue-isolation.md).

## Kiểm tra sau thay đổi

Sảnh hiển thị trạng thái khi đọc lại. Lệnh chơi mới bị chặn tại giao dịch ghi nhật ký. Khoản đã ghi
ý định vẫn có thể được giải quyết. Không xoá lịch sử, đổi cấu hình luật, sửa số dư hay chuyển chủ bằng tay.
Xem `room_faulted` để phân biệt phòng bị cô lập với bảo trì. Không hiển thị chi tiết lỗi nội bộ cho người chơi.

Danh mục dùng phân trang 50 phòng. Số người là số tài khoản khác nhau trên các cổng cùng miền NATS.
Ảnh hiện diện hết hiệu lực sau sáu giây. Con số có thể chậm cập nhật hoặc thấp tạm thời khi mất bản tin.
Không dùng số người trực tuyến để tính tiền, phân quyền hay giữ ghế. Khung ứng dụng chỉ hiển thị tối đa 50 tin mới nhất mỗi kênh.
Tính cả dấu thu hồi, mỗi kênh chỉ theo dõi tối đa 100 mã trong bộ nhớ.
