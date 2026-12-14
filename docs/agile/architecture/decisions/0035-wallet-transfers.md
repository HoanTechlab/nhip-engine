# ADR-0035. Chuyển tiền qua tài khoản trung chuyển

Ngày 14/12/2026. Mở rộng ADR-0004, ADR-0006 và ADR-0007.

## Phạm vi

Cùng cơ sở dữ liệu vật lý của ví. `WalletTransfers` là giao diện nội bộ cho dịch vụ tin cậy.
Không thêm lệnh chuyển tiền trực tiếp từ ứng dụng. Nghiệp vụ phải xác thực người yêu cầu, lưu
quyết định và cấp mã UUIDv7 trước khi gọi. Không cho tạo tài khoản đích bằng lệnh chuyển.

## Điểm ghi và thử lại

1. Chủ nguồn kiểm quyền rồi ghi `wallet_transfer` với nguồn, đích, loại tiền, số nguyên dương và
   hai mã UUIDv7 riêng. Mã yêu cầu lặp phải khớp nội dung. Lúc `REQUESTED` chưa di chuyển tiền.
2. Chủ nguồn trừ phần khả dụng và ghi đối ứng vào tài khoản trung chuyển. Nếu không đủ tiền,
   ghi `REJECTED` vĩnh viễn cho mã đó. Nếu đủ, ghi `IN_TRANSIT` cùng bút toán và thông báo.
3. Chủ đích nhận việc theo phân vùng, ghi nợ trung chuyển và cộng tiền nhận. Chỉ `COMPLETED`
   mới xác nhận xong. Không tự hoàn nguồn nếu chưa biết chặng đích đã ghi hay chưa.

Mỗi chặng khoá hàng lệnh, kiểm quyền trong thời gian còn hiệu lực và giữ khoá chia sẻ
`partition_head` đến khi kết thúc giao dịch. Chặng đích có thể chạy khi tiến trình nguồn đã dừng.
Mỗi thay đổi số dư người chơi ghi sự kiện cùng giao dịch. Lỗi ở bất kỳ bước nào sẽ hoàn tác
toàn chặng. Mỗi lệnh có tối đa hai lần thay đổi số dư, không chuyển phần đang giữ.

Tài khoản trung chuyển loại 7 riêng theo loại tiền. Chỉ thêm bút toán chờ theo cơ chế tài khoản
cộng dồn. Không thể lấy làm nguồn cho lệnh cộng tiền. Kiểm `wallet_transfer_audit` trong cùng
ảnh đọc với sổ. Giá trị đã áp dụng cộng phần đang chờ phải bằng đúng tổng đang chuyển.

## Vận hành

Mỗi tiến trình ví duyệt tối đa 64 mã một lượt, nghỉ 200 ms giữa các lượt. Con trỏ quay vòng để
lệnh lỗi không giữ mã mới. Nếu phân vùng tạm mất chủ, lệnh giữ nguyên trong cơ sở dữ liệu.
Đối chiếu các mã tồn lâu và chênh lệch trước khi xử lý sự cố. Khi cần dừng, ngừng tiếp nhận,
đợi các chặng đang chuyển ghi xong, kiểm sổ, giữ bảng và mã bền. Không xoá mã để gửi lại.
Chưa chạy phép đo công suất hoặc mất vùng cho đường chuyển này.
