# ADR-0017. Tạm chấp nhận nghiệm thu P0 trên một máy

Chấp nhận ngày 08/12/2026 để triển khai P1 theo mục 13.1 kế hoạch bản 2.1.
[ADR-0016](0016-p0-single-host-acceptance.md) · [Biên bản P0](../../sprints/P0.3-GATE.md)

## Bối cảnh

Phòng mẫu, gateway, các ca chuyển dự phòng trong phạm vi một máy và đối soát tiền đã có bằng chứng. Trong lượt thử
Kubernetes có thông lượng cao nhất, ví PostgreSQL Q1 xử lý 8.036,17 giao dịch nghiệp vụ/giây với p99 182,30 ms.
[Biên bản đo](../../sprints/P0.3-WALLET-SLO.md)

## Quyết định

- Chủ dự án tạm chấp nhận P0 với kết quả hiện tại và cho phép tiếp tục triển khai, tích hợp và nghiệm thu chức năng P1
  trên một máy. Dùng PostgreSQL với cấu hình Q1 đã diễn tập làm cấu hình cho bước P1.
- Dời việc tối ưu hiệu năng ví sang đợt tăng tải. T-S5-5 ghi trạng thái chưa đạt, với mục tiêu 10.000 giao dịch nghiệp
  vụ/giây và p99 dưới 20 ms trong cùng lượt có xác nhận ghi bền từ bản sao. T-P2-L3 nghiệm thu mục tiêu này dưới tải
  dài của P2.
- Dùng Git cục bộ. Phần chạy thử workflow và quy tắc chặn merge trên remote thuộc P0-02, hoãn theo quyết định của
  chủ dự án.

## Hệ quả và cách kiểm

Triển khai ví v1, khung ứng dụng và hai game P1 bằng dữ liệu thử. Nghiệm thu chức năng P1 gồm đối soát tiền, phục hồi
phòng, kết nối lại và đồng bộ số dư. Dùng kế hoạch [mở rộng ngang](../MULTI-INSTANCE-MULTI-CLUSTER.md) để nghiệm thu
theo từng mốc tiến trình, ô và vùng. Các kết quả đo đã có là đường cơ sở để đối chiếu trong các mốc sau.
