# Kiểm thử engine bằng hai game mẫu P1

Các số đo dưới đây thuộc đợt kiểm thử P1. Hai game dùng để kiểm hai kiểu phòng của engine.
Luật mẫu hiện nằm trong JAR thử riêng theo [ADR-0021](../architecture/decisions/0021-engine-modules.md).

Phạm vi theo mục 13.2 của kế hoạch 2.1, bản `ee933516` lưu trong lịch sử Git của repo nguồn.
Lab dùng phòng 4 cho Bầu cua, phòng 5 cho MiniPoker và ưu tiên hai ô khác nhau. Cả hai vẫn dùng một phiên
Identity, một sổ ví và một cụm PostgreSQL cấp vùng. Xem [ADR-0020](../architecture/decisions/0020-round-and-instant-games.md).

## Cách chạy

```bash
deploy/multi-cell/lab.sh up
deploy/multi-cell/lab.sh dr status
deploy/multi-cell/lab.sh metrics
BZN_P1_GAMES=1 BZN_P1_BALANCE=1 corepack pnpm --filter @bzn/net test:integration p1-games
BZN_P1_MIXED=1 corepack pnpm --filter @bzn/net test:integration p1-mixed-load
BZN_P1_CCU=10000 BZN_P1_CCU_CELL=a corepack pnpm --filter @bzn/net test:integration p1-capacity
BZN_P1_CCU=10000 BZN_P1_CCU_CELL=a BZN_P1_CCU_FANOUT=1 corepack pnpm --filter @bzn/net test:integration p1-capacity
```

Nếu cổng dự phòng đã bật và đang đóng sau khi khởi động máy, dùng `lab.sh dr up`, chờ mẫu mới rồi chạy
`lab.sh dr approve`. Bài kiểm chạy lần lượt. Kịch bản tải hỗn hợp cắt riêng leaf của ô A rồi nối lại.
Các lượt đo ghi JSON trong `local/two-cells`. Phép đo kết nối cấp token ngắn hạn riêng cho người dùng thử,
mở WebSocket tới gateway thật trong pod và đọc ảnh chụp số dư. Bộ đo đi qua các luồng chuyển tiếp SSH
loopback vào namespace mạng của pod. Mỗi luồng có ít kết nối để tránh chạm giới hạn descriptor của SSH. Lượt đầu dùng
`kubectl port-forward` làm containerd hết khả năng tạo luồng trên cả hai VM. Sau khi bật lại K3s, phép đo
chạy qua luồng chuyển tiếp riêng. Người dùng tạo qua Identity thật dùng cho các kịch bản có tiền thử.
[Tùy chọn chuyển tiếp OpenSSH](https://man.openbsd.org/ssh.1)

Ca vào chung một phòng phát hiện VM 2 GiB thiếu bộ nhớ dưới tải. Chuyển ô A sang VM 3 GiB bằng
`BZN_MC_VM_MEMORY_MB=3072` khi tạo lại container QEMU. Giữ đĩa `vm-a/disk.qcow2` và bundle hiện có.
Dừng VM cũ hoàn toàn trước khi bắt đầu VM mới dùng chung đĩa.

`lab.sh metrics` đọc chỉ số gateway, node giữ lease, phân công phòng, hàng đợi số dư, tuổi khoản giữ, bản
sao đồng bộ và số đo dự phòng. Gateway có `/readyz` và `/metrics` khi bật chế độ vận hành trên loopback.
Khoản giữ cũ của các phép thử phòng mẫu xuất hiện trong chỉ số tuổi giữ.

SDK `RoundRoom` và `InstantRoom` dùng chung `Connection`. Bộ thử giữ `BauCuaRoom` và `MiniPokerRoom` để kiểm
tương thích với dữ liệu cũ. Gateway gửi thay đổi theo phiên bản journal cho mọi phiên trong phòng.
SDK đọc hạn ván bằng đồng hồ server, gộp sự kiện với ảnh chụp khi kết nối lại và lấy số dư qua cụm khác.
Để đo phân phối kết quả, chạy `BZN_P1_RTP=1 ./gradlew :server:examples:test-games:test --tests '*GameReturnSimulationTest'`.

## Kết quả

| Ca | Bằng chứng |
| --- | --- |
| Chuyển chủ hai game | 450 ms Bầu cua và 460 ms MiniPoker trong lần chạy trên image cuối. Cùng phiên vào hai phòng, kết quả phát lại giống nhau ở hai gateway. Đủ một vé được chốt và hai lượt quay với số dư cuối khớp sổ. |
| 10.000 kết nối đồng thời | Ở ô A, 10.000 phiên xác thực và đồng bộ số dư trong 39,269 giây, giữ đủ phiên suốt 20 giây. Một lượt riêng giữ 5.000 phiên mỗi ô. |
| 10.000 phiên cùng nhận kết quả ván | Sau 93,586 giây vào phòng, giữ đủ 10.000 phiên qua gateway A trong 20 giây. Cả 10.000 phiên nhận kết quả Bầu cua do ô B phát. Có 10 lần thử lại thao tác vào phòng trong khi tăng tải. |
| Số dư trong và khác ô | 16 người chơi, 128 lệnh ở 20 lệnh/giây. p95 tới phiên quan sát là 61,22 ms trong ô và 62,06 ms khác ô. |
| Hai lần trúng cùng một hũ | Hai người chơi ở hai làn viết. Làm mất phản hồi sau commit rồi gửi lại cùng mã. Tổng tiền trả hũ đúng bằng số dư đã áp dụng và chỉ có một bút toán rút hũ. |
| Hồi quy mất cả VM | Tắt ô B khi đang giữ phòng mẫu, ô A nhận phòng sau 8,332 giây và nhận đủ phân vùng ví sau 6,409 giây. Sau khi bật lại B, ba giao dịch khớp với số dư 810 VIN trên cả hai gateway. |
| Tải hỗn hợp có lỗi | 16 người chơi, 900 vị trí gửi ở 20 lệnh/giây trong 45 giây. Gửi 691 lệnh và xác nhận 683, gồm 186 vé Bầu cua và 497 lượt MiniPoker. Dừng 101 vị trí do đóng cửa cược và 108 vị trí do người chơi đang chờ lệnh. 8 vé nhận trạng thái hết thời gian. |
| Mô phỏng toán game | 10 triệu lượt mỗi game với seed `20261212`. Trả 91,0990% ở Bầu cua với một cửa, 94,3517% tiền thưởng thường ở MiniPoker VIN và 102 lượt trúng hũ. Kết quả MiniPoker chưa cộng phần tiền trả hũ. |
| Vé giữ tiền sát hạn | Cố tình làm mất phản hồi sau khi ví giữ tiền. Bầu cua ghi loại vé, huỷ khoản giữ trên mã cũ và trả tiền đúng cho vé đã xác nhận. |
| Phục hồi dưới tải | Bầu cua đổi chủ sau 9,199 giây khi cắt leaf. p99 khứ hồi từ SDK 89,38 ms ngoài cửa sổ lỗi và 10,245 giây trong cửa sổ lỗi. 0 bút toán lệch, 0 người chơi lệch số dư và 0 khoản giữ còn treo. |

Gradle build với 10.000 seed mô phỏng lỗi, kiểm tra định dạng, typecheck, bộ test TypeScript, Buf lint và
Buf breaking đều đạt. Các phép đo kết nối, tải giao dịch và mô phỏng tiền chạy ở các lượt riêng.

## Giới hạn

- Giao diện, sảnh và phát hành game nằm ngoài phạm vi engine. Bảng điều khiển và cảnh báo của hai cụm
  có trong [biên bản giám sát](P1-MONITORING.md).
- P2 còn T-P2-L1 200.000 phiên/ô, T-P2-L2 50.000 phiên một phòng tải 10.000 cược/giây, T-P2-L3 tải ví
  10.000 giao dịch/giây với p99 dưới 20 ms suốt 2 giờ, và T-P2-L4 tải hỗn hợp với p99 server dưới 50 ms.
  Chuyển vùng theo RPO/RTO cần các miền lỗi độc lập, dữ liệu thử và quy trình phê duyệt đã chốt.
- P3 và P4 của kế hoạch ban đầu thuộc dự án triển khai game và chuyển dữ liệu sau này.
