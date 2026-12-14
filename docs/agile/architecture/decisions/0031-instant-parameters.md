# ADR-0031. Nhận tham số trước khi rút kết quả lượt

Ngày 14/12/2026. Bổ sung ADR-0026, 0028 và 0030.

Lượt không cần tham số giữ lệnh 3001. Lượt có tham số dùng 3002, trường 4 của cùng thông điệp,
từ 1 đến 1.024 byte. Bản cũ từ chối lệnh chưa biết, tránh trừ tiền theo lựa chọn mặc định.
Máy khách kiểm cả trước khi lưu và lúc phát lại. Luật cũ từ chối tham số không rỗng.

Sao chép đầu vào trước khi xếp hàng và khi gọi luật. Chỉ nhận sau khi kiểm mã, người, tiền,
số lượng, lựa chọn và khả năng nhận việc. Ghi kết quả, phiên bản và SHA-256 của tham số trước
khi gọi ví. Khi nhận lại cùng mã, đối chiếu cả dấu vết tham số. Đầu vào trống giữ băm cũ.
Không ghi lựa chọn nguyên bản vào nhật ký. Kết quả công khai hoặc trả cho người chơi vẫn theo luật.

Dữ liệu mới dùng ý định V4, ảnh V7 và biên nhận V3. Đọc lại mọi định dạng trước. Cần nâng tất cả
chủ ứng viên của phòng trước khi bật lệnh 3002. Dừng nhận lệnh mới nếu phải quay lui và giữ bản
đọc được các định dạng đã ghi. Không hạ chủ về bản chưa hiểu lựa chọn của lệnh cũ.
