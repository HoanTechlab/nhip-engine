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

Dùng các bản di trú đi cùng mã nguồn. Phòng có chủ cần lược đồ phòng V23 và phiên khách cần lược đồ định danh V2. V13 cần dừng tiến trình ví cũ sau khi xử lý các lô đã nhận và trước khi nâng cơ sở dữ liệu. Xem [quy trình nâng ví](agile/architecture/decisions/0052-hold-owner.md). Khi vận hành trên nhiều nút, chờ tất cả máy chủ phòng hỗ trợ dấu xác nhận mới trước khi yêu cầu đóng. Dùng vai trò vận hành được cấp quyền thực thi hàm quản lý. Các câu dưới đây minh họa từng bước với phòng thử 17 trong psql. Chỉ thực hiện bước kế tiếp khi điều kiện đã đủ.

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

## Phòng có chủ

Cấp một số phòng trống từ danh mục đã đăng ký bộ luật. Mỗi lần nhóm mới mở phòng sẽ có mã nhóm mới. Số phòng đại diện cho tài nguyên máy chủ, còn số trận tăng xuyên suốt các nhóm. Phòng cũ giữ nguyên cách hoạt động cho tới khi người vận hành bật tính năng.

### Cấu hình

Dùng quy trình nâng lược đồ phòng của dự án trước khi khởi động bản dịch vụ mới. Nâng cả các cổng kết nối, nút phòng và thư viện ứng dụng trước khi cho người chơi vào phòng có chủ. Chỉ chạy ví dụ SQL trên kho phòng thử biệt lập. Thay 801 bằng mã phòng đã cấp cho luật dạng `StateRules` chưa có ghế. Khi đã có ghế thì bỏ câu lệnh tạo ghế. Đảm bảo phòng trống và chưa mở cho người chơi trong lúc cấp.

```sql
BEGIN;
INSERT INTO room_seating(room_id,capacity,hold_ms) VALUES (801,8,15000);
SELECT bzn_enable_hosted(801,300);
COMMIT;
```

- Đối số thứ hai tính bằng giây, từ 1 đến 86.400. Giá trị mặc định là 300. Thay đổi `hosted_room.idle_seconds` áp dụng khi gia hạn lần tới. Thời gian tính trên máy chủ. Ghế trống và phòng trống là hai trạng thái khác nhau.
- Với phòng xếp hạng, dùng `SELECT bzn_enable_hosted(802,300,'S1')` khi cấp một phòng trống khác có luật `StateRules.Scored`. Chỉ tài khoản được tham dự. Phòng công khai, tắt mời đích danh và liên kết. Bảng xếp hạng cộng điểm do luật trả về, tách theo mã trò, phiên bản luật và mùa. Đọc 50 vị trí đầu bằng `standings()`. Việc ghép theo trình độ còn nằm trong kế hoạch.
- Bàn tiền cần cấu hình `duel_table` hai ghế và bộ luật `TableRules` trước khi bật. Dùng `SeatClient` và `TableKit` xác nhận mức tham gia, giữ ghế và mua chỗ. Khi đủ hai khoản ký quỹ, máy chủ bắt đầu trận. Không đặt mùa cho bàn tiền.
- Phiên khách tắt mặc định. Để thử, bật `BZN_ID_ALLOW_GUESTS=true` ở dịch vụ định danh. Gọi `await identity.guest()` trên một `WebIdentity` riêng trước khi tạo kết nối. Dùng `getToken: identity.getToken`. Máy chủ cấp mã dùng trong một giờ, không tạo ví và không đặt cookie. Hết phiên phải xin phiên mới. Với ứng dụng chỉ chơi vui, đặt `wallet: false` trong `ConnectionOptions` để tài khoản thường cũng bỏ đồng bộ số dư. Cấu hình này chỉ thay đổi đồng bộ tự động và đọc số dư. Quyền truy cập do máy chủ quyết định.
- Các số tài khoản từ 2 mũ 62 trở lên trong miền số nguyên 64 bit có dấu được dành cho khách. Kiểm tra nguồn cấp danh tính bên ngoài trước khi tích hợp. Giới hạn tần suất cấp phiên ở lớp tiếp nhận yêu cầu khi mở dịch vụ ra mạng.

### Tạo, mời và chơi

Chọn một mục có `hosted` bật và `occupied` tắt từ `Lobby.list()`. Làm mới danh sách khi nhóm khác tạo trước. Ví dụ dùng hai kết nối đã xác thực của hai người khác nhau. Thay địa chỉ ứng dụng bằng địa chỉ được tin cậy.

```ts
import { HostedRoom, invitationLink, parseInvitationLink } from "@bzn/net";
import { RoomRole } from "@bzn/protocol";

const host = new HostedRoom(firstConnection, 801n);
const opened = await host.create("An", true);
const invitation = await host.invite(0n, RoomRole.PLAYER);
const link = invitationLink("https://example.org/play", invitation);

const ticket = parseInvitationLink(link);
const peer = new HostedRoom(secondConnection, BigInt(ticket.roomId));
await peer.accept(ticket, "Bình");
await host.takeSeat(0);
await peer.takeSeat(1);
await host.ready();
await peer.ready();
const game = await host.start(opened.lastMatch);
const proposal = await host.propose(game.lastMatch, "RESTART");
if (proposal.vote) await peer.vote(game.lastMatch, proposal.vote.voteId, true);
```

Nếu dùng `AppShell`, gọi `await shell.enter(801n, { action: "create", nickname: "An", inviteOnly: true })` và lấy `hosted` từ kết quả. Chọn `action: "enter"` kèm `nickname` và `role` cho phòng công khai hoặc `action: "accept"` kèm `ticket` và `nickname` cho người nhận lời mời. Đăng ký `shell.onInvitation` để nhận lời mời trực tiếp. Khi hết hạn, khung ứng dụng đóng phòng và hủy đăng ký chat. Dùng `hosted.play` cho lệnh có mã trận, còn `client` dạng `TableKit` dành cho bàn có tiền.

Liên kết dùng một lần trong 15 phút. Khóa nằm sau dấu `#` và cơ sở dữ liệu chỉ giữ mã băm. Không ghi liên kết vào nhật ký, xóa đoạn chứa khóa khỏi thanh địa chỉ sau khi đọc. Có thể thu hồi bằng `host.revoke(invitation.invitationId)`. Mời trực tiếp qua `host.invite(userId, RoomRole.OBSERVER)` và nhận bằng `HostedRoom.onInvitation(connection, callback)`. Khách quan sát không chiếm ghế, không hành động, không bỏ phiếu và chỉ đọc chat phòng. Chủ có thể chuyển quyền quản lý bằng `transfer(userId)`. Quyền điều hành độc lập quyền thi đấu.

| Nhu cầu | Cách xử lý |
| --- | --- |
| Theo dõi phòng | Lấy `view()` sau khi vào và khi kết nối lại. Dùng `onChange` để biết lúc cần đọc lại. Một thông báo có thể gom nhiều thay đổi. |
| Còn đang theo dõi | Đọc `idleDeadlineMs` của chính mình. Sau khi người dùng bấm xác nhận mới gọi `stay()`. Không gọi định kỳ. |
| Hết hạn hoặc được mời ra | Bắt `connection.on("roomRemoved", callback)` và quay lại sảnh. Lý do có thể là `IDLE`, `KICK`, `SCHEDULED` hoặc `EXIT` trên thiết bị khác. Đọc lại chủ từ `(await room.view()).host` sau khi thành viên thay đổi. |
| Mời ra | Trước trận gọi `kick(userId, lastMatch)`. Trong trận dùng `schedule(userId, lastMatch)`. Truyền đối số thứ ba là `false` để hủy lịch. Máy chủ từ chối số trận cũ. |
| Điều khiển trận | `propose(lastMatch, "STOP")` hoặc `"RESTART"` tính luôn phiếu của người đề xuất. Mỗi người thi đấu chỉ có một phiếu. Cần đồng thuận trong 30 giây hoặc trước hạn khóa ván nếu sớm hơn. Phiếu chống hoặc hết giờ giữ nguyên trận. |
| Gửi lệnh luật | `play(match, version, actionId, command, payload)` với mã UUIDv7. Khi mất phản hồi, dùng đúng mã và nội dung cũ. Lệnh mới cho trận cũ không có hiệu lực. |
| Tra cứu | `history()` trả tối đa ba trận đã tham gia trong phòng. Đưa số trận nhỏ nhất vào `history(before)` để lấy trang tiếp. Không phát lại trạng thái kín cho khán giả. |
| Quay lại sau khi hết hạn | Người trong danh sách trận đang chơi có thể gọi `enter(nickname)` để nhận lần tham gia mới. Lệnh này không tự lấy lại quyền chủ. Khi tất cả người chơi rời trận không tiền, hệ thống chờ thêm một chu kỳ rồi đánh dấu bỏ dở. Bàn tiền tiếp tục theo hạn của luật và đường quyết toán. |

Xem [quy tắc chi tiết](agile/architecture/decisions/0062-hosted-rooms.md) và [các kịch bản đã chạy](agile/sprints/ENGINE-HOSTED-2026-12-16.md).

## Kiểm tra sau thay đổi

Sảnh hiển thị trạng thái khi đọc lại. Lệnh chơi mới bị chặn tại giao dịch ghi nhật ký. Khoản đã ghi
ý định vẫn có thể được giải quyết. Không xoá lịch sử, đổi cấu hình luật, sửa số dư hay chuyển chủ bằng tay.
Xem `room_faulted` để phân biệt phòng bị cô lập với bảo trì. Không hiển thị chi tiết lỗi nội bộ cho người chơi.

Danh mục dùng phân trang 50 phòng. Số người là số tài khoản khác nhau trên các cổng cùng miền NATS.
Ảnh hiện diện hết hiệu lực sau sáu giây. Con số có thể chậm cập nhật hoặc thấp tạm thời khi mất bản tin.
Không dùng số người trực tuyến để tính tiền, phân quyền hay giữ ghế. Khung ứng dụng chỉ hiển thị tối đa 50 tin mới nhất mỗi kênh.
Tính cả dấu thu hồi, mỗi kênh chỉ theo dõi tối đa 100 mã trong bộ nhớ.
