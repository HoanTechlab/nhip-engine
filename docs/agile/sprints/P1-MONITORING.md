# Quan sát hai cụm ở P1

Bảng Grafana "bitzero-next · Hai cụm thử" đọc Prometheus của lab. Số đo gateway có nhãn ô và pod.
Bộ thu tìm các pod đang chạy sau mỗi chu kỳ. PostgreSQL cấp vùng cấp số liệu về lease phòng, phân
vùng ví, outbox, khoản giữ, bản sao đồng bộ và cổng dự phòng DR. Bộ thu chỉ chạy truy vấn đọc, dùng
quyền vận hành lab ở máy chủ. Container xuất số đo chỉ thấy thư mục ảnh chụp Prometheus.

## Triển khai và kiểm tra

Chạy các lệnh từ gốc repo sau khi hai ô đã hoạt động. Hệ thống cần Docker Compose và phiên
`systemd --user` đang chạy để giám sát bộ thu. Compose giữ dữ liệu Grafana và tối đa 7 ngày chỉ
số Prometheus, giới hạn kích cỡ lưu 512 MB.

```bash
deploy/multi-cell/monitor.sh test
deploy/multi-cell/monitor.sh up
deploy/multi-cell/monitor.sh status
```

Prometheus lắng nghe loopback cổng 46444. Mở Grafana ở loopback cổng 46445 và chọn bảng có mã
`bzn-multi-cell`. Quyền mặc định của người xem tại máy này là Viewer. Khi hai cổng mặc định đã có
dịch vụ khác, truyền `BZN_MONITOR_PROMETHEUS_PORT` và `BZN_MONITOR_GRAFANA_PORT` với cổng còn rảnh
khi chạy lại `monitor.sh up`. Chạy `monitor.sh up` sau khi khởi động lại máy để bật phiên lấy số đo.
Lệnh `monitor.sh down` dừng phần giám sát và giữ dữ liệu hai volume.

## Quy tắc và diễn tập

Prometheus kiểm mỗi 5 giây. Cảnh báo mất gateway của một ô bật sau 10 giây liên tục hết pod sẵn
sàng. Quy tắc kiểm thêm độ mới ảnh chụp, nguồn đo lỗi, phòng và phân vùng mất chủ, tuổi outbox,
tuổi khoản giữ quá hạn, thiếu bản sao đồng bộ và cổng nhận cược DR giảm tải hoặc đóng. Giới hạn
10 giây chờ outbox và 24 giây sau hạn khoản giữ là ngưỡng cho lab. Tuổi khoản giữ còn hợp lệ được
vẽ riêng. p99 gateway lấy từ phép đo tích lũy của từng pod kể từ lúc nó khởi động.

Để diễn tập, xác nhận hai ô hiện có gateway sẵn sàng. Chạy `deploy/multi-cell/lab.sh leaf-off a`,
theo dõi `BznGatewayCellUnavailable` trên trang Alerts của Prometheus, rồi chạy
`deploy/multi-cell/lab.sh leaf-on a`. Xác nhận cảnh báo trở về Inactive và hai ô có gateway sẵn sàng.
Phép thử tăng replica dùng `deploy/multi-cell/lab.sh kube a scale deployment/gateway --replicas=2`,
xem nhãn từng pod rồi trả về số replica ban đầu.

| Ca trên lab | Kết quả |
| --- | --- |
| Cắt NATS ở ô A | Cảnh báo bật sau 17,713 giây. Ô B vẫn sẵn sàng. |
| Nối lại ô A | Cảnh báo hết sau 19,595 giây. Cả hai gateway sẵn sàng. |
| Tăng rồi giảm gateway ở ô A | Tự thấy cả hai pod và bỏ chuỗi số đo của pod đã xóa khi thu về một replica. |
| Grafana | 10 biểu đồ và 18 truy vấn trả số đo Prometheus trên dashboard đã cấp cấu hình. |
| Hồi quy hai game khi bật giám sát | Hai ca SDK đạt. 128 lệnh ở 20 lệnh/giây có p95 tới phiên quan sát 72,35 ms cùng ô và 72,28 ms khác ô. |

Số đo lưu trong `local/two-cells/p1-monitoring.json` và `p1-balance-with-monitoring.json` cùng thư mục.
Gradle build, Biome, typecheck, Vitest, Buf lint và Buf breaking đều đạt. Lần khởi tạo cơ sở dữ liệu Grafana vượt
25 giây khi chạy cùng bộ build Java. Lệnh triển khai dùng thời hạn kiểm sẵn sàng 90 giây.

Các ca dùng dữ liệu mô phỏng trong `alerts.test.yaml` kiểm thời điểm kích hoạt và phục hồi khi
mất gateway, mất bản sao đồng bộ, giới hạn DR, số đo cũ và khoản giữ quá hạn. Phần gửi thông báo
ra ngoài, log tập trung, truy vết và JFR thuộc triển khai quan sát ở môi trường đích.

Từ W0, bộ lấy số đo đọc thêm số ngày còn phân vùng ví và số tháng hổng. Ba cảnh báo mới báo khi còn dưới
45 ngày, khi thiếu tháng hiện tại và khi có tháng hổng. Xem [biên bản W0](W0-WALLET-PARTITIONS.md).

Từ E1, bộ lấy số đo đếm phòng bị cô lập vì luật hoặc kho journal lỗi (`bzn_rooms_faulted`, đọc view `room_faulted`
của journal). Cảnh báo `BznRoomFaulted` bật khi có phòng bị cô lập trong 10 giây. Xem
[biên bản E1](E1-ROOM-FAULT-ISOLATION.md).

[Cấu hình quy tắc Prometheus](https://prometheus.io/docs/prometheus/latest/configuration/alerting_rules/),
[cấp cấu hình Grafana từ file](https://grafana.com/docs/grafana/latest/administration/provisioning/).
