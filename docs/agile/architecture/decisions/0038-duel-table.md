# ADR-0038. Bàn hai người, lựa chọn kín và quyết toán

Ngày 14/12/2026. Dựa trên ADR-0035, 0036 và 0037.

## Phạm vi

Một mẫu cố định cho hai người, không thay đổi các phòng đang chạy. Chỉ phòng khai báo
`room_seating` với hai ghế và cấu hình `duel_table` mới có điều khiển bàn. Dịch vụ phòng
và ví dùng hai cơ sở dữ liệu riêng. Luồng lệnh số 34 của ứng dụng yêu cầu đang ở trong phòng.
Dịch vụ ví nhận lệnh nội bộ cho phân vùng bàn qua NATS. Không cung cấp API sửa số dư.
Tách quyền phát vào kênh ký quỹ khỏi kênh ứng dụng khi triển khai dịch vụ.

## Vòng đời

1. Giữ ghế có hạn, chưa trừ tiền. Khi xác nhận, so mức mua chỗ, loại tiền, mức cho ván, phí
   và mã giữ thuộc chính người gửi. Chỉ cho vào khi phòng có chủ còn hiệu lực, đang nhận khách
   và trạng thái nhận tiền bình thường. Từ chối xác nhận hoặc trả ghế bằng lệnh ghế miễn phí.
2. Lưu mã hành động và quyết định trước khi gọi ví. Một người có một lần vào còn hiệu lực.
   Giao dịch ví khi đang chuyển chưa cho chơi. Nếu thiếu tiền thì trả lại vị trí. Hết thời gian
   đợi người thứ hai hoặc rời trước khi hai bên sẵn sàng thì hoàn nguyên số ký quỹ.
3. Bắt đầu ván khi cả hai đã nạp đủ. Khoá theo mã bàn trong PostgreSQL, cùng mốc giờ kết thúc
   khi đổi tiến trình. Chỉ nhận lựa chọn đầu tiên của đúng người trong đúng ván trước hạn. Mã
   thao tác đã ghi kiểm lại cả tài khoản và dữ liệu trước khi phát lại. Tài khoản khác không thấy
   mã ghế, số hoàn hay lựa chọn riêng, kể cả đọc lại ảnh từ cổng khác. Không phát nội dung riêng
   vào kênh chung. Yêu cầu rời sau khi ván mở không huỷ quyền của đối thủ.
4. Khi đủ lựa chọn hoặc đã hết giờ, lưu quyết định rồi chuyển tới ví. Ba lựa chọn là đá, giấy
   và kéo. Mỗi lựa chọn thắng một, thua một. Khi hoà hoặc thiếu lựa chọn thì không thu phí.
   Mỗi lần vào chơi một ván, tự hoàn số còn lại. Chỉ trả vị trí khi đã xác nhận ví hoàn xong.

## Phục hồi và vận hành

Mã vào, trả và quyết toán bền, được tạo độc lập với mã máy khách. Nhiều tiến trình có thể
thử lại cùng quyết định. Dùng khoá hàng trong cơ sở dữ liệu phòng cho quyết định và kiểm
quyền ghi của chủ phân vùng tại ví. Không giữ giao dịch cơ sở dữ liệu phòng khi gọi ví.
Không cấp hai cấu hình cùng mã bàn trong các miền dữ liệu khác nhau dùng chung một sổ.
Dừng nhận mới trước khi thay mức, thay luật hoặc quay lui. Chờ hết dòng chưa hoàn tiền
và kiểm đủ số ván, phí, chênh lệch trung chuyển, sổ và số còn giữ. Không xoá mã chống trùng.

Bản thử dùng bộ quét định kỳ, chưa đo công suất nhiều bàn. Không phải trình nạp luật tuỳ ý
cho mọi loại bàn. Lựa chọn riêng nằm trong cơ sở dữ liệu phòng, cần kiểm soát quyền truy cập,
thời gian lưu và sao lưu trước khi triển khai.
