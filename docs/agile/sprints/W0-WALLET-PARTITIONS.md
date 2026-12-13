# W0. Bảo trì phân vùng ví và phân loại lỗi lệnh tiền

Việc đầu tiên của đợt I trong [kế hoạch engine 1.0](../architecture/ENGINE-1.0-PLAN.md), mục 3. Nhánh
`fix/wallet-partition-maintenance-20261213`, tách từ `integration/p0.2` tại `f0f74af`.

## Vấn đề

- `V1__wallet.sql` chỉ tạo bốn tháng phân vùng cho `tx_registry`, `ledger_entry`, `action_registry`, `outbox` lúc
  migrate. Không có tiến trình nào tạo thêm. Cơ sở dữ liệu khởi tạo tháng 12/2026 có 11/2026–02/2027; từ
  01/03/2027 mọi lệnh ghi tiền lỗi `23514` vì thiếu phân vùng. Sự kiện số dư dùng `uuidv7()` theo giờ hiện tại nên
  thiếu tháng hiện tại của `outbox` cũng làm hỏng mọi lô.
- `Lane.mapError` coi mọi `23514` là `TX_EXPIRED` và mọi `23505` là `DUPLICATE` không kèm trạng thái. Khi thiếu
  phân vùng, lượt tức thời mới bị trả `EXPIRED` cuối cùng; chốt ván bị trả `REJECTED` và kẹt tới khi phục hồi phòng.
  Vi phạm ràng buộc CHECK khác cũng bị gọi là hết hạn.

## Thay đổi

- Migration `V7__wallet_partition_maintenance.sql`:
  - `bzn_wallet_maintain(p_today, p_ahead = 3)` tạo từ tháng trước tới hết tháng hiện tại + 3 (UTC) cho cả bốn bảng.
    Một khoá tư vấn chung cho mọi tiến trình, `lock_timeout` 5 giây. Trả số bảng vừa tạo, mốc hết khoảng phân vùng
    liên tục, số tháng cũ còn hổng, số cặp bảng–tháng không gắn được (`failed`) và lý do (`problems`).
  - Kiểm theo cận thật của phân vùng đang gắn vào đúng bảng cha, không chỉ theo tên. Phân vùng chồng lấn hoặc bảng
    cùng tên đã tách ra thì không tạo lại cặp bảng–tháng đó và ghi vào `problems`.
  - Làm tháng hiện tại trước, rồi các tháng tới, cuối cùng tháng trước. Mỗi cặp bảng–tháng chạy trong khối lỗi riêng
    nên một chỗ lệch chuẩn (bảng lạ trùng tên, thiếu quyền) không chặn tháng khác. Hết thời gian chờ khoá thì dừng
    lượt đó, lần sau làm tiếp.
  - Tạo bảng riêng rồi `ATTACH PARTITION`, chỉ giữ khoá `SHARE UPDATE EXCLUSIVE` trên bảng cha. Phép thử cho thấy
    `CREATE TABLE ... PARTITION OF` phải chờ giao dịch ghi đang mở (hết `lock_timeout`, mã `55P03`), còn ATTACH thì
    không.
  - Không tự tạo tháng cũ hơn tháng trước, và với mỗi bảng không tạo tháng cũ hơn phân vùng trực tuyến cũ nhất của
    chính bảng đó, vì các bảng có thể được lưu trữ lệch nhau. Tháng đã chuyển ra kho phải tiếp tục trả `TX_EXPIRED`
    (ADR-0009). Tháng cũ còn hổng (ví dừng nhiều tháng) được báo qua `gaps`. Người vận hành
    xác nhận tháng đó chưa từng lưu trữ rồi chạy `bzn_wallet_ensure_partitions`. Hàm này giờ dùng cùng cách gắn và
    cùng khoá.
  - `bzn_wallet_partitions_covered_until()`, `bzn_wallet_partition_gaps()` cho số đo và giám sát. Cả hai đọc danh
    mục phân vùng một lần rồi tính theo tập, nên chi phí tăng theo số phân vùng, không theo số tháng × số phân vùng.
  - `bzn_wallet_oldest_online()` bỏ qua phân vùng đang tách dở (`DETACH ... CONCURRENTLY`): tháng đang chuyển ra kho
    trả hết hạn ngay, không phải chờ tách xong.
- `PgWalletService` chạy bảo trì lúc khởi động, mỗi giờ và ngay khi một lệnh thiếu phân vùng. Lần chạy sớm cách nhau
  ít nhất 10 giây, ngoài luồng của làn ghi. Lỗi liên tiếp (thường là thiếu quyền đổi cấu trúc bảng) giãn nhịp gấp đôi
  mỗi lần, tối đa một giờ. Ghi log `SEVERE` khi thiếu tháng hiện tại hoặc có cặp bảng–tháng không gắn được, `WARNING`
  khi còn dưới 45 ngày hoặc có tháng hổng. `WalletMain maintain` chạy cùng hàm bằng tài khoản migrate cho bản triển
  khai mà dịch vụ không được đổi cấu trúc bảng; có cặp không gắn được thì in lý do và thoát mã 2.
- `Lane` phân loại lỗi của lệnh đã rollback như bảng dưới. Mốc trực tuyến cũ nhất được đọc lại trên kết nối của
  làn, tối đa một lần mỗi giây và chỉ tính lần đọc thành công, trước khi kết luận hết hạn. Lỗi `23514` có tên ràng
  buộc trong báo lỗi PostgreSQL là dữ liệu sai, không phải thiếu phân vùng: không gọi bảo trì, đếm riêng và log
  `SEVERE`. Mã mang thời điểm từ mốc phân vùng đã tạo trở đi cũng log `SEVERE` (đồng hồ nơi sinh mã chạy nhanh). Log
  giới hạn một dòng mỗi 10 giây mỗi làn.
- `RoundWallet`: chốt nhận `OK` hoặc `DUPLICATE` không kèm trạng thái thì gửi lại (`UNKNOWN`), không kết luận
  `REJECTED`.
- Số đo mới trong `WalletMetrics`. Lab có thêm `bzn_wallet_partition_runway_days`, `bzn_wallet_partition_gaps` và ba
  cảnh báo: còn dưới 45 ngày, thiếu tháng hiện tại, có tháng hổng.

| Lỗi của lệnh đã rollback | Trước | Sau |
| --- | --- | --- |
| `23514`, mã cũ hơn phân vùng trực tuyến cũ nhất (đọc lại) | `TX_EXPIRED` | `TX_EXPIRED`, hoặc `ACTION_EXPIRED` với `actionId` cũ |
| `23514`, mã trong cửa sổ, thiếu phân vùng tháng | `TX_EXPIRED` | `OUTCOME_UNKNOWN`, gọi bảo trì ngay, log `WARNING` |
| `23514`, mã ở tháng xa hơn phân vùng đã tạo | `TX_EXPIRED` | `OUTCOME_UNKNOWN`, log `SEVERE` |
| `23514` có tên ràng buộc (sổ hỏng, ví dụ `account_held_check`) | `TX_EXPIRED` | `OUTCOME_UNKNOWN`, đếm `constraintViolations`, log `SEVERE` |
| `23505` chưa qua hàm SQL (hai lệnh cùng mã từ hai phân vùng) | `DUPLICATE` không trạng thái | `OUTCOME_UNKNOWN`, log `SEVERE`; gửi lại nhận `DUPLICATE`/`MISMATCH` kèm trạng thái |
| Lỗi khác | `OUTCOME_UNKNOWN` | Không đổi |

Không thêm cổng chặn phía Java khi thiếu tháng hiện tại. Cơ sở dữ liệu đã từ chối và rollback mọi lệnh ghi vào tháng
thiếu, bên gọi nhận `OUTCOME_UNKNOWN` và gửi lại cùng mã. Một cổng dựa trên đọc catalog có thể tự chặn toàn bộ ví nếu
đọc sai. Khi có phân vùng, bằng bảo trì tự động hoặc lệnh `maintain`, lần gửi lại thành công đúng một lần.

## Phép kiểm

| Ca | Kết quả |
| --- | --- |
| `T-W0`: sau migrate đủ tháng hiện tại + 3, không tháng hổng | Đạt (`WalletPartitionMaintenanceTest`) |
| Qua năm mới và tháng 2 nhuận 2036: mã ở mili giây cuối/đầu mỗi tháng rơi đúng bảng, tháng chưa tạo bị từ chối | Đạt |
| Chạy lặp không tạo thêm; bảng gắn sau có giá trị mặc định và đủ hai chỉ mục của `outbox` | Đạt |
| Ví dừng 5 tháng: tạo từ tháng trước, báo 4 tháng hổng, không tự tạo bù; tạo bù bằng công cụ thì hết hổng | Đạt |
| Hai tiến trình: bên sau chờ khoá tư vấn, không lỗi trùng bảng, mỗi tháng một phân vùng | Đạt |
| Bảng tháng đã tách vẫn còn: không tạo lại, báo `failed = 1` kèm tên bảng, các tháng 02–05 vẫn được tạo; gắn lại thì hết lỗi | Đạt |
| Bảng lạ trùng tên `outbox` tháng tới: chỉ cặp đó lỗi, 19 bảng khác được tạo, mốc phân vùng dừng đúng tháng đó; xoá bảng lạ thì lần sau tạo nốt | Đạt |
| Một bảng (`ledger_entry`) đã lưu trữ tháng cũ nhất trong khi `tx_registry` còn: không lỗi, không tạo lại, kể cả khi bảng đã đổi tên | Đạt |
| Phân vùng cũ nhất đang `DETACH ... CONCURRENTLY` (chờ một giao dịch đọc): mốc trực tuyến cũ nhất đã bỏ qua nó | Đạt |
| ATTACH không chờ giao dịch ghi đang mở; `CREATE TABLE ... PARTITION OF` hết `lock_timeout` (`55P03`) | Đạt |
| `T-W0-ERR`: giữ tiền và lượt tức thời ở tháng thiếu phân vùng trả `OUTCOME_UNKNOWN`, số dư không đổi; tạo phân vùng rồi gửi lại: `OK` một lần, lần sau `DUPLICATE` | Đạt (`WalletServiceTest`) |
| Sổ hỏng làm chốt vi phạm CHECK: `OUTCOME_UNKNOWN`, đếm một vi phạm ràng buộc, khoản giữ vẫn `PENDING`; sửa rồi gửi lại: `POSTED` một lần | Đạt |
| Thiếu phân vùng không bị đếm là vi phạm ràng buộc (PostgreSQL thật không gửi tên ràng buộc) | Đạt |
| Mã đã chuyển ra kho với mốc trong bộ nhớ cũ: vẫn `TX_EXPIRED` | Đạt (ca có sẵn) |
| Phân loại thuần: mã cũ/mới, `actionId` cũ, `23505`, các lỗi khác; đọc tên ràng buộc từ báo lỗi | Đạt (`LaneClassifyTest`) |
| Chốt không trạng thái thành `UNKNOWN`; trạng thái cuối giữ nguyên nghĩa | Đạt (`RoundWalletTest`) |
| Luật cảnh báo lab | `promtool check rules` 12 luật; `promtool test rules` đạt |

Toàn bộ: `./gradlew build` đạt, 154 test Java, 0 lỗi, 2 bỏ qua theo thiết kế (`ReplaySeedTest`,
`GameReturnSimulationTest`). `corepack pnpm check`, `typecheck`, `test` (95 test), `proto:lint`, `proto:breaking`
đều đạt.

```bash
./gradlew :server:services:wallet:test :server:services:cell:test
docker run --rm --network none --user "$(id -u):$(id -g)" -v "$PWD/deploy/multi-cell/monitor/prometheus":/etc/bzn:ro \
  --entrypoint /bin/promtool prom/prometheus:v3.17.0 test rules /etc/bzn/alerts.test.yaml
```

## Rà soát độc lập

Một tác tử rà riêng bản đầu (`c12b3e8`), không có lỗi nghiêm trọng. Đã sửa cả hai vấn đề lớn và bốn vấn đề nhỏ:

- Một lỗi gắn phân vùng làm rollback cả lượt bảo trì, kể cả tháng hiện tại; bảng lưu trữ lệch làm mọi lượt lỗi
  hoặc bị tạo lại rỗng. Sửa bằng khối lỗi riêng cho mỗi cặp bảng–tháng, thứ tự tháng hiện tại trước và mốc cũ nhất
  theo từng bảng.
- Vi phạm ràng buộc khác, `23505` thô và mã ở tương lai xa đều thành `OUTCOME_UNKNOWN` và bên gọi gửi lại mãi mà chỉ có
  cảnh báo mức thấp. Sửa: tách theo tên ràng buộc, log `SEVERE`, không gọi bảo trì vô ích. Chốt kẹt vẫn có cảnh báo
  `BznWalletHoldOverdue`.
- Nhỏ: giãn nhịp khi bảo trì lỗi liên tiếp; tính `gaps` theo tập; mốc trực tuyến bỏ phân vùng đang tách dở; chỉ ghi
  nhận lần đọc mốc thành công.

Không làm theo gợi ý chặn mã ở tương lai bằng một trạng thái từ chối cuối mới. Lỗi này chỉ xảy ra khi đồng hồ lệch hơn
ba tháng; trả `OUTCOME_UNKNOWN` kèm log nghiêm trọng an toàn hơn thêm một kết quả cuối mới cho bên gọi.

## Chưa làm

- Chính sách lưu trữ và tách tháng cũ chờ ADR-0023 và phê duyệt thời hạn giữ dữ liệu. Chưa xoá hay tách tự động.
- Chưa có CronJob mẫu cho `WalletMain maintain`. Lab dùng cùng tài khoản cho migrate và dịch vụ nên bảo trì chạy trong
  tiến trình ví.
- Chưa thêm biểu đồ Grafana cho hai số đo mới. Chưa diễn tập trên lab hai ô vì lab đang dừng.
- Dịch vụ ví chưa xuất số đo của tiến trình (`checkViolations`, `constraintViolations`, `uniqueViolations`, lỗi bảo
  trì) ra Prometheus, nên các trường hợp này mới chỉ có log. Việc xuất số đo thuộc O1/D2. Giới hạn số lần gửi lại và
  giãn cách phía phòng thuộc W2.
