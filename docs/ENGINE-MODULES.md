# Viết module cho Nhip Engine

Sản phẩm là engine máy chủ và bộ thư viện client. Một module cung cấp luật của phòng. Engine xử lý
phiên, thứ tự lệnh, quyền ghi, lưu và khôi phục dữ liệu, chuyển chủ giữa các cụm và gọi ví khi cần.
Bộ kiểm thử có mẫu ván chung, lượt tức thời, bàn hai ghế và bộ đếm. Có thể bỏ toàn bộ gói mẫu khỏi đường dẫn nạp lớp khi chạy.

Với phòng có chủ, xem [đồng hồ lượt và mô phỏng thời gian thực](MATCH-CLOCK.md) để chọn
`StateRules.Timed` hoặc `StateRules.Realtime`. Cả hai áp dụng cho trận không tiền, kể cả xếp hạng.

[Gián điệp](SPY.md) dùng `StateRules.Timed`, `PlayerView`, `Scored` và [`StateRules.Voice` cho thoại trong phòng](VOICE.md). Luật, dữ liệu giao thức của trò và giao diện nằm trong hai gói riêng. Bản chạy thử nạp luật bằng `ServiceLoader` và dùng phòng có chủ.

## Dùng bộ thư viện lõi

Từ gốc repo, chạy với JDK 25.

```bash
./gradlew :server:engine:bzn-archetypes:jar :server:services:cell:installDist
```

- Module Java chỉ cần `server/engine/bzn-archetypes/build/libs/bzn-archetypes.jar` để biên dịch.
- Bản cài dịch vụ phòng nằm ở `server/services/cell/build/install/cell`. Lệnh `bin/cell` của bản cài
  chạy với các thư viện trong `lib`. Có thể dùng phòng kiểm thử tích hợp sẵn với `BZN_ROOM_BINDINGS=11:manual:1`.
- Client dùng `@bzn/net` cho kết nối và phòng, `@bzn/protocol` cho kiểu thông điệp.
  Mã cũ trong repo dùng `BauCuaRoom` và `MiniPokerRoom` chuyển sang `RoundRoom` và `InstantRoom`.
  Đọc `outcome` thay cho `dice`, `values` thay cho `cards`. Hai lớp cũ chỉ còn trong bộ kiểm thử tương thích.

## Chọn giao diện luật

| Cách vận hành | Java | Client | Dữ liệu do module quy định |
| --- | --- | --- | --- |
| Lệnh tùy chỉnh, trạng thái riêng, không dùng ví | `StateRules` | `StateRoom` | Trạng thái đầu, hàm chuyển trạng thái, dữ liệu công khai và phản hồi riêng |
| Hai ghế có ký quỹ, một lựa chọn kín mỗi bên | `TableRules` | `TableKit` | So hai mã để xác định ghế thắng hoặc hoà |
| Nhiều người tham gia cùng một ván | `RoundRules` | `RoundRoom` | Thời gian nhận, lựa chọn, mã kết quả nguyên, cách diễn giải kết quả và tính tiền |
| Một lệnh có ngay một kết quả | `InstantRules` | `InstantRoom` | Điều kiện nhận, 0 đến 1.024 số nguyên 32 bit, tiền trả, đóng góp và cờ trúng hũ |

Triển khai [GameModule](../server/engine/bzn-archetypes/src/main/java/bzn/cluster/room/GameModule.java)
với hàm tạo công khai không tham số. Đặt `id()` ổn định theo mẫu `[a-z][a-z0-9-]{0,62}`.
Tên `manual` dành cho engine. `create(context)` nhận mã phòng, bộ sinh số ngẫu nhiên có cận trên
và thời gian nhận cược gợi ý. Trả về một trong các giao diện trên. Tăng `version()` khi thay đổi
cách diễn giải dữ liệu bền. Mọi dữ liệu cần phục hồi phải đi qua engine. Đối tượng luật có thể
được dùng lại sau chuyển chủ. Tránh giữ dữ liệu ván trong biến của lớp, truy cập mạng, DB hoặc gọi ví từ luật.

Trong JAR của module, tạo tệp `META-INF/services/bzn.cluster.room.GameModule`.
Mỗi dòng ghi tên đầy đủ của một lớp cung cấp module. Java nạp các lớp này qua `ServiceLoader`
khi tiến trình khởi động. Chỉ nạp mã đã được tin cậy vì module chạy cùng tiến trình với dịch vụ phòng.

## Chạy thử một module độc lập

[Bộ đếm](../server/examples/test-games/src/main/java/bzn/games/CounterFixture.java)
minh họa một lệnh cộng. Để thử biên dịch riêng đúng lớp đó với API lõi, dùng các lệnh sau.

```bash
api=server/engine/bzn-archetypes/build/libs/bzn-archetypes.jar
mkdir -p local
work=$(mktemp -d local/module.XXXXXX)
mkdir -p "$work/classes/META-INF/services"
javac --release 25 -cp "$api" -d "$work/classes" server/examples/test-games/src/main/java/bzn/games/CounterFixture.java
printf '%s\n' bzn.games.CounterFixture > "$work/classes/META-INF/services/bzn.cluster.room.GameModule"
jar --create --file "$work/module.jar" -C "$work/classes" .
```

Cấp biến `BZN_ROOM_DB_URL`, `BZN_ROOM_DB_USER`, `BZN_ROOM_DB_PASSWORD_FILE` cho một DB journal thử riêng.
Tệp mật khẩu chỉ cho chủ sở hữu đọc. Tiến trình chạy phòng cần thêm `BZN_ROOM_NODE`, `BZN_ROOM_CELL`,
`BZN_ROOM_REGION`, `BZN_ROOM_NATS_URLS` và bộ trả lời kiểm tra kết nối NATS cấp vùng.
Với các biến đó đã sẵn sàng, dùng cùng đường dẫn nạp lớp và cùng danh sách phòng khi đăng ký và chạy.

```bash
export BZN_ROOM_BINDINGS='11:test-counter:0'
cp_room="server/services/cell/build/install/cell/lib/*:$work/module.jar"
java -cp "$cp_room" bzn.cell.WalletMain room-migrate
java -cp "$cp_room" bzn.cell.WalletMain room
```

Cấu hình có dạng `roomId:moduleId:gameId`, phân cách các phòng bằng dấu phẩy. Mã cuối là 0 cho
`StateRules` và `TableRules`. Bàn dùng tài khoản ký quỹ theo mã bàn. Ván chung, lượt tức thời
và `manual` cần mã dương cùng tài khoản ví tương ứng. Thời gian nhận cược
gợi ý cho module `my-round` lấy từ `BZN_ROOM_MY_ROUND_BET_MS`, mặc định 12.000 ms.

Với client đã xác thực, mở phòng và gửi một lệnh. Biến `id` là UUIDv7 mới, cần lưu cùng nội dung
và phiên bản khi gửi lại. Ví dụ dùng bộ đếm độc lập ở phòng 11. Trong lab hai cụm, bộ đếm ở phòng 6.

```ts
import { StateRoom } from "@bzn/net";

const room = new StateRoom(connection, 11n);
const stop = room.watch(({ state }) => render(state));
const initial = await room.join();
const reply = await room.command(id, initial.version, 1, Uint8Array.of(3));
consumePrivateReply(reply.payload);
stop();
await room.leave();
```

- `apply` nhận bản sao trạng thái riêng, mã người dùng đã xác thực, mã lệnh dương và dữ liệu đầu vào.
  Trả về `Transition` hoặc ném `IllegalArgumentException` để từ chối lệnh. `view` chỉ trả dữ liệu công khai.
  Mỗi phần đầu vào, trạng thái riêng, trạng thái công khai và phản hồi riêng giới hạn 32 KiB.
- Lệnh dùng phiên bản đọc được từ phòng. Chuyển chủ có thể làm số thứ tự journal nhảy cóc.
  Dùng phiên bản server trả về. Với `STALE_STATE`, đọc lại phòng trước khi quyết định thao tác tiếp.
- Phòng giữ tối đa 64 biên nhận lệnh trạng thái trong bộ nhớ khi phục vụ bình thường. Từ V11 của
  cơ sở dữ liệu nhật ký, PostgreSQL giữ biên nhận đã chuyển khỏi ảnh phòng. Gửi lại đúng người,
  mã, phiên bản và nội dung sẽ nhận kết quả gốc. Dùng lại mã với dữ liệu khác bị từ chối.
  Lệnh mới dùng phiên bản cũ vẫn bị từ chối. Khi chưa tra được biên nhận, gửi lại cùng mã.
  Xem [cách nâng và khôi phục](agile/architecture/decisions/0026-room-receipts.md).

## Phục hồi khi đổi chủ phòng

Khi chủ mới đang đối soát với ví, cổng có thể trả `UNAVAILABLE`. Đừng suy ra đã trừ tiền hay
đã huỷ giao dịch từ mã này. Gửi lại lệnh với cùng mã và cùng nội dung. Với `@bzn/net`,
`sendAction` giữ lệnh chờ và tự thử lại. Khi khôi phục phiên, mỗi phòng tự thử lại việc vào phòng
và đọc trạng thái. Những phòng khác vẫn dùng kết nối chung.

Trong bộ xử lý phía máy chủ, chỉ `SERVING` cho phép nhận lệnh mới từ cổng. `RECONCILING` là lúc
chủ đang xử lý công việc đã có trong nhật ký. Đồng hồ và các phản hồi ví vẫn chạy.
Xem [vòng đời chủ phòng](agile/architecture/decisions/0027-room-reconciliation.md).

## Đưa cùng module lên nhiều tiến trình

Dùng cùng bộ JAR và danh sách đầy đủ cho các tiến trình chung journal. Chạy `room-migrate` một lần
để thêm phòng và chốt cấu hình trong `room_module`. Tiến trình kiểm tra danh sách trước khi nhận phòng.
Khi bổ sung module, cập nhật các tiến trình trước khi mở phòng cho client. Với dữ liệu cũ, đối chiếu
cấu hình gốc trước lần đăng ký đầu tiên. Engine chỉ suy được loại bản ghi từ lịch sử trước V8.
Với bản trước V12, dừng các chủ cũ và chạy `room-migrate` bằng gói đã xác minh trước khi nhận lại.
V12 ghim SHA-256 của cả JAR. Cần tăng phiên bản cho từng luật bị thay đổi gói. Dùng phòng mới khi đổi
mã ví, tên luật, kiểu phòng hoặc phạm vi dữ liệu riêng.

### So hai lựa chọn kín của bàn

[Đấu trí](../server/examples/test-games/src/main/java/bzn/games/DuelFixture.java) và
[mã lớn thắng](../tools/sdk/example/HighChoiceModule.java) cùng nhận hai mã nhưng cho kết quả
khác nhau với cặp 1 và 3. Dùng `TableRules` để triển khai hàm `winner`. Hàm phải là phép tính
xác định chỉ dựa trên hai mã. Mã ghế, số dư, phí và quyền gọi ví do máy chủ quản lý. Luật
không được truy cập chúng. Với bàn thử, đọc [hướng dẫn SDK](ENGINE-SDK.md) để chạy gói Java
bên ngoài. Chọn màn hình và giải thích đúng quy tắc từng trò theo tên gói.

Bàn dùng kiểu lưu trữ `state` với lệnh công khai mặc định bị chặn. Sau khi cấu hình
`duel_table`, sảnh trả kiểu `table` để ứng dụng tạo `TableKit`. Không đổi cấu hình ghế,
loại luật hay số tiền khi phòng đang nhận khách. Trước khi nâng gói, kiểm truy vấn sau
trả về số 0 cho phòng cần nâng. Ví dụ với phòng thử 13.

```sql
SELECT count(*) FROM duel_entry
 WHERE room_id=13 AND phase NOT IN ('CLOSED','DECLINED');
```

### Nâng luật trong bảo trì

1. Ngừng nhận lệnh mới cho phòng. Chờ chốt hoặc hoàn hết tiền và chuyển tới ranh giới ván.
   Dừng các tiến trình có thể xin nhận phòng. Kiểm tra `room_module.accepting=false`, phiên bản cũ
   và `room_head.last_seq`. Sao lưu gói và dữ liệu trước khi nâng.
2. Cài gói mới cùng cấu hình. Ví dụ với phòng 37 từ phiên bản 1, vị trí cuối 42, truyền
   `room-upgrade 37 1 42` cho chương trình máy chủ cụm. Phiên bản đích được lấy từ luật mới.
   Luật trạng thái phải khai báo đọc được các bản cũ qua `readsVersion`. Dùng lại lệnh với vị trí
   đã cũ sẽ bị từ chối. Nếu mất phản hồi, tra `room_package_history` trước khi quyết định tiếp.
3. Nâng đủ các phòng dùng gói đó, xác minh cấu hình trên từng máy, kiểm tra nhận chủ và phát lại
   trước khi mở nhận lệnh. Lệnh nâng để phòng ở chế độ bảo trì. Đã ghi dữ liệu mới thì không hạ JAR cũ
   trực tiếp. Xem [ADR-0029](agile/architecture/decisions/0029-module-binding.md).

## Vòng đời ứng dụng và phòng

`@bzn/platform` cung cấp `browserLifecycle(window, document, navigator)`. Truyền vào tuỳ chọn
`lifecycle` của `AppShell` để đồng bộ khi ra tiền cảnh, có mạng lại hoặc đổi mạng. Khi đóng sảnh,
các hàm lắng nghe sẽ được gỡ. Nền tảng khác triển khai `Lifecycle` với `current` và `watch`.
Trên web, dùng `WebIdentity` với cookie làm mới HttpOnly. `SessionSecrets` chỉ giữ trong bộ nhớ
theo môi trường và tài khoản. Để giữ sau khi thoát ứng dụng gốc, cung cấp `SecretProvider`
kết nối kho bảo mật của hệ điều hành. Kho lệnh chờ dùng riêng, không ghi token vào đó.

Bộ quản lý `GameSessions` trong `@bzn/game-sdk` cấp một phiên cho mỗi phòng. Sảnh tự dùng bộ này.
`enter` đồng thời trả cùng phiên. `leave` huỷ các đăng ký ngay và đợi lần vào đang chạy hoàn tất.
Để rời trước khi nhận được đối tượng phòng, dùng `shell.leave(id)`. Ví dụ sau dùng sảnh và lớp `StateRoom` từ `@bzn/net`.

```ts
const room = await shell.enter(id);
const client = room.client;
if (client instanceof StateRoom) {
  room.subscribe(() => client.watch(render));
}
await room.leave();
```

Khi mất ảnh tạm thời, kết nối thử lại riêng phòng đó. Khi bị từ chối quyền vào lại, sảnh đóng
phiên phòng và xoá đăng ký. Không xoá lệnh tiền đang chờ. Đổi tài khoản cần tạo sảnh mới.

## Lượt có tham số

Dùng `InstantRoom.spin(actionId, amount, currency, parameters)` với `Uint8Array` tối đa 1.024 byte.
Dùng lại đúng mã và lựa chọn nếu chưa có kết quả. Luật thực hiện `accepts(currency, amount, parameters)`
và `draw(currency, amount, parameters)`. Mã lệnh có tham số khác mã cũ để máy chủ chưa hỗ trợ
từ chối trước khi ghi tiền. Xem [ADR-0031](agile/architecture/decisions/0031-instant-parameters.md).

## Khớp vé trong ván chung

`RoundRules.payouts(ordered, result)` nhận danh sách vé đã giữ của cả ván theo thứ tự ghi.
Nếu không cần khớp, mặc định gọi `payout` cho từng vé. Dùng `OpposingBets.match(ordered)`
cho các cặp cửa 0 và 1, 2 và 3, theo từng loại tiền. Mỗi phần tử có `matched()`, `refund()`
và `evenOddsPayout(winner)`. Tổng trả phải gồm phần dư. Không dùng dữ liệu thay đổi bên ngoài
để tính lại sau đổi chủ. Xem [ADR-0032](agile/architecture/decisions/0032-round-matching.md).

Yêu cầu huỷ nội bộ qua `RoomHost.requestRoundCancellation(round)` phải chạy trên hộp thư của chủ.
Trả về true nghĩa là đã nhận yêu cầu. Kiểm `resultRound` và `resultCancelled` sau khi ghi bền.
Đã chốt thì phải hoàn thành phần còn lại. Mỗi lần trả tiền có biên nhận riêng.

## Cố định gói luật trước khi nhận người chơi

Với bản chạy cần kiểm đúng tệp đã duyệt, đặt `BZN_ROOM_RULE_PINS` ở mỗi tiến trình phòng. Dùng một mục `mã-trò:phiên-bản-luật:sha256` cho mỗi trò có trong `BZN_ROOM_BINDINGS`, cách nhau bằng dấu phẩy. Bỏ qua phòng `manual`. Ví dụ nếu bản đã duyệt của trò có mã `word-chain` là luật 1, điền giá trị SHA-256 gồm 64 chữ số thập lục phân viết thường từ bản kê phát hành vào biến `WORD_CHAIN_SHA256` rồi đặt biến sau.

```bash
export BZN_ROOM_RULE_PINS="word-chain:1:${WORD_CHAIN_SHA256}"
```

Khi bật kiểm tra, máy chủ từ chối danh mục thừa, thiếu, trùng, sai phiên bản hoặc sai mã băm. Bỏ hẳn biến để dùng lại cách khởi động cũ. Việc kiểm tra với bản đã ghi trong cơ sở dữ liệu vẫn bắt buộc trong cả hai trường hợp. Cần dùng nguồn gói đáng tin cậy. Kiểm mã băm không cách ly mã đang thực thi.

Đóng gói từ điển và hàm nghiệp vụ cùng tệp JAR của trò để mọi thay đổi đều ảnh hưởng đến mã băm. Các thư viện đặt cạnh JAR không nằm trong phạm vi kiểm này. Đổi nội dung phải tăng phiên bản, kiểm khả năng đọc dữ liệu cũ và chỉ chuyển phòng trống. Khi cần quay lui, dùng quy trình chuyển gói tương thích, không thay trực tiếp tệp của ván đang mở.

Máy khách mới đọc `RoomView.profile` cùng `mode` và `capacity`. Trong phòng có đồng hồ chuyển chủ, máy chủ cấp số người tối thiểu, thời hạn bắt đầu và thời điểm hết hạn thực tế. Trường `profile` có thể vắng ở máy chủ cũ. Không dùng phần hiển thị để quyết định quyền nhận vai, quyền ghi ví hay quyền vào phòng.

### Dùng lại hàm lượt

Gián Điệp luật 6 dùng `SocialTurns` cho rút người không lặp, xếp vòng, so tập xác nhận và đếm phiếu theo thứ tự. Mã nguồn ở `server/engine/bzn-social/src/main/java`, đưa vào gói luật bằng `sourceSets.main` như `server/games/spy/build.gradle.kts`. Trò vẫn quyết định chuyển giai đoạn, loại người và thắng thua. Gói luật kiểm nguồn nạp lớp để tránh dùng nhầm lớp trùng tên từ tệp khác. Khi ghép nhiều gói có cùng tên lớp, cần tách không gian tên lúc dựng từng gói.

Bản 6 giữ nguyên định dạng dữ liệu công khai và đọc bản lưu 1–5. Đã đối chiếu ván mở theo luật 5 còn một phiếu trước hạn. Chỉ chuyển phòng trống theo quy trình nâng luật. Đặt lại mã băm cho gói mới trước khi chuyển ứng dụng sang phiên bản 6.
