# 0051 · Đối chiếu cơ cấu tải ví trong từng cửa sổ

Chấp nhận ngày 15/12/2026. Phạm vi K1, K7.

## Quyết định

Bài sàng lọc và bài hai giờ dùng `--mix balanced`. Trong mỗi 50 giao dịch, 28 lượt tức thời VIN, 7 lượt tức thời XU, 12 lượt giữ rồi chốt VIN và 3 lượt giữ rồi chốt XU. Dùng hoán vị theo chỉ số lịch và dịch điểm bắt đầu theo từng nhóm. Giữ chế độ ngẫu nhiên mặc định cho phép so với các lượt ngắn cũ. Không đổi logic nhận lệnh hoặc cách ghi bền của ví.

Ghi số lượng theo loại giao dịch và loại tiền sau khi có kết quả thành công, xếp vào cửa sổ theo thời điểm đáng lẽ phát. Cộng riêng số hoàn tất theo thời gian thực. Mỗi cửa sổ 5 phút ở 10.200 giao dịch/giây có 3.060.000 lượt trên lịch và cần 3.978.000 mẫu lệnh ví. Bỏ lượt, lỡ lịch, thiếu loại tiền hoặc thiếu chặng thứ hai đều không đạt. Tổng số hoàn tất lũy kế không được vượt số đã đến lịch. Đánh giá riêng phần xả cuối theo [0040](0040-wallet-gates.md).

Phiên bản chấm mới từ chối báo cáo nghiệm thu cũ thiếu bằng chứng cơ cấu. Khi nâng cấp cần dựng lại công cụ phát tải và dùng đúng bản chấm đi kèm. Không đổi lịch cũ bằng cách điền số liệu ước tính vào báo cáo. Dùng [bài đo một máy](../../../../tools/bench/wallet-local/README.md) để tái hiện dữ liệu thử.
