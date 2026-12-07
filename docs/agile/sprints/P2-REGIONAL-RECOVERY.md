# Diễn tập phục hồi vùng trên hai ô thử

## Cách chạy

Dùng lab hai Kubernetes trên VM KVM trong [biên bản hai ô](P1-MULTI-CELL.md). PostgreSQL gồm ba tiến trình
18.7 và ba volume dữ liệu. Một bản chính đợi ít nhất một trong hai bản sao ghi bền WAL. Các tiến trình DB
nằm ngoài VM ứng dụng. Bài kiểm D-V2-12 thêm một bản sao bất đồng bộ với volume riêng.

```bash
deploy/multi-cell/lab.sh up
deploy/multi-cell/lab.sh postgres status
BZN_REGION_DRILL=leaf corepack pnpm --filter @bzn/net test:integration regional-recovery
BZN_REGION_DRILL=db corepack pnpm --filter @bzn/net test:integration regional-recovery
BZN_REGION_DRILL=stream corepack pnpm --filter @bzn/net test:integration regional-recovery
BZN_REGION_DRILL=move corepack pnpm --filter @bzn/net test:integration regional-recovery
BZN_REGION_DRILL=dr corepack pnpm --filter @bzn/net test:integration regional-recovery
BZN_REGION_LOAD=1 corepack pnpm --filter @bzn/net test:integration regional-load
deploy/multi-cell/lab.sh status
```

Các ca thay đổi trạng thái chạy lần lượt trên cùng lab với dữ liệu thử. Dùng `lab.sh dr disable` trước ca
`db` nếu cổng đang bật để phép đo chỉ tính thời gian chuyển PostgreSQL. Ca `leaf` rào riêng đường TCP 7422
từ ô đang giữ phòng tới broker. Ca `db` dùng lệnh cắt bản chính và nâng bản sao của lab. Ca `stream`
xoá và tạo lại stream thử. Ca `move` chuyển phòng 3 rồi trả về ô B. Trước ca tải, dùng
`lab.sh move-room ROOM EPOCH CELL STANDBY` để đặt phòng 2 ở A và phòng 3 ở B nếu các ca mất ô trước đó đã
dồn chúng về một phía. Đọc thế hệ hiện tại từ `room_placement.placement_epoch`. Đích cần node còn lease
và có tuyến phục vụ phòng. Mỗi ca ghi số đo dưới `local/two-cells`.

Để chạy cập nhật cuốn chiếu, đặt `BZN_REGION_PREVIOUS_GATEWAY` bằng tag theo digest của image gateway cũ đã
có trong Docker. Ca kiểm tự nhập image vào ô A, chạy qua bản cũ, quay lên bản hiện tại trong lúc gửi cược
và kiểm mã giao dịch cùng số dư qua gateway mới. Chạy lệnh `test:integration regional-load` khi đã đặt biến này.

## Trình tự chuyển PostgreSQL

1. `lab.sh postgres prepare` kiểm hai bản sao và cấu hình Q1. `lab.sh postgres status` liệt kê xác nhận
   streaming và WAL. Bài thử dùng `pause-voter` và `resume-voter` để điều khiển riêng một bản sao.
2. `lab.sh postgres failover` kiểm lineage (nguồn và timeline WAL) của cả hai bản sao, tắt và tách mạng
   bản chính cũ, kiểm WAL nhận bền, rồi nâng ứng viên đủ dữ liệu. Lệnh ghi trạng thái dở để lần chạy
   `up` không bật lại bản chính cũ. Có thể tách lượt chuyển thành `lab.sh postgres stage` để lưu bằng chứng
   và `lab.sh postgres complete` để thực hiện hoặc tiếp tục. Nếu thiếu bằng chứng sau khi đã rào, giữ bản cũ
   tách mạng và kiểm tra nguồn WAL.
3. `lab.sh postgres rejoin` giữ container cũ tách mạng và tạo standby mới từ backup của bản chính hiện tại.
   `lab.sh up` áp lại danh sách địa chỉ nếu địa chỉ Docker đổi sau khi dựng lại. Nếu đã dựng bản sao bất
   đồng bộ, `lab.sh dr up` trỏ nó về bản chính mới và kiểm trạng thái `streaming|async`.

## Trình tự phục hồi stream

1. Xác nhận phiên bản đã bật giữ outbox trên mọi worker. Khôi phục cấu hình stream và các consumer theo phạm vi
   phục vụ. Trong lab, `lab.sh stream-reset` chỉ dùng trên stream dữ liệu thử.
2. Chọn mã lượt UUID và thời điểm UTC sớm nhất cần phát lại trong các phân vùng còn giữ. Chạy
   `lab.sh replay-balances UUID TIMESTAMP`. Khi gián đoạn, chạy lại với đúng hai tham số để tiếp tục theo mốc.
3. Đối chiếu số dòng trong lượt, số dòng outbox chưa phát và số sự kiện ở stream. Dòng outbox có thể chứa nhiều
   sự kiện. Đối chiếu `eventId`, phiên bản và ảnh chụp số dư.

## Cổng nhận cược theo độ trễ dự phòng

`lab.sh dr up` dựng bản sao bất đồng bộ và tiến trình đọc nhịp sống. `lab.sh dr enable N` bật cổng với
ngân sách tối đa `N` vé mới trong mỗi giây PostgreSQL khi trễ quá 5 giây. `lab.sh dr status` trả trạng thái
và tuổi mẫu theo mili giây. Khi mẫu quá 3 giây, sai timeline hoặc bản sao tụt quá 30 giây, giao dịch ghi ý
định giữ tiền mới bị từ chối. Cổng giữ trạng thái đóng sau khi kết nối phục hồi. Dùng `lab.sh dr approve`
sau khi có ít nhất 3 giây mẫu khoẻ liên tục. Ca `dr` chạy với 2 vé mỗi giây và trả cấu hình về chế độ
lưu mặc định của lab sau thử nghiệm. Lệnh `disable` dành cho việc dỡ cổng trên lab.

Cổng kiểm tập trung ở PostgreSQL. Hai cụm dùng chung ngân sách và mã lệnh đã ghi vẫn tra lại được.
Tiến trình đo dùng timestamp PostgreSQL chính và kiểm định danh cụm, lịch sử WAL cùng nhịp sống đã áp
trên bản sao. [Hàm kiểm WAL của PostgreSQL](https://www.postgresql.org/docs/18/functions-admin.html) ·
[Chọn máy PostgreSQL theo vai trò](https://www.postgresql.org/docs/18/libpq-connect.html)

## Kết quả trên một máy

| Ca | Quan sát |
| --- | --- |
| Cắt leaf của A và B | Phòng chuyển sau 9,2–9,6 giây. Vé chờ hoàn tất sau 10,0–11,2 giây. Có đúng 2 khoản giữ tổng 125 VIN, số dư ở hai ô là 875 VIN. |
| Mất cả ô A/B | SDK vào lại phòng, gửi lặp cùng mã và đọc đúng số dư. Đã chạy hồi quy sau khi thêm phân công vùng. |
| Chuyển phòng đang có cược | Chủ đổi trong 196 ms. Từ chối thế hệ phân công cũ, bảo toàn 2 vé và số dư 975 VIN. |
| Cuốn chiếu gateway A | Phiên chuyển sang B. 29 vé, tổng giữ 38 VIN và số dư 962 VIN khớp với gateway mới ở A. |
| Đổi PostgreSQL chính | Từ chối nâng khi tạm dừng một bản sao. Khôi phục lượt chuyển từ bằng chứng đã lưu. Bản chính đổi trong 2,367 giây, vé gửi sau khi rào hoàn tất trong 7,083 giây tính từ lúc bắt đầu chuyển. Đủ 3 khoản giữ tổng 175 VIN, số dư 825 VIN, bản cũ trở lại làm bản sao. |
| Tái tạo JetStream | Phát lại hai sự kiện đúng `eventId`. Chạy lại cùng mốc giữ nguyên kết quả. Số dư là 915 VIN. Sau diễn tập đã phát lại toàn bộ 2.245 dòng outbox còn lưu và kiểm hàng đợi rỗng. |
| Bản sao bất đồng bộ | Trễ lúc rảnh 441 ms. Hạ tải ở 5,083 giây và dừng nhận ở 30,105 giây. 2 trong 6 vé mới qua ngân sách giới hạn, 4 vé được báo giới hạn. Dừng tiến trình đo thì đóng cổng sau 3,405 giây. Vé cũ trả đúng mã và vé chờ hoàn tất sau duyệt mở lại. |
| Tải qua hai phòng | 32 người chơi, 96 WebSocket, 320 vé ở 48 vé/giây theo lịch gửi. p95 cập nhật số dư trong ô 84,81 ms và khác ô 85,11 ms khi cổng dự phòng đã bật. Đối soát đủ 320 khoản giữ. |
| Thử tải cao hơn | 64 vé/giây với cùng số người chơi và socket đạt nhịp gửi. p95 trong ô 272,59 ms và khác ô 272,01 ms. Mốc trong ô yêu cầu dưới 200 ms, nên cấu hình đo mặc định là 48 vé/giây. |

p95 đo từ lúc gửi lệnh đến lúc một phiên khác của cùng người chơi nhận số dư mới. Mã thử lưu bằng chứng ở
`local/two-cells/region-*.json`. Có thể đặt `BZN_REGION_RATE` để thay đổi nhịp gửi khi thử mức khác.

Lab để cổng ở trạng thái mở với ngân sách giảm tải 8 vé/giây. Mức này dùng cho cấu hình thử trên một máy.
Một replica phòng giữ tối đa 12 kết nối PostgreSQL, Identity tối đa 6 và một worker ví cấu hình 2 lane giữ
tối đa 9. Hai replica của mỗi vai trò có tổng trần 54 kết nối ứng dụng. Khi thêm replica, tính cả pod
tăng thêm lúc cập nhật cuốn chiếu, tiến trình giám sát, replication và kết nối quản trị.

`./gradlew build` với 10.000 seed mô phỏng, `pnpm check`, `pnpm typecheck`, `pnpm test` và `pnpm proto:lint`
đều đạt. Hai Kubernetes còn chạy, sổ ví có đủ 1.024 phân vùng được phân công và bản sao bất đồng bộ đang streaming.

## Giới hạn nghiệm thu

Hai VM và các tiến trình PostgreSQL dùng chung một máy vật lý. Ca tải dùng phòng cược mẫu và số dư thử.
Tải đủ mức với hai game P1, T-P2-L1..L4 và chuyển vùng trên hạ tầng có miền lỗi độc lập còn mở. Cần thiết lập
ngân sách tải theo phép đo trên hạ tầng đích, chính sách duyệt mở cổng và cam kết mất dữ liệu, thời gian phục hồi.
Phần lịch sử số dư có thể phát lại bắt đầu từ khi toàn bộ worker bật lưu outbox và còn trong các phân vùng giữ lại.
