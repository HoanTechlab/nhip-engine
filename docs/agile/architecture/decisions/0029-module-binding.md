# ADR-0029. Ghim bản luật và giới hạn dữ liệu riêng

Ngày 14/12/2026. Bổ sung ADR-0021 và ADR-0028 cho E6.

Ghim SHA-256 của gói luật triển khai, loại phòng, mã ví, phiên bản, độ dài cửa và phạm vi đọc.
Khi đăng ký, cấp một mã cho từng ràng buộc. Khi xin nhận phòng, kiểm mã này dưới khoá chia sẻ
trước khi cấp thế hệ chủ. Bản cũ không có mã chỉ được nhận phòng chưa ghim. Việc chuyển đổi từ V11
cần dừng chủ cũ và đăng ký lại đúng gói đã kiểm chứng. Không suy ngược băm từ lịch sử.

Chỉ dùng gói tin cậy. Kiểm phụ thuộc trực tiếp trước khi tạo luật. Không dùng việc kiểm tĩnh để
thay thế cách ly mã không tin cậy. Ảnh công khai vẫn chỉ chứa dữ liệu luật cho phép công khai.
Phần riêng chỉ được tính cho tài khoản đã xác thực và có quyền thành viên từ cổng.

Nâng từng phòng khi đã ngừng nhận, không còn chủ hoạt động và đã đến ranh giới an toàn.
Khớp phiên bản và vị trí dự kiến, kiểm công việc tiền đã kết thúc, ghi dấu chuyển phiên bản,
thay mã nhận phòng và lưu lịch sử trong một giao dịch. Không hạ phiên bản, đổi loại, đổi mã ví
hay đổi quyền trong lệnh nâng. Bản mới phải khai báo đọc được dữ liệu cũ nếu phải diễn giải lại.
Mã cũ hoặc không khớp không được nhận quyền kể cả khi đã xác minh trước lúc nâng.
