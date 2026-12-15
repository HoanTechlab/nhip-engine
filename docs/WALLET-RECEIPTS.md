# Đối chiếu mã thao tác với biên nhận ví

Công cụ này dành cho người vận hành ví. Dùng khi rà dữ liệu ghi trước V14 hoặc khi ví trả `MISMATCH` cho một lượt tức thời. Không tự tạo mã mới để thử lại. Quy tắc xử lý ở [quyết định 0056](agile/architecture/decisions/0056-spin-receipts.md).

## Đọc một trang

Dùng PostgreSQL 18.7 có lược đồ ví từ V7. Chọn trước kết nối đến đúng cơ sở dữ liệu ví, với quyền đọc các bảng `action_registry`, `tx_registry`, `account` và gọi `bzn_wallet_partition_bounds`. Kiểm tra đúng vùng, tên cơ sở dữ liệu và lược đồ trước khi chạy. Không nhập mật khẩu trong lệnh. Mở một phiên psql riêng cho mỗi lần đọc. Từ gốc repo chạy

```sh
psql -X -f server/services/wallet/src/main/resources/ops/wallet-receipts.sql
```

[Tệp truy vấn](../server/services/wallet/src/main/resources/ops/wallet-receipts.sql) mở giao dịch chỉ đọc, chờ khóa tối đa 500 ms và giới hạn truy vấn 5 giây. Mỗi lượt kiểm tối đa 1.000 mã đang trực tuyến theo thứ tự tăng. Từng dòng bất thường chỉ nêu mã thao tác, mã giao dịch và loại lỗi. Không xuất nội dung lệnh, định danh người chơi hoặc số dư.

Dòng cuối `PAGE` ghi tổng số đã kiểm trong trang ở `scanned`. Khi `more` bằng `t`, lấy `action_id` **trên dòng PAGE** làm `after_id` cho lần tiếp theo, kể cả khi trang đó không có bất thường. Đặt biến `LAST_ACTION` bằng giá trị vừa đọc rồi chạy

```sh
psql -X -v after_id="$LAST_ACTION" -f server/services/wallet/src/main/resources/ops/wallet-receipts.sql
```

Dừng khi `more` bằng `f`. Nếu lệnh lỗi hoặc thiếu dòng PAGE, giữ mốc trước đó. Mỗi trang có thời điểm đọc riêng. Khi cần đối soát trọn đợt, dùng bản sao nhất quán tại mốc đã chọn hoặc dữ liệu đã ngừng ghi. Trên dữ liệu thay đổi, mã đến muộn trước mốc đã đọc có thể bị bỏ qua. Các tháng đã tách của bảng thao tác cần rà ở kho lưu trữ.

## Phân loại và xử lý

| Mã | Việc cần kiểm |
| --- | --- |
| `MISSING_TX` | Có phân vùng trực tuyến nhưng thiếu giao dịch. So biên nhận và nhật ký gốc, kể cả trường hợp ví chưa mở. |
| `CHECK_PARTITION` | Mã nằm ngoài các phân vùng giao dịch đang gắn. Kiểm tháng, kho lưu trữ và kế hoạch bảo trì trước khi kết luận thiếu. |
| `WRONG_KIND` | Mã thao tác trỏ sang nghiệp vụ khác. Tra cả hai mã trong nhật ký. |
| `WRONG_STATE` | Lượt tức thời không ở trạng thái đã ghi hoặc đã từ chối vì thiếu tiền. |
| `HASH_MISMATCH` | Dấu kiểm nội dung khác nhau. Tìm lệnh gốc, mã người chơi và thông số lượt. |
| `INVALID_DEBIT` | Tài khoản ghi nợ không tồn tại, sai loại, tiền tệ hoặc phân vùng. |

Giữ lại cả hai mã trong hồ sơ kiểm tra có giới hạn quyền đọc. Không xóa dấu cũ, đổi chủ hoặc phát sinh bút toán từ kết quả dò. Mỗi dòng hiển thị lỗi đầu tiên tìm được. Công cụ chỉ kiểm liên kết có trong bảng thao tác. Cần đối chiếu riêng với ý định gốc của phòng, lịch sử thanh toán và tổng sổ để xác nhận đúng người và số tiền.
