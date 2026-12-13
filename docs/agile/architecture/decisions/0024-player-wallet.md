# ADR-0024. Mở ví trước khi phát phiên chơi

Ngày 14/12/2026. Bổ sung 0007 và 0010 cho môi trường thử tích hợp.

Định danh và ví ở hai cơ sở dữ liệu riêng. Khi mã xác minh hợp lệ hoặc phiên được gia hạn, dịch vụ
định danh yêu cầu mở đủ hai tài khoản trên kênh nội bộ theo vùng. Chỉ chủ phân vùng được trả lời thành công,
sau khi khoá quyền ghi và kiểm tra VIN, XU trong cùng giao dịch. Khoá duy nhất là chủ và loại tiền.
Lệnh không mang số tiền. Tài khoản mới bắt đầu ở 0, không được đặt lại số dư hay phiên bản cũ.

Thiếu phản hồi thì hoàn tác giao dịch phiên, trả lỗi tạm thời, cho phép thử lại bằng mã còn hạn.
Ví đã mở vẫn an toàn. Không sửa sổ khi đăng nhập. Chỉ chế độ thử định danh độc lập mới bỏ bước mở ví.
Kênh NATS này cần được giới hạn ở dịch vụ định danh và ví của cùng miền tin cậy khi triển khai.
Không dùng tài khoản thử trùng với chủ ví thật.

Kiểm hai yêu cầu đồng thời, một loại tiền có sẵn, chủ cũ bị rào và mất phản hồi sau khi đã mở.
Khi quay lui, giữ nguyên các tài khoản đã tạo và chặn cấp phiên chơi nếu không kiểm tra được ví.
