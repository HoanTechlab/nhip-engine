# 0048 · Cách ly chờ ký quỹ và tiến trình chuyển tiền

Chấp nhận ngày 15/12/2026. Phạm vi K6.

## Quyết định

Bổ sung cho 0046. Tách luồng nhận yêu cầu NATS khỏi việc truy cập PostgreSQL. Mỗi tiến trình ví giữ tối đa một việc cho mỗi bàn, 32 bàn và 3 thao tác cơ sở dữ liệu ký quỹ cùng lúc. Chờ suất tối đa 250 ms. Khi trùng bàn, hết chỗ hoặc quá hạn chờ, trả `PENDING` để phòng tiếp tục từ nhật ký cùng mã, chưa ghi nhận thành công. Giới hạn thời gian chờ khóa từng câu lệnh ở 2 giây.

Bộ quét chuyển tiền giữ tối đa 64 mã kể cả việc đang chạy, tối đa 16 mã cho một phân vùng. Loại phân vùng đang xử lý khỏi lần quét tiếp. Ba luồng xử lý các nhóm khác nhau. Trong một nhóm xử lý tuần tự và kiểm lại chặng, phân vùng, chủ và thế hệ ngay trong giao dịch. Quét phê duyệt hoàn chạy độc lập. Chỉ số dư đã ghi bền và chặng đã hoàn thành mới xác nhận tiền đến.

Trần kết nối mỗi tiến trình ví là số làn cộng phần áp dụng số dư tổng hợp, cộng 12. Với 4 làn là 17 kết nối trong nhóm dùng chung, chưa kể kết nối riêng cho điều phối. Kiểm ngân sách kết nối toàn cụm trước khi tăng số tiến trình. Nếu cả ba luồng đều chờ khóa, công việc mới vẫn phải đợi. Không hứa giới hạn trễ khi kho dữ liệu ngừng phản hồi.

Có thể dừng nhận, xả công việc và quay về bản xử lý tuần tự. Cấu trúc dữ liệu, mã nghiệp vụ và giao thức ký quỹ không đổi.
