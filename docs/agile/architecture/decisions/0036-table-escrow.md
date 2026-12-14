# ADR-0036. Ký quỹ theo lần nhận ghế và quyết toán bàn

Ngày 14/12/2026. Mở rộng ADR-0035.

`TableEscrow` là giao diện nội bộ của ví. Chỉ gọi bằng quyết định đã được chủ phòng ghi.
Mã thao tác, mã bàn và loại thao tác được giữ cùng giao dịch. Chủ phân vùng của bàn giữ
quyền ghi trong giao dịch. Lệnh vào, quyết toán và rời nối tiếp nhau theo bản ghi bàn.

## Dòng tiền

- Vào bàn tạo một tài khoản loại 8, cùng phân vùng với bàn. Mỗi lần nhận ghế có tài khoản
  riêng. Không được cấp trùng vị trí hoặc cấp hai ghế cho cùng người tại một bàn. Mỗi bàn
  dùng một loại tiền. `FUNDING` chưa cho phép chơi. Chỉ `ACTIVE` sau chặng ghi có vào ghế.
- Chủ bàn chuyển thay đổi từng ghế bằng mã nhận ghế, có cả phí. Mã ván phải kế tiếp, tổng thay
  đổi và phí phải bằng 0. Khoản giảm không được vượt số đang ký quỹ. Ghi mọi ghế, phí,
  các bút toán và mốc ván trong một giao dịch. Phí vào tài khoản loại 4 của bàn. Gửi lại sau đổi
  chủ kiểm cả mã ván, mã thao tác và nội dung. Kết quả khác bị từ chối.
- Rời khoá ghế khỏi quyết toán. Tiền sang trạng thái `RETURNING`, chỉ về đúng người đã nạp.
  Không tạo bút toán bằng 0 khi hết tiền. Trả xong là `CLOSED`. Có thể nhận lại vị trí đã đóng
  hoặc bị từ chối với mã mới. Lệnh cũ không có quyền với lần nhận ghế sau.
- Ghế cập nhật trực tiếp trong giao dịch của chủ bàn, không có khoản chờ cộng. Loại tài khoản
  này không chạy bộ cộng dồn, không thể làm nguồn cộng tiền tự do. Chỉ thay đổi tài khoản
  người chơi mới phát số dư cá nhân. Ghế và số dư riêng không phát chung.

## Hạn chế và phục hồi

Chưa tự quyết định có được rời khi còn ván chơi. Nghiệp vụ bàn phải hoàn thành hoặc huỷ
ván, ghi quyết định trước khi ra lệnh hoàn. Nếu yêu cầu hoàn và quyết toán tranh nhau,
giao dịch thắng khoá quyết định thứ tự. Khi ngừng, chặn nhận mới, xử lý hết lệnh chuyển
đang dở và kiểm sổ cho từng bàn. Không hạ lược đồ khi đang giữ ký quỹ.
