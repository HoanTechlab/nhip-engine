# 0058 · Giới hạn lượt đọc ví và gom số dư khi vào lại

Chấp nhận ngày 16/12/2026. Phạm vi K5, K6.

## Tình huống và quyết định

Khi nhiều máy đồng bộ lại, mỗi truy vấn số dư hoặc lịch sử từng tạo một tác vụ có thể cùng chờ lấy kết nối với các công việc ghi và chuyển sự kiện. Hàng đợi ghi có giới hạn riêng chưa chặn được lượng công việc đọc đó.

- Mỗi tiến trình ví cho tối đa hai truy vấn số dư đồng thời, 256 yêu cầu chờ. Mỗi lượt lấy ngay tối đa 64 yêu cầu đang chờ. Truy vấn một lần theo danh sách mã tài khoản người chơi đã xác thực. Tách kết quả bằng đúng chuỗi chủ tài khoản, sắp loại tiền, trả danh sách rỗng khi chưa có ví. Không gắn người đến sau vào truy vấn đã lấy ra và không lưu số dư giữa các lượt.
- Lịch sử có một truy vấn đồng thời và 64 yêu cầu chờ riêng. Giữ bộ lọc người chơi, loại tiền, mã tham chiếu và mốc phân trang. Tổng số kết nối của hai luồng đọc này không quá ba. Không tăng kích thước nhóm kết nối.
- Kiểm thời gian chờ lúc lấy ra. Hết chỗ hoặc đã chờ từ 750 ms trả `RATE_LIMITED` kèm gợi ý thử lại sau 250 ms. Thời hạn từng câu SQL là 2 giây. Đây là giới hạn riêng cho từng bước, chưa tính chờ lấy kết nối. Lỗi kho dữ liệu trả `UNAVAILABLE`. Đóng ví giải phóng cả yêu cầu chờ và yêu cầu đang chạy.
- Theo dõi riêng `balanceBusy`, `historyBusy`, `balanceRequests` và `balanceQueries`. Hai bộ đếm cuối ghi số yêu cầu trong lô và số truy vấn bắt đầu, kể cả truy vấn lỗi. Không cộng lần bận của đọc vào lần quá tải lệnh tiền.

## Bằng chứng và giới hạn

`WalletReadIsolationTest` giữ cả ba lượt lấy kết nối, xếp tiếp 256 yêu cầu số dư và 64 yêu cầu lịch sử. Làn ghi đang hoạt động chốt được khoản giữ. Sau khi bỏ chặn, 258 yêu cầu số dư dùng sáu truy vấn, gồm hai loại tiền, người khác và người chưa có ví. Kiểm từng kết quả và đối chiếu sổ. `WalletReadQueueTest` kiểm hủy, quá hạn, lỗi cả lô, đóng sớm. `WalletBalanceRoutesTest` kiểm mã phản hồi qua NATS, hệ thống chuyển thông điệp giữa các dịch vụ.

Các mức giới hạn là giá trị đầu cho thử nghiệm. Cần đo lại với nhiều cổng và phân bố lịch sử thực tế trên môi trường kiểm tải. Kết quả trên không xác nhận dung lượng kết nối lại của cả cụm.
