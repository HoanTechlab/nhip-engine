# E1. Cô lập phòng khi luật hoặc kho journal lỗi

Việc thứ ba của đợt I trong [kế hoạch engine 1.0](../architecture/ENGINE-1.0-PLAN.md), mục 3. Nhánh
`fix/room-fault-isolation-20261213`, tách từ `integration/p0.2` tại `ee49d83` (sau khi gộp W0).

## Vấn đề

- Luật ném lỗi trong nhịp ván (`bettingMillis`, `draw`, `payout`): hộp thư của phòng bắt lỗi và chỉ chuyển cho bộ
  ghi lỗi của node. Nhịp ván không được hẹn lại nên ván dừng hẳn. Phòng vẫn ở `SERVING`, tuyến NATS vẫn trả lời như
  bình thường, không có số đo hay cảnh báo. Tiền đã giữ nằm chờ tới khi khởi động lại node hoặc khoản giữ quá hạn.
- Luật ném lỗi khi xét một lệnh (`accepts` của ván và của lượt tức thời, `draw` của lượt tức thời, `apply` của phòng
  trạng thái): lỗi thoát khỏi phòng, người gửi không nhận được trả lời và phải chờ hết thời hạn phía client.
- Kho journal ném lỗi ngoài `JournalUnavailableException` khi ghi hoặc phục hồi: lỗi rơi ra luồng nền, phòng giữ
  bản ghi đang ghi dở mãi, mọi lệnh sau xếp hàng và không bao giờ được trả lời.
- Lưu ảnh chụp lúc trao phòng lỗi liên tục: phòng thử lại mỗi 200 ms không giới hạn và đứng ở `HANDING_OFF`, không
  phục vụ ai.
- Lỗi khi gửi trả lời (kênh trả lời, NATS) chạy ngay trong máy trạng thái của phòng. Lỗi không ai bắt trong hộp thư
  chỉ được log; phòng chạy tiếp với trạng thái có thể đang dở.
- Ví ném lỗi bất ngờ thì phòng gửi lại cùng mã mỗi 200 ms mà không có dòng log nào.

## Thiết kế

Chia lỗi bất ngờ làm ba loại.

1. **Lỗi khi phòng tự chạy**: nhịp ván, ghi hoặc đọc journal, lỗi không ai bắt trong hộp thư. Trạng thái trong bộ nhớ
   có thể đã dở nên phòng chuyển sang `FAULTED`.
2. **Lỗi khi xét đầu vào của một lệnh**: luật được gọi trước khi ghi gì vào journal. Chỉ lệnh đó bị từ chối, phòng
   vẫn phục vụ người khác. `IllegalArgumentException` vẫn là đầu vào sai (`INVALID`).
3. **Lỗi ở phần trình bày**: phát trạng thái phòng ra NATS, dựng ảnh chụp cho client (`view`, `outcome` của luật).
   Phần này không đổi trạng thái phòng nên chỉ ghi log `ERROR`, tối đa một dòng mỗi 10 giây mỗi phòng. Client đọc
   ảnh chụp nhận `ERROR_CODE_UNAVAILABLE` và đọc lại sau.

Phòng ở `FAULTED`:

- Ngừng nhận lệnh. Cược và lượt tức thời nhận `UNAVAILABLE`, lệnh của phòng trạng thái nhận `BUSY`, tuyến NATS trả
  `ERROR_CODE_UNAVAILABLE`. Client giữ lệnh và gửi lại cùng `actionId` sau, như khi ví tạm lỗi. Mọi người đang chờ
  cũng nhận cùng mã này. `betsOpen()` chỉ đúng khi phòng ở `SERVING`, nên trạng thái phòng gửi ra báo cửa cược đóng.
- Giữ quyền chủ: không gọi `stopped`, không trao phòng (`handOff` chỉ chạy ở `SERVING`), không chụp ảnh. Node vẫn gia
  hạn lease nên không node nào nhận lại phòng rồi chạy lại đúng chỗ hỏng.
- Phần đã commit giữ nguyên: không huỷ vé, không trả khoản giữ. Bản ghi đang ghi dở và kết quả ví về sau bị bỏ qua.
  Chủ sau đọc lại journal và hỏi lại ví với cùng mã.
- Ghi một dòng vào bảng `room_fault` (migration `V9__room_fault.sql`), tối đa một dòng mỗi thế hệ chủ. Dòng ghi bước
  gây lỗi, node, tên lỗi, thông điệp và năm khung đầu của ngăn xếp, tối đa 2000 ký tự. Kho journal lỗi lúc ghi thì
  thử lại sau 1 giây, giãn gấp đôi tới 30 giây, chừng nào phòng còn bị cô lập. View `room_faulted` chỉ giữ dòng của
  đúng chủ và thế hệ hiện tại. Node log mức `ERROR`.
- Cách sửa: thay bản luật đã sửa rồi khởi động lại node, hoặc chuyển phòng sang node khác. Chủ mới rào với thế hệ mới
  và đọc lại journal. Nó giữ đúng kết quả đã rút và chốt phần còn dở; ví bảo đảm mỗi `transferId` chỉ có một hiệu lực.
  Dòng lỗi cũ thành lịch sử và cảnh báo tự hết.
- Bản sửa phải giữ nguyên `version()` của luật. Ván dở chỉ được rút và chốt bằng đúng phiên bản luật đã mở ván. Nếu
  đổi phiên bản, `RoomCatalog.verify` thấy cấu hình khác `room_module` và tiến trình không khởi động. Như vậy lỗi lộ
  ra ngay, không thành phòng treo âm thầm.

| Lỗi | Trước | Sau |
| --- | --- | --- |
| Luật lỗi ở `bettingMillis`, `draw`, `payout` trong nhịp ván | Log ở node; nhịp ván dừng, phòng vẫn `SERVING`, không cảnh báo | `FAULTED` ở `round.bettingMillis`, `round.draw` hoặc `round.payout`; ghi `room_fault`; cảnh báo `BznRoomFaulted` |
| Lỗi khi chốt vé trong nhịp ván | Như trên | `FAULTED` ở `round.settle` |
| Lỗi không ai bắt trong hộp thư của phòng | Log; phòng chạy tiếp với trạng thái dở | `FAULTED` ở `room.unhandled`, vẫn báo cho bộ ghi lỗi của node |
| Kho journal lỗi bất ngờ khi ghi hoặc phục hồi, kể cả `Error` của JVM | Lỗi rơi ra luồng nền, phòng chờ mãi | `FAULTED` ở `journal.append` hoặc `journal.recover`; người đang chờ nhận `UNAVAILABLE` ngay |
| Kho journal lỗi bất ngờ khi rào | Lỗi rơi ra luồng nền | Log `ERROR`, coi như không rõ. Node chưa là chủ nên không cô lập; lần quét sau thử lại |
| Lưu ảnh chụp lúc trao phòng lỗi liên tục | Thử lại mãi, phòng đứng ở `HANDING_OFF` | Sau 10 lần thì trả phòng không kèm ảnh; journal vẫn đủ để chủ mới phục hồi |
| Lỗi bất ngờ khi lưu ảnh định kỳ hoặc trả phòng | Lỗi rơi ra luồng nền | Log `WARNING`, coi như chưa xong, giống lỗi kết nối |
| `accepts`, `draw` của lượt tức thời, `apply` của phòng trạng thái ném lỗi khác `IllegalArgumentException` | Không trả lời | Chỉ lệnh đó nhận `UNAVAILABLE` (`BUSY` với phòng trạng thái); log `ERROR` có giới hạn |
| `accepts` của ván ném `IllegalArgumentException` | Không trả lời | `INVALID` |
| Phát trạng thái phòng lỗi (NATS, `view`/`outcome` của luật) | Lỗi lọt vào máy trạng thái, phần việc sau commit có thể bị bỏ dở | Log `ERROR` có giới hạn, phòng chạy tiếp |
| Dựng ảnh chụp cho `ROOM_SNAPSHOT` lỗi | Lỗi lọt vào máy trạng thái, client không nhận được trả lời | Client nhận `ERROR_CODE_UNAVAILABLE`, phòng chạy tiếp |
| Ví ném lỗi bất ngờ khi giữ, huỷ, chốt hoặc quay | Coi như không rõ, gửi lại mãi không log | Như trước, thêm log `ERROR` có giới hạn kèm `transferId` |
| Ví từ chối dứt khoát một lệnh chốt đã ghi journal | Chỉ trả lời người chờ, ván đứng yên không log | Như trước, thêm log `ERROR`; cảnh báo khoản giữ quá hạn vẫn bật về sau |
| Lỗi khi gửi trả lời (kênh trả lời, NATS) | Lỗi lọt vào máy trạng thái của phòng | Log `WARNING`, phòng chạy tiếp; gửi lại cùng `actionId` nhận đúng kết quả cũ |
| Việc nền xong sau khi node đã tắt | `RejectedExecutionException` không ai bắt (đã có từ trước trong log của `NodeOwnershipPostgresTest`) | Bỏ qua |

Thay đổi chính nằm ở `RoomHost`, `StateRoom`, `RoomIo`, `JdbcRoomIo`, `RuntimeNode`, `RoundRoomRoutes` và
`JdbcJournalStore.recordFault`. Bộ giới hạn log lấy thời gian qua `Clock` của node theo quy tắc ArchUnit. Đường đi
bình thường không thêm truy vấn hay khoá: chỉ thêm một phép so sánh trạng thái và các khối `try`. Phòng chỉ ghi
`room_fault` khi bị cô lập.

## Phép kiểm

`RoomFaultIsolationTest` (`T-FAULT`) chạy `RuntimeNode` thật (NodeAgent, hộp thư, `JdbcRoomIo`) trên PostgreSQL 18.7
cho cả journal và ví. Mỗi ca dùng phòng, người chơi và ô riêng. Cửa sổ cược 5–10 giây để máy chậm không làm lỡ cược.

| Ca | Kết quả |
| --- | --- |
| Rút kết quả lỗi ở phòng 71: phòng `FAULTED` ở `round.draw`, `room_faulted` có đúng một dòng với thế hệ và node hiện tại. Cửa cược đóng, cược mới nhận `UNAVAILABLE`, chưa ghi kết quả, hai vé vẫn `PENDING` | Đạt |
| Cùng node, phòng 72 vẫn chạy hết ván. Lệnh làm luật lỗi khi xét (cửa 9) chỉ bị từ chối `UNAVAILABLE`, phòng vẫn nhận cược khác | Đạt |
| Qua hai lần hạn lease, phòng 71 vẫn cùng chủ, cùng thế hệ, không dừng, không rút lại (`draw` được gọi đúng một lần) | Đạt |
| Sửa luật rồi thay node: chủ mới chốt mỗi vé đúng một lần (2 `BET_SETTLED`, 2 `SETTLEMENT`). Số dư 1100/900/1100, sổ cân. `room_faulted` rỗng, lịch sử còn một dòng | Đạt |
| Tính thưởng lỗi ở vé thứ hai của phòng 73: `FAULTED` ở `round.payout`. Kết quả đã ghi một lần, chưa chốt vé nào, cả ba vé `PENDING` | Đạt |
| Sửa luật rồi thay node: giữ đúng kết quả cũ, không rút lại (`draw` một lần). Chốt đủ ba vé đúng một lần, số dư 1100/900/1100, sổ cân | Đạt |
| Kho ảnh chụp ném lỗi bất ngờ liên tục khi trao phòng: thử ít nhất 10 lần rồi trả phòng. Node nhận phục hồi từ journal (không có ảnh), thế hệ tăng, ván chạy tiếp, phòng không bị cô lập | Đạt |
| Kho journal ném lỗi bất ngờ khi ghi cược ở phòng 74: người đặt nhận `UNAVAILABLE` ngay, phòng `FAULTED` ở `journal.append`. Lần ghi lỗi cô lập đầu tiên gặp kho tạm lỗi, lần thử lại ghi được dòng giám sát. Tiền chưa bị giữ | Đạt |
| Kênh trả lời lỗi ở phòng 76: phòng vẫn `SERVING`, cược đã giữ. Gửi lại cùng `actionId` nhận `HELD` với cùng khoản giữ | Đạt |
| Lỗi không ai bắt trong hộp thư của phòng 77: phòng `FAULTED` ở `room.unhandled`, có dòng giám sát, bộ ghi lỗi của node nhận đúng lỗi đó; cược sau nhận `UNAVAILABLE`, số dư không đổi | Đạt |
| Phát trạng thái phòng 75 lỗi ở mọi lần: phòng vẫn `SERVING`, ván chạy hết, vé chốt đúng (1100), sổ cân, không có dòng cô lập | Đạt |
| Ví trả lời giữ tiền muộn, sau khi phòng 78 đã bị cô lập: ví giữ tiền nhưng phòng không ghi `BET_HELD`. Chủ mới hỏi lại ví cùng mã, client gửi lại cùng `actionId` nhận `HELD` với cùng `transferId`; đúng một `BET_HELD`, chốt `POSTED` một lần, số dư 1100, sổ cân | Đạt |
| Luật cảnh báo lab: `BznRoomFaulted` bật sau 10 giây có phòng bị cô lập và tắt khi hết | `promtool check rules` 13 luật; `promtool test rules` đạt |

Tám ca ban đầu chạy ba lần liên tiếp đều đạt. Lần kiểm ngày 14/12 bổ sung ca thứ chín: luật trả thưởng âm ở
phòng 79 thì phòng bị cô lập tại `round.payout`, có dòng giám sát, một kết quả, không có quyết định chốt,
khoản giữ vẫn `PENDING`, sổ cân. Ca phòng 77 dùng thông điệp có ký tự NUL để kiểm tra ghi cảnh báo trên PostgreSQL.

Toàn bộ: `./gradlew build` đạt, 163 test Java, 0 lỗi, 2 bỏ qua theo thiết kế (`ReplaySeedTest`,
`GameReturnSimulationTest`), kể cả luật ArchUnit về đồng hồ. `corepack pnpm check`, `typecheck`, `test` (95 test) và
`proto:lint` đều đạt.

```bash
./gradlew :server:services:cell:test --tests bzn.cell.RoomFaultIsolationTest
docker run --rm --network none --user "$(id -u):$(id -g)" -v "$PWD/deploy/multi-cell/monitor/prometheus":/etc/bzn:ro \
  --entrypoint /bin/promtool prom/prometheus:v3.17.0 test rules /etc/bzn/alerts.test.yaml
```

## Giám sát

Bộ lấy số đo của lab đọc `count(*)` từ view `room_faulted` và xuất `bzn_rooms_faulted`. Cảnh báo `BznRoomFaulted`
(mức `critical`) bật khi số này lớn hơn 0 trong 10 giây. Người vận hành xem bước lỗi và ngăn xếp:

```sql
SELECT room_id, owner_epoch, node_id, stage, faulted_at, detail FROM room_faulted ORDER BY faulted_at;
```

## Rà soát độc lập

Một tác tử rà riêng bản đầu (`6e18c30`) và chạy lại `T-FAULT`. Không có lỗi nghiêm trọng về tiền: không chốt hai lần,
không mất khoản giữ, không gọi ví cho việc chưa ghi journal. Đã xử lý:

- Lỗi ở phần trình bày (phát trạng thái, ảnh chụp cho client) từ bản đầu sẽ cô lập một phòng đang chạy đúng. Sửa: chỉ
  ghi log, client dựng ảnh chụp lỗi nhận `UNAVAILABLE`.
- Lỗi bất ngờ của ví và lệnh chốt bị ví từ chối trước đó không có log. Sửa: log `ERROR` có giới hạn.
- Ghi lỗi cô lập chỉ thử một lần; kho journal tạm lỗi đúng lúc đó thì cảnh báo không bao giờ bật. Sửa: thử lại có
  giãn cách khi phòng còn bị cô lập.
- `Error` của JVM ở tác vụ journal làm phòng chờ mãi. Sửa: bắt cùng `RuntimeException`.
- Thêm ba ca kiểm: lỗi không ai bắt, lỗi phần trình bày, ví trả lời muộn sau khi cô lập. Nới cửa sổ cược và thời gian
  quan sát việc nhận lại phòng.
- Đổi phiên bản luật khi sửa: đã có `RoomCatalog.verify` chặn tiến trình khởi động; ghi rõ ở mục thiết kế.
- Kiểm tiếp ngày 14/12: chặn tiền thưởng âm ở bước tự chốt trước khi gọi `settleBet`; thay ký tự NUL trong
  chi tiết lỗi trước khi ghi PostgreSQL. Ảnh chụp và sự kiện dùng chung hạn mức ghi lỗi trình bày của phòng;
  từ chối chốt dứt khoát có hạn mức riêng, không bị lỗi ví tạm thời che mất. C0 xử lý `UNAVAILABLE` riêng
  từng phòng để giữ kết nối cho các phòng còn lại.

## Chưa làm

- Chưa có API để người vận hành cho phòng thử lại tại chỗ. Cách sửa là thay bản luật và khởi động lại node.
- Giao thức chưa có trường riêng cho phòng bị cô lập. Client chỉ thấy `ERROR_CODE_UNAVAILABLE` và gửi lại sau. Nếu
  thêm trường này phải ghi vào tài liệu tích hợp client.
- Lỗi bất ngờ khi rào chưa cô lập phòng. Node chưa là chủ, nên nếu cô lập thì sẽ còn lại một bản phòng cũ trên node
  không giữ quyền. Hiện lỗi được log `ERROR` và thử lại theo nhịp quét. Thêm giãn cách thuộc W2.
- Ví lỗi lặp lại cùng một cách, hoặc từ chối dứt khoát một lệnh chốt đã ghi, chưa cô lập phòng. Cổng ví diễn tập trả
  từ chối cho mọi lệnh chốt, và lỗi ví tạm thời không được khiến phòng phải khởi động lại. Hiện mới có log `ERROR` và
  cảnh báo khoản giữ quá hạn. Giới hạn số lần gửi lại và giãn cách thuộc W2.
- Lỗi luật chỉ từ chối một lệnh và lỗi phần trình bày mới có log, chưa có số đo. Việc xuất số đo của tiến trình thuộc
  O1/D2.
- DST (E2) chưa phát lại các ca lỗi cố ý này.
- Chưa diễn tập trên lab hai ô vì lab đang dừng.
