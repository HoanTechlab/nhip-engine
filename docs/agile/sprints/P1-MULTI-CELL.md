# Nghiệm thu nhiều tiến trình và hai ô ứng dụng trên một máy

## Phạm vi

Phòng cược mẫu và dữ liệu thử. Hai VM có mỗi cụm K3s 1.36.7, mỗi cụm chạy gateway, Identity, game node, worker
ví và NATS leaf. Pod và Service dùng hai dải mạng riêng. Ba database `ledger`, `journal` và `identity` nằm trong
PostgreSQL 18.7 ngoài hai VM. NATS vùng giữ stream `BALANCE_EVENTS` bằng tệp.

Dùng VM KVM để mỗi cụm có giới hạn inotify riêng. Kind và K3s trong Docker gặp giới hạn này khi khởi động node
trên máy thử. Image Debian 13 bị lặp khởi động ở GRUB trong phép thử, nên lab dùng Debian 12. [Vấn đề inotify của
Kind](https://kind.sigs.k8s.io/docs/user/known-issues/#pod-errors-due-to-too-many-open-files) · [Báo lỗi GRUB
của Debian](https://bugs.debian.org/cgi-bin/bugreport.cgi?bug=1111240)

## Chạy lại

Dùng Linux x86_64 có quyền truy cập KVM, Docker, SSH, JDK 25, Node và pnpm. Cổng API 46440–46441 và cổng SSH
46442–46443 đều bind loopback. Script kiểm cổng trước khi khởi động VM. WebSocket và HTTP thử dùng cổng loopback
do hệ điều hành cấp cho `kubectl port-forward`. File khoá, kubeconfig và đĩa VM nằm dưới `local/two-cells`.
Hai VM được cấp 2 vCPU và 2 GiB RAM mỗi VM.

```bash
corepack pnpm install --frozen-lockfile
deploy/multi-cell/lab.sh up
deploy/multi-cell/lab.sh status
BZN_TWO_CELL=1 corepack pnpm --filter @bzn/net test:integration two-cells
deploy/multi-cell/lab.sh status
```

Bài thử tắt cưỡng bức đúng VM thử đang sở hữu phòng, rồi khởi động lại trong bước dọn dẹp. Mỗi lượt dùng một
người chơi mới. Dữ liệu phiên, phòng và sổ ví dùng các volume riêng của lab để đối soát sau thử.

## Kết quả

| Phép kiểm | Kết quả |
| --- | --- |
| PostgreSQL thật, driver ví | Tăng số worker, tắt cưỡng bức, rút êm, kiểm cấu hình chồng, tra lại chủ và gửi lặp cùng mã. Giữ 120 VIN một lần. |
| Hai Kubernetes | Cả hai node `Ready`. Mỗi ô kết nối một NATS leaf tới broker vùng. |
| Tăng giảm replica ví | Scale từ 2 lên 3 worker bằng Deployment rồi về 2. Khi cân bằng xong, ba worker giữ 328, 345 và 351 phân vùng. Sau khi bật lại ô cũ, hai worker giữ 485 và 539 phân vùng. Lệnh gửi trong lúc thêm worker được xác nhận một lần. |
| Thêm replica trong một ô | Tăng gateway, Identity và game node lên 2 replica ở ô A. Các Deployment sẵn sàng, cả hai game node gia hạn lease và chủ phòng đang mở vẫn giữ đúng thế hệ. Sau phép kiểm, trả các Deployment về 1 replica. |
| Identity | Đăng ký ở A, xác minh OTP ở B, làm mới phiên ở A rồi làm mới ở ô còn sống. Cùng mã người dùng qua các replica. |
| Phòng, ví và SDK | Tắt cưỡng bức lần lượt ô A và B trong hai lượt. Ô sống nhận toàn bộ phân vùng và tăng thế hệ chủ phòng đúng một lần. SDK chuyển gateway, vào lại phòng, gửi vé đang chờ và lấy lại đúng `transferId` khi gửi lại vé đã xác nhận. |
| Đối soát | Mỗi lượt có 3 vé, giữ tổng 190 VIN từ 1.000 VIN. PostgreSQL có 3 giao dịch giữ và journal có 3 xác nhận. Phiên qua các gateway đọc cùng số dư 810 VIN sau khi ô cũ trở lại. |
| Bộ kiểm repo | `./gradlew build -PdstSeeds=10000`, `pnpm check`, `pnpm typecheck`, `pnpm test`, `pnpm proto:lint`, `pnpm proto:breaking`. |

| Ô bị tắt | Ô còn lại giữ đủ phân vùng | Chủ phòng mới | Vé đang chờ được xác nhận |
| --- | ---: | ---: | ---: |
| A | 6,154 giây | 7,973 giây | 8,295 giây |
| B | 6,443 giây | 8,228 giây | 8,706 giây |
| A, kiểm lại sau khi bổ sung bước xác nhận phân công xong | 5,905 giây | 8,276 giây | 8,508 giây |

Mốc bắt đầu là lúc gửi lệnh tắt VM. Phép kiểm thời gian chủ phòng đọc thế hệ ở PostgreSQL. Phép kiểm vé
đo đến khi SDK nhận phản hồi. Đây là lượt thử chức năng với tải nhỏ. Kết quả từng lượt được lưu ở
`local/two-cells/acceptance.json`.

Lượt diễn tập đầu phát hiện gateway cũ trả `OUTCOME_UNKNOWN` khi lệnh vào phòng hết giờ. SDK bỏ khỏi phòng và
vé đang chờ bị từ chối. Gateway mới trả `UNAVAILABLE` cho trường hợp đó. SDK gửi lại lệnh đồng bộ an toàn với
cả hai mã và hoàn tất vào lại phòng trước khi phát lại vé. Khi bật lại một ô, script đối chiếu mã lần khởi động
của node và kiểm cổng của tiến trình thật trước khi mở lại kết nối.

## Phần nghiệm thu còn mở

- MC-02 kiểm cập nhật cuốn chiếu giữa hai bản phát hành trong tải P1 và đo p95 cập nhật số dư cho hai game P1.
- MC-03 kiểm journal có bản sao ngoài ô, chuyển DB chính có rào, sự cố đứt liên kết giữa các ô và nghiệm thu trên
  miền lỗi hạ tầng độc lập.
- MC-04 kiểm khôi phục toàn stream, giới hạn tải và các cổng tải P2 với cam kết mất dữ liệu và thời gian phục hồi.

Chi tiết điều kiện vào từng mốc ở [kế hoạch nhiều tiến trình và nhiều cụm](../architecture/MULTI-INSTANCE-MULTI-CLUSTER.md).
