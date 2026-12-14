# ADR-0030. Chọn phiên bản khi bắt tay

Ngày 14/12/2026. Áp dụng cho cổng WebSocket và thư viện kết nối.

Giữ số trường hiện có. Trường 3 của HELLO là phiên bản thấp nhất, mặc định 1 khi vắng.
Trường 4 mới là bản cao nhất, khi vắng bằng bản thấp nhất. Cổng chọn bản chung lớn nhất giữa
1 và 2, từ chối dải đảo hoặc không giao nhau. Mỗi kết nối chỉ bắt tay một lần.
Máy khách mới gửi 1 và 2, cổng cũ đọc được 1. Kiểm bản trả về trước khi gửi thông tin đăng nhập.

Phản hồi công bố số byte tối đa cổng nhận, tính cả vỏ protobuf. Máy khách giới hạn ở 64 KiB,
dùng giá trị nhỏ hơn nếu có. Với V1 thiếu trường này, dùng 64 KiB. Trước khi lưu lệnh chờ,
dành đủ chỗ cho số yêu cầu lớn khi nối lại. Cả hai bản chưa dùng nén. Số thứ tự sự kiện,
cờ và lỗi không được đặt bởi máy khách.

Mã nghiệp vụ UUIDv7 chỉ nằm trong trường 1 của nội dung đặt vé, quay hoặc lệnh trạng thái.
Từ chối kể cả khi trường đơn lặp cùng giá trị. Thư viện kiểm khớp mã lưu và mã gửi trước
khi ghi và khi đọc lại. Lệnh tồn tại từ trước nhưng không hợp lệ hoặc vượt trần mới được giữ
trong kho đúng tài khoản và báo lỗi để đối soát. Không tự suy ra đã thất bại.
Khi gặp lỗi tạm thời, chờ ít nhất khoảng máy chủ yêu cầu rồi thử cùng mã.
Khi chưa biết kết quả cũng dùng đúng mã và nội dung ban đầu.

Kiểm bằng máy khách V1, V2 trên cổng Java, máy chủ V1 mô phỏng và hai cổng từ TypeScript.
Kiểm lược đồ với phiên bản trước khi gộp. Hạ một đầu về V1 vẫn dùng được câu lệnh chung.
