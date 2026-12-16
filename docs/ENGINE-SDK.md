# Bộ công cụ thử bitzero-next

Bản nội bộ cho JDK 25 và Node 24.11 trở lên. Dùng Bash, GNU tar, pnpm 12.26 và TypeScript 7.0.2.
Bản đóng gói tách thư viện công khai viết luật, chương trình máy chủ cụm và tám thư viện máy khách.
Danh mục `manifest.json` ghi tên, phiên bản, phụ thuộc trực tiếp và dải giao thức. Đối chiếu danh mục
với nguồn tin cậy trước khi chạy mã. Băm kiểm nội dung trong gói chưa thay thế chữ ký phát hành.

Gói `@bzn/voice` cung cấp [thoại trong phòng](VOICE.md). Ứng dụng web nhận trạng thái từ engine, tự chọn cách hiển thị, còn thư viện quản lý WebRTC, mic và loa.

## Thử với thư mục vừa giải nén

Chạy trong thư mục có `SHA256SUMS`. Thử Java không cần kết nối mạng hoặc cơ sở dữ liệu.

```bash
sha256sum -c SHA256SUMS
bash example/build.sh bzn-archetypes-*.jar local
```

Ví dụ tạo hai gói độc lập, nạp bằng ServiceLoader và kiểm qua cùng giao diện công khai.
Gói `local/signals.jar` kiểm chuyển đèn số 2. Gói `local/high-choice.jar` dùng `TableRules`
để so hai mã riêng, mã lớn hơn thắng. Phép kiểm xác nhận cả hai hướng thắng và trường hợp hoà.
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
