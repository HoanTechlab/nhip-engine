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

## Thiết kế

Chia lỗi bất ngờ làm hai loại.

1. **Lỗi khi phòng tự chạy**: nhịp ván, ghi hoặc đọc journal, lỗi không ai bắt trong hộp thư. Trạng thái trong bộ nhớ
   có thể đã dở nên phòng chuyển sang `FAULTED`.
2. **Lỗi khi xét đầu vào của một lệnh**: luật được gọi trước khi ghi gì vào journal. Chỉ lệnh đó bị từ chối, phòng
   vẫn phục vụ người khác. `IllegalArgumentException` vẫn là đầu vào sai (`INVALID`).

Phòng ở `FAULTED`:

- Ngừng nhận lệnh. Cược và lượt tức thời nhận `UNAVAILABLE`, lệnh của phòng trạng thái nhận `BUSY`, tuyến NATS trả
  `ERROR_CODE_UNAVAILABLE`. Client giữ lệnh và gửi lại cùng `actionId` sau, như khi ví tạm lỗi. Mọi người đang chờ
  cũng nhận cùng mã này. `betsOpen()` chỉ đúng khi phòng ở `SERVING`, nên trạng thái phòng gửi ra báo cửa cược đóng.
- Giữ quyền chủ: không gọi `stopped`, không trao phòng (`handOff` chỉ chạy ở `SERVING`), không chụp ảnh. Node vẫn gia
  hạn lease nên không node nào nhận lại phòng rồi chạy lại đúng chỗ hỏng.
- Phần đã commit giữ nguyên: không huỷ vé, không trả khoản giữ. Bản ghi đang ghi dở và kết quả ví về sau bị bỏ qua.
  Chủ sau đọc lại journal và hỏi lại ví với cùng mã.
- Ghi một dòng vào bảng `room_fault` (migration `V9__room_fault.sql`), tối đa một dòng mỗi thế hệ chủ. Dòng ghi bước
  gây lỗi, node, tên lỗi, thông điệp và năm khung đầu của ngăn xếp, tối đa 2000 ký tự. View `room_faulted` chỉ giữ
  dòng của đúng chủ và thế hệ hiện tại. Node log mức `ERROR`.
- Cách sửa: thay bản luật đã sửa rồi khởi động lại node, hoặc chuyển phòng sang node khác. Chủ mới rào với thế hệ mới
  và đọc lại journal. Nó giữ đúng kết quả đã rút và chốt phần còn dở; ví bảo đảm mỗi `transferId` chỉ có một hiệu lực.
  Dòng lỗi cũ thành lịch sử và cảnh báo tự hết.

| Lỗi | Trước | Sau |
| --- | --- | --- |
| Luật lỗi ở `bettingMillis`, `draw`, `payout` trong nhịp ván | Log ở node; nhịp ván dừng, phòng vẫn `SERVING`, không cảnh báo | `FAULTED` ở `round.bettingMillis`, `round.draw` hoặc `round.payout`; ghi `room_fault`; cảnh báo `BznRoomFaulted` |
| Lỗi khi chốt vé trong nhịp ván | Như trên | `FAULTED` ở `round.settle` |
| Lỗi không ai bắt trong hộp thư của phòng | Log; phòng chạy tiếp với trạng thái dở | `FAULTED` ở `room.unhandled`, vẫn báo cho bộ ghi lỗi của node |
| Kho journal lỗi bất ngờ khi ghi hoặc phục hồi | Lỗi rơi ra luồng nền, phòng chờ mãi | `FAULTED` ở `journal.append` hoặc `journal.recover`; người đang chờ nhận `UNAVAILABLE` ngay |
| Kho journal lỗi bất ngờ khi rào | Lỗi rơi ra luồng nền | Log `ERROR`, coi như không rõ. Node chưa là chủ nên không cô lập; lần quét sau thử lại |
| Lưu ảnh chụp lúc trao phòng lỗi liên tục | Thử lại mãi, phòng đứng ở `HANDING_OFF` | Sau 10 lần thì trả phòng không kèm ảnh; journal vẫn đủ để chủ mới phục hồi |
| Lỗi bất ngờ khi lưu ảnh định kỳ hoặc trả phòng | Lỗi rơi ra luồng nền | Log `WARNING`, coi như chưa xong, giống lỗi kết nối |
| `accepts`, `draw` của lượt tức thời, `apply` của phòng trạng thái ném lỗi khác `IllegalArgumentException` | Không trả lời | Chỉ lệnh đó nhận `UNAVAILABLE` (`BUSY` với phòng trạng thái); log `ERROR` tối đa một dòng mỗi 10 giây mỗi phòng |
| `accepts` của ván ném `IllegalArgumentException` | Không trả lời | `INVALID` |
| Lỗi khi gửi trả lời (kênh trả lời, NATS) | Lỗi lọt vào máy trạng thái của phòng | Log `WARNING`, phòng chạy tiếp; gửi lại cùng `actionId` nhận đúng kết quả cũ |
| Việc nền xong sau khi node đã tắt | `RejectedExecutionException` không ai bắt (đã có từ trước trong log của `NodeOwnershipPostgresTest`) | Bỏ qua |

Thay đổi chính nằm ở `RoomHost`, `StateRoom`, `RoomIo`, `JdbcRoomIo`, `RuntimeNode`, `RoundRoomRoutes` và
`JdbcJournalStore.recordFault`. Bộ giới hạn log lấy thời gian qua `Clock` của node theo quy tắc ArchUnit. Đường đi
bình thường không thêm truy vấn hay khoá: chỉ thêm một phép so sánh trạng thái và các khối `try`. Phòng chỉ ghi
`room_fault` khi bị cô lập.

## Phép kiểm

`RoomFaultIsolationTest` (`T-FAULT`) chạy `RuntimeNode` thật (NodeAgent, hộp thư, `JdbcRoomIo`) trên PostgreSQL 18.7
cho cả journal và ví. Mỗi ca dùng phòng, người chơi và ô riêng.

| Ca | Kết quả |
| --- | --- |
| Rút kết quả lỗi ở phòng 71: phòng `FAULTED` ở `round.draw`, `room_faulted` có đúng một dòng với thế hệ và node hiện tại. Cửa cược đóng, cược mới nhận `UNAVAILABLE`, chưa ghi kết quả, hai vé vẫn `PENDING` | Đạt |
| Cùng node, phòng 72 vẫn chạy hết ván. Lệnh làm luật lỗi khi xét (cửa 9) chỉ bị từ chối `UNAVAILABLE`, phòng vẫn nhận cược khác | Đạt |
| Qua sáu lượt gia hạn, phòng 71 vẫn cùng chủ, cùng thế hệ, không dừng, không rút lại (`draw` được gọi đúng một lần) | Đạt |
| Sửa luật rồi thay node: chủ mới chốt mỗi vé đúng một lần (2 `BET_SETTLED`, 2 `SETTLEMENT`). Số dư 1100/900/1100, sổ cân. `room_faulted` rỗng, lịch sử còn một dòng | Đạt |
| Tính thưởng lỗi ở vé thứ hai của phòng 73: `FAULTED` ở `round.payout`. Kết quả đã ghi một lần, chưa chốt vé nào, cả ba vé `PENDING` | Đạt |
| Sửa luật rồi thay node: giữ đúng kết quả cũ, không rút lại (`draw` một lần). Chốt đủ ba vé đúng một lần, số dư 1100/900/1100, sổ cân | Đạt |
| Kho ảnh chụp lỗi liên tục khi trao phòng: thử ít nhất 10 lần rồi trả phòng. Node nhận phục hồi từ journal (không có ảnh), thế hệ tăng, ván chạy tiếp, phòng không bị cô lập | Đạt |
| Kho journal ném lỗi bất ngờ khi ghi cược ở phòng 74: người đặt nhận `UNAVAILABLE` ngay, phòng `FAULTED` ở `journal.append` và có dòng giám sát. Tiền chưa bị giữ | Đạt |
| Kênh trả lời lỗi ở phòng 76: phòng vẫn `SERVING`, cược đã giữ. Gửi lại cùng `actionId` nhận `HELD` với cùng khoản giữ | Đạt |
| Luật cảnh báo lab: `BznRoomFaulted` bật sau 10 giây có phòng bị cô lập và tắt khi hết | `promtool check rules` 13 luật; `promtool test rules` đạt |

Năm ca chạy ba lần liên tiếp đều đạt, mỗi lần khoảng 13 giây, không còn lỗi không ai bắt trong log.

Toàn bộ: `./gradlew build` đạt, 159 test Java, 0 lỗi, 2 bỏ qua theo thiết kế (`ReplaySeedTest`,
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

## Chưa làm

- Chưa có API để người vận hành cho phòng thử lại tại chỗ. Cách sửa là thay bản luật và khởi động lại node.
- Giao thức chưa có trường riêng cho phòng bị cô lập. Client chỉ thấy `ERROR_CODE_UNAVAILABLE` và gửi lại sau. Nếu
  thêm trường này phải ghi vào tài liệu tích hợp client.
- Giới hạn số lần gửi lại và giãn cách phía client và phòng thuộc W2.
- Lỗi luật chỉ từ chối một lệnh mới có log, chưa có số đo. Việc xuất số đo của tiến trình thuộc O1/D2.
- DST (E2) chưa phát lại các ca lỗi cố ý này.
- Chưa diễn tập trên lab hai ô vì lab đang dừng.
