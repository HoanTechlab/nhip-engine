# Kiểm thử engine và module mở rộng

Ngày 12-12-2026. Phạm vi ENG-01 đến ENG-04 theo [backlog](../tasks/backlog.md).
Môi trường gồm hai cụm Kubernetes chạy trên cùng một máy. Phòng và ví dùng PostgreSQL cấp vùng.
Các game mẫu chỉ là dữ liệu thử. [ADR-0021](../architecture/decisions/0021-engine-modules.md)
ghi các quyết định và giới hạn khi nâng cấp.

## Kết quả

| Hạng mục | Bằng chứng |
| --- | --- |
| Đóng gói | `BaseDistributionTest` duyệt toàn bộ 38 JAR của bản cài, không có lớp luật hay khai báo nạp game mẫu. Tiến trình `manual` giành quyền xử lý phòng với PostgreSQL và NATS tách biệt. Yêu cầu module chưa cài bị từ chối. |
| Mở rộng | Biên dịch riêng bộ đếm theo [hướng dẫn](../../ENGINE-MODULES.md), nạp bằng `ServiceLoader` và kiểm lệnh cộng. `jdeps` chỉ ghi nhận `java.base` và `bzn-archetypes.jar`. |
| Cấu hình | `RoomCatalogTest` kiểm đăng ký lặp, xung đột luật, thời gian, mã ví, lịch sử sai loại và hoàn tác cả giao dịch. Hai ô đều khởi động với sáu phòng. |
| Bàn giao có ảnh chụp | `NodeOwnershipPostgresTest` kiểm dữ liệu riêng, công khai và biên nhận khi chuyển chủ. Hai lần đổi trạng thái có phiên bản 1 và 3, bản ghi chuyển chủ nằm ở 2. Sau 65 lệnh, phát lại lệnh đầu trả lỗi phiên bản cũ, lệnh thứ hai vẫn trả đúng biên nhận. |
| Phòng không dùng ví | Hai tài khoản qua hai gateway di chuyển phòng 6 từ A sang B. Hai lệnh hợp lệ ghi đúng hai sự kiện và không ghi mã lệnh ví. Lệnh trước khi vào phòng, sai người, sửa nội dung, phiên bản cũ và mã lệnh không hợp lệ đều bị từ chối. Client chỉ thấy một sự kiện cho lần cập nhật đầu. |
| Hai loại phòng có ví | Chuyển chủ phòng 4 và 5 trong 400 ms và 395 ms ở lần kiểm cuối. Phản hồi thử đời trước và SDK chung khớp nhau. Một vé và hai lượt được đối soát theo mã, số dư và bút toán. |
| Đồng bộ số dư | 16 người, 128 lệnh, 20 lệnh mỗi giây. 95% cập nhật đến phiên cùng ô trong 63,47 ms, khác ô trong 64,69 ms. Mốc kiểm lần lượt là 200 ms và 300 ms. |
| Sau kiểm | 10 trên 10 pod sẵn sàng. Bốn phòng có chủ ở A, hai phòng có chủ ở B. Hai bản sao đồng bộ và một bản sao bất đồng bộ đang nhận dữ liệu. Prometheus và Grafana phản hồi bình thường. |

Bản dựng Java báo 132 ca đạt, hai ca bật bằng biến môi trường đã chạy riêng và đều đạt.
Mô phỏng quyền sở hữu phòng T-S1-6 qua 10.000 giá trị khởi tạo và 92.014.313 bước.
Bộ TypeScript qua 95 ca, kiểm kiểu, định dạng và tương thích giao thức. Ca tích hợp phòng cơ bản
`round-slice` và ba ca hai cụm đều đạt.

## Chạy lại

Cần JDK 25, Docker và các phụ thuộc đã cài theo [README](../../../README.md).
Các bài kiểm có điều kiện chạy riêng sau bản dựng chính.

```bash
./gradlew build -PdstSeeds=10000
BZN_DST_SEED=1234 BZN_P1_RTP=1 ./gradlew --no-build-cache \
  :server:engine:bzn-cluster:test --tests '*ReplaySeedTest' \
  :server:examples:test-games:test --tests '*GameReturnSimulationTest'
corepack pnpm check
corepack pnpm typecheck
corepack pnpm test
corepack pnpm proto:lint
corepack pnpm proto:breaking
corepack pnpm --filter @bzn/net test:integration round-slice
```

Trong [môi trường thử hai cụm](P1-MULTI-CELL.md), kiểm các cổng đang lắng nghe và tiến trình sở hữu
trước khi cập nhật. Chỉ dùng bản triển khai thử bên dưới trên lab dành riêng. Bài thử tạo tài khoản
và bút toán thử, thay đổi phân công phòng rồi đưa phòng 4, 5, 6 về A, B, A.

```bash
ss -ltnp
docker ps
deploy/multi-cell/lab.sh up
deploy/multi-cell/lab.sh dr status
BZN_ENGINE_MODULES=1 BZN_P1_GAMES=1 BZN_P1_BALANCE=1 \
  corepack pnpm --filter @bzn/net test:integration engine-modules p1-games
deploy/multi-cell/lab.sh metrics
```

## Giới hạn

Đây là kiểm thử chức năng, tương thích dữ liệu và chuyển chủ cục bộ. Giữ nguyên kết quả P0.
Tải dài P2 và khả năng chịu lỗi khi mất máy hoặc vùng độc lập cần được đo riêng.
Kết quả của hai game mẫu không xác nhận mức sẵn sàng phát hành game.
