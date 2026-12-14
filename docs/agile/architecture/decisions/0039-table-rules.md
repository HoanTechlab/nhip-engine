# ADR-0039. Tách luật xác định kết quả bàn khỏi dịch vụ phòng

Ngày 14/12/2026. Bổ sung [ADR-0038](0038-duel-table.md) và ràng buộc phiên bản E6.

## Quyết định

Mẫu trước đã chạy được một ván nhưng dịch vụ bàn tự so hai lựa chọn. Đưa phép so vào
`TableRules` trong gói luật. Một module nhận hai số từ 1 đến 3 và trả về ghế thắng hoặc
hoà. Không truyền mã người, số dư, mức ký quỹ hay phí vào phép so. Luật phải cho cùng
kết quả với cùng đầu vào, không gọi mạng, ví hoặc lấy ngẫu nhiên trong lúc tính.
Khi thiếu lựa chọn, bộ xử lý hoàn hai bên mà không gọi phép so.

Dùng cùng kiểu lưu trữ `state` và mã ví trò chơi bằng 0. Bút toán vẫn đi theo phân vùng
ký quỹ của bàn. Giữ dữ liệu riêng ở luồng lệnh bàn, từ chối thao tác qua lệnh trạng thái.
Máy chủ chỉ lập lịch cho phòng được gắn luật bàn và kiểm đúng gói, phiên bản, mã ghim
trong giao dịch quyết định. Chỉ môi trường thử tự tạo phòng không ghim. Quyết định đã
ghi được phát lại nguyên trạng. Nếu luật không trả được kết quả thì dừng quyết toán đó,
ghi lỗi và giữ nguyên dữ liệu để xử lý, không tự đổi kết quả.

Phòng đang bảo trì chỉ nâng gói khi mọi khoản đã về ví hoặc bị từ chối. Kiểm trong cùng
giao dịch khoá cấu hình phòng. Khi đã cấu hình bàn, không chuyển sang gói không có luật
bàn. Vẫn phải dừng nhận người mới và chờ hoàn tiền trước khi thay điều kiện.

Phạm vi là vòng đời hai ghế, một lựa chọn kín mỗi bên mỗi ván. Số ghế, số bước và định dạng
lựa chọn khác cần hợp đồng mới.
