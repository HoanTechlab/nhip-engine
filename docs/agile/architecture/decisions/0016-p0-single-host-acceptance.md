# ADR-0016. Môi trường nghiệm thu P0 trên một máy

- Trạng thái: Chấp nhận cho P0.
- Ngày: 07/12/2026.
- Liên quan: D-V2-2, [ADR-0011](0011-primary-election-quorum-mode.md), [ADR-0012](0012-supported-version-matrix.md).

## Bối cảnh

Chủ dự án chọn máy hiện tại làm máy đích để triển khai ô thử và đo nghiệm thu P0. Máy có các dịch vụ khác đang chạy.

## Quyết định

- Dùng cụm kind mới `bzn-acceptance`, với API Kubernetes chỉ nghe trên loopback. PostgreSQL, NATS và tiến trình
  đo chạy trong cụm. Dữ liệu nghiệm thu được tạo riêng.
- Giữ CloudNativePG 1.30.2, PostgreSQL 18.7, Kubernetes 1.36 và cấu hình Q1. So số đo trong cùng một lượt với
  mục tiêu T-S5-5 trong kế hoạch bản 2.1.
- Phạm vi quyết định là máy đích cho P0. Diễn tập với node độc lập về nguồn điện, ổ đĩa và mạng thuộc mốc nhiều
  máy hoặc nhiều vùng.

## Cách kiểm

Kiểm trạng thái API, ba bản PostgreSQL, hai bản sao đang truyền dữ liệu, ba máy NATS và cấu hình ghi đồng bộ trước
khi chạy. Ghi thông lượng, các phân vị độ trễ, tải bị bỏ và kết quả đối soát. [Biên bản nghiệm thu](../../sprints/P0.3-SINGLE-HOST.md)
