# Bộ công cụ thử Nhip Engine

Bản nội bộ cho JDK 25 và Node 24.11 trở lên. Dùng Bash, GNU tar, pnpm 12.26 và TypeScript 7.0.2.
Bản đóng gói tách thư viện công khai viết luật, chương trình máy chủ cụm và chín thư viện máy khách.
Danh mục `manifest.json` ghi tên, phiên bản, phụ thuộc trực tiếp và dải giao thức. Đối chiếu danh mục
với nguồn tin cậy trước khi chạy mã. Băm kiểm nội dung trong gói chưa thay thế chữ ký phát hành.

Gói `@bzn/voice` cung cấp [thoại trong phòng](VOICE.md). Ứng dụng web nhận trạng thái từ engine, tự chọn cách hiển thị, còn thư viện quản lý WebRTC, mic và loa.

## Thử với thư mục vừa giải nén

Chạy trong thư mục có `SHA256SUMS`. Thử Java không cần kết nối mạng hoặc cơ sở dữ liệu.
Gói ghi phiên bản pnpm của dự án trong `package.json`. Với Corepack, kiểm `pnpm --version` ngay trong thư mục giải nén. Nếu chạy ngoại tuyến, cần có sẵn pnpm đúng phiên bản và bộ nhớ đệm của các thư viện ngoài.

```bash
sha256sum -c SHA256SUMS
bash example/build.sh bzn-archetypes-*.jar local
```

Ví dụ tạo ba gói độc lập, nạp bằng ServiceLoader và kiểm qua cùng giao diện công khai.
Gói `local/signals.jar` kiểm chuyển đèn số 2. Gói `local/high-choice.jar` dùng `TableRules`
để so hai mã riêng, mã lớn hơn thắng. Phép kiểm xác nhận cả hai hướng thắng và trường hợp hoà.
Gói `local/word-chain.jar` kiểm Nối Từ với hai và bốn người, sai lượt, sai dấu, lặp từ, hết hạn và nạp lại luật sau từng bước.
Để viết luật khác, đổi tên module, trạng thái đầu, cách nhận lệnh, phản hồi và phép kiểm
trong `example/SignalModule.java` và `example/Probe.java`. Mỗi phòng có một trạng thái. Không dùng
lớp từ bản cài máy chủ khi biên dịch module. Chọn tên bền và tăng phiên bản nếu thay nội dung gói.

```bash
pnpm install --frozen-lockfile --ignore-scripts
tsc --ignoreConfig --module NodeNext --target es2023 --strict --outDir local/app example/client.mts
node local/app/client.mjs
```

Dùng `--offline` nếu đã lưu sẵn protobuf. Các thư viện nội bộ lấy từ tệp nén cạnh danh mục.
Ví dụ TypeScript kiểm giao diện lúc khởi động. Truyền kết nối đã xác thực, phòng, mã UUIDv7
và vị trí đèn vào `toggle` để gửi lệnh. Mã lệnh tiền và lệnh trạng thái phải được giữ khi gửi lại.

## Máy chủ thử

Giải nén `cell-*.tgz` vào thư mục mới. Dùng cơ sở dữ liệu PostgreSQL và NATS dành riêng cho thử nghiệm.
Kiểm tra dịch vụ và cổng trước khi chạy. Cấu hình các biến `BZN_ROOM_DB_URL`, `BZN_ROOM_DB_USER`,
`BZN_ROOM_DB_PASSWORD_FILE`, `BZN_ROOM_NATS_URLS`, `BZN_ROOM_REGION`, `BZN_ROOM_CELL` và `BZN_ROOM_NODE`.
Cần có đầu mối kiểm tra sức khoẻ NATS của cụm. Ví dụ sau dành cho một phòng không dùng tiền.

```bash
export BZN_ROOM_BINDINGS=12:signals:0
java -cp 'cell/lib/*:local/signals.jar' bzn.cell.WalletMain room-migrate
java -cp 'cell/lib/*:local/signals.jar' bzn.cell.WalletMain room
```

Bản cài phòng không kèm dịch vụ cấp phiên hoặc cổng WebSocket. Trong repo, dùng
`./gradlew :server:services:cell:test --tests '*BaseDistributionTest'` để tự dựng máy thử trên
loopback, kiểm cả bản cài trống và bản có module ngoài. Lệnh dọn môi trường sau khi kiểm.

## Mẫu Nối Từ dùng lại phòng có chủ

`example/WordChainModule.java` dùng `StateRules.Timed` để khai báo lượt 30 giây. Danh sách người và từ đã dùng nằm trong trạng thái phòng. Phần công khai chỉ chứa các từ đã nối, mỗi từ trên một dòng. Bản 2 hỗ trợ đồng hồ chờ chủ và thêm “trời mưa”. Ván mở bằng bản 1 vẫn dùng đúng bảy cụm cũ khi đọc lại. Nếu sửa từ điển, tăng phiên bản và chỉ mở trên phòng trống đã kiểm tương thích.

1. Với cơ sở dữ liệu thử, dùng `14:word-chain:0` và thêm `local/word-chain.jar` vào đường dẫn nạp của cả hai lệnh máy chủ ở trên. Sau bước tạo dữ liệu và trước khi chạy phòng, cấp bốn ghế và bật phòng có chủ một lần.
2. Dùng `HostedRoom.open` để mở hoặc nhận vé và ngồi trong cùng giao dịch. Chủ tự sẵn sàng, hai đến bốn người dùng chung phòng chờ và hạn bắt đầu 45 giây. Không cần luồng ghi ví cho phòng này.
3. Dùng `playWord` trong `example/client.mts` với lượt đang hiển thị. Thử “cây xanh”, “xanh lá”, “lá cây”, rồi “cây bút”. Sai lượt, sai dấu hoặc từ lặp bị từ chối và giữ nguyên hạn. Ván kết thúc khi hết hạn hoặc hết từ nối tiếp. Khi mất phản hồi, gửi lại đúng lệnh cũ với cùng mã.

```sql
INSERT INTO room_seating(room_id, capacity, hold_ms) VALUES (14, 4, 15000);
SELECT bzn_enable_hosted(14, 300);
```

Trong ứng dụng web, nạp `example/word-chain.css` và gọi hàm đã biên dịch từ `example/word-chain.mts`. Ví dụ sau dùng kết nối đã xác thực, phần tử hiển thị và hàm nhận vé để chia sẻ riêng. Khi vào bằng vé, truyền thêm `roomId` và `ticket` của cùng phòng, bỏ `inviteOnly`. Lưu cùng ý định khi thử lại. Không ghi khóa mời vào nhật ký.

```ts
const entry = { nickname: "An", firstRoom: 14n, roomCount: 1, inviteOnly: true,
  requestId: createActionId(conn.serverNow()) };
const table = await mountWordChain(conn, root, entry, share);
// Khi người chơi chọn rời phòng
await table.leave();
```

`table.close()` chỉ dọn giao diện, bộ đếm và đăng ký cục bộ. Mẫu dùng lại khung `@bzn/social-room` và giao diện trò chuyện của `@bzn/net`. Trong kho mã, chạy `pnpm --filter @bzn/social-room test:sample` với Docker và Chromium của Playwright để thử cả hai cổng. Mẫu chỉ có trong bộ công cụ.

`example/SocialTurns.java` là mã nguồn tùy chọn để xếp vòng, rút người và kiểm phiếu. Nếu dùng, biên dịch cùng gói luật, tránh để lớp cùng tên trong nhiều gói của một tiến trình.

Đây là mẫu tích hợp để kiểm tra luật riêng. Sảnh công khai không đăng ký trò này.

## Lượt tức thời và ván chung

Sau khi xác minh cấu hình, tạo một `AppShell` cho mỗi tài khoản. Chờ `start()` và vào phòng
bằng `enter(roomId)`. Dùng hàm `playOnce` hoặc `buyTicket` trong `example/client.mts` ở sự kiện
người chơi xác nhận. Với ván chung, giữ nguyên ảnh đang hiển thị từ `state()` hoặc `watch()` khi
gửi vé. Cổng dịch vụ kiểm tra lại thời hạn và mã ván. Đừng tự chuyển sang ván mới khi ván cũ đóng.

Hai bộ điều khiển trong `@bzn/net` dùng đồng hồ máy chủ và `crypto.getRandomValues` để tạo mã
thao tác. Khi `pendingActionId` có giá trị, hiển thị trạng thái chờ. Kết nối tự gửi lại cùng lệnh
khi chưa biết kết quả. Không tự gọi lại `submit` để thay thế một lệnh chưa rõ kết quả. Khi mất
mạng, ẩn hũ và đợi ảnh mới trên `shell.jackpots`. Chỉ hiển thị thưởng từ biên nhận máy chủ.
Gọi `leave()` khi rời phòng và `close()` trên sảnh khi đổi tài khoản.

## Luật của bàn hai ghế

Ví dụ `example/HighChoiceModule.java` triển khai `TableRules.winner(first, second)`. Chỉ nhận hai
mã thuộc tập 1, 2 và 3. Trả một trong `FIRST`, `SECOND` hoặc `DRAW`. Không giữ trạng thái,
đọc giờ, lấy ngẫu nhiên hay truy cập ví khi so mã. Phòng lo việc giữ ghế, hạn, hoàn tiền khi
thiếu lựa chọn, tính phí và ghi quyết định. Mã 1 gặp 3 sẽ thua theo luật ví dụ này.
Ứng dụng của trò phải ghi rõ ý nghĩa các mã ứng với gói đang dùng.

Dùng `13:high-choice:0` trong danh sách phòng và thêm `local/high-choice.jar` vào đường dẫn nạp
lớp khi khởi tạo lẫn khi chạy. Sau khi đăng ký, cấu hình `room_seating` với hai ghế và
`duel_table` với mức tiền, phí và hạn. Chỉ bật nhận khách sau khi kiểm đúng gói, đúng ví thử
và thông số. Phòng dùng bộ ký quỹ theo mã bàn. Trước khi nâng phiên bản, dừng nhận người
mới, chờ các khoản chuyển hoàn tất, đối soát và dừng chủ phòng cũ.

## Bàn hai người và ghế

Ở phòng có `seatCapacity` dương, gọi `room.seats.list()` để xem ghế. Vị trí bắt đầu từ 0.
Dùng mã từ `createActionId(shell.serverNow())` khi gọi `reserve(position, id)`. Ghế đang giữ
có hạn. Chỉ tài khoản giữ ghế thấy `reservationId`. Với ghế miễn phí dùng `confirm(seat)` và
`release(seat)`. Nếu mạng ngắt, đọc lại danh sách qua cùng tài khoản.

Phòng `table` dùng `TableKit`. Thao tác giữ chỗ chưa trừ tiền. Đọc `view()`, hiển thị loại tiền,
ký quỹ, mức chơi và phí. Chỉ gọi `buyIn(id, reservationId, terms)` khi người chơi đã xác nhận
các giá trị đó. Sử dụng mã riêng cho mỗi thao tác và giữ lại mã cùng nội dung khi chưa rõ kết quả.
Đợi `PLAYING` trước khi gọi `pick(id, view, choice)` với ảnh mà người chơi đang xem.
Đá là 1, giấy là 2, kéo là 3. Sử dụng `expiresAtMs` và đồng hồ máy chủ để hiển thị giờ còn lại.
Chỉ hiển thị lựa chọn của mình. Chờ `CLOSED` và thông báo số dư từ ví sau khi kết thúc.

`requestExit(id, reservationId)` báo muốn rời bàn. Khi đang trong ván, bàn vẫn xử lý
kết quả và hoàn số dư sau quyết toán. `leave()` chỉ đóng màn hình, không tự huỷ ván.
Bản mẫu chơi một ván mỗi lần vào. Khi chơi lại phải nhận ghế mới và xác nhận mức mới.

## Theo dõi phòng công khai

Dùng `watchPublicRooms(conn, "spy", refresh)` của `@bzn/net` trên kết nối đã sẵn sàng. Chờ `watch.ready`, sau đó đọc danh sách bằng `publicRooms(conn, "spy")`. Khi nhận tín hiệu, đọc lại qua cùng hàm và bỏ kết quả cũ nếu đã thay danh mục hoặc tài khoản. Nếu `ready` trả về `false`, dùng cách đọc theo chu kỳ. Sau khi kết nối lại, tạo đăng ký và tải danh sách mới. Gọi `watch.stop()` khi rời sảnh. Mỗi kết nối có một đăng ký danh mục. Thông báo chỉ có mã trò và có thể mất khi gián đoạn. Không dùng thông báo để xác nhận phòng còn ghế hay cấp quyền tham gia.

Trong sảnh có nhiều phòng, tạo `const updates = groupDirectoryChanges(refresh)` từ `@bzn/net` và truyền `updates.changed` vào `watchPublicRooms`. Tin đầu đặt lịch sau 100 mili giây. Các lần đọc do tín hiệu cách nhau tối thiểu hai giây. Hàm này chỉ gom tin, ứng dụng vẫn cần tránh đọc chồng nhau và tải lại nếu có thay đổi lúc đang đọc. Khi người dùng tự làm mới, gọi `updates.cancel()` để hủy lần đọc thừa. Khi đổi nhóm hoặc ngắt kết nối, gọi `updates.reset()` và `watch.stop()`. Thư viện `@bzn/social-room` đã xử lý các bước này, đối chiếu sau 30 giây khi đang theo dõi và đọc mỗi 6 giây nếu cổng chưa hỗ trợ.
