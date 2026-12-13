# ADR-0027. Chỉ công bố phòng sau khi xử lý xong khoản tiền đang dở

Ngày 14/12/2026. Triển khai E4 theo ADR-0004, ADR-0006 và ADR-0026.

## Bối cảnh

Chủ mới có thể đọc trọn nhật ký nhưng chưa biết ví đã xử lý lệnh gửi trước lúc mất kết nối hay chưa.
Nếu công bố phòng ngay, người chơi có thể gửi lệnh tiếp theo trong lúc khoản tiền cũ còn chờ xác nhận.
Dừng cả đồng hồ cũng không an toàn. Phòng có thể phải khoá ván và huỷ vé mà ví chưa trả lời.

## Quyết định

Một chủ phòng giữ hộp thư, thế hệ, thứ tự ghi, mã chuyển khoản, vị trí ghi bền và các lần gọi lại ví.
Bộ xử lý theo ván chuẩn bị ý định, cửa cược, chuyển ván, rút kết quả và tính thưởng. Bộ xử lý tức thời
quản lý lệnh chờ, lượt rút và phản hồi. Bộ xử lý trạng thái giữ dữ liệu riêng và hình chiếu công khai.
Chỉ `RoomHost` phát lệnh ghi sự kiện và chuyển công việc đã ghi sang ví.

Khi giành phòng hoặc mất xác nhận ghi, đọc đến đúng vị trí cuối đã cam kết. Nếu có lệnh giữ, huỷ,
chốt, bù hoặc quay chưa có kết quả, chuyển sang `RECONCILING` (đối soát). Với ván tự động đã khoá,
đợi hoàn tất việc chốt các vé đã giữ. Trong giai đoạn này tiếp tục chạy đồng hồ, xử lý phản hồi
và ghi kết quả. Cổng trả lỗi tạm thời cho lệnh mới. Chỉ chuyển sang `SERVING` (sẵn sàng) khi hết
việc cần phục hồi và kết quả cuối đã được ghi bền. Một khoản giữ thành công của ván đang mở
không phải công việc chờ phản hồi ví.

## Hệ quả và kiểm tra

Lỗi ví kéo dài có thể làm phòng chưa nhận lệnh mới. Khi ví từ chối dứt khoát một lệnh chốt đã ghi,
cần kiểm tra cảnh báo và sổ. Không đánh dấu thành công, đổi mã hoặc trả thay lần nữa.
Không thêm mã lỗi mạng, không thay đổi định dạng sự kiện hay ảnh. Bản nâng cấp vẫn cần V11 theo ADR-0026.

Kiểm trên mã cũ và mới bằng cùng đồng hồ, mã sinh, đầu vào, phản hồi ví. So băm của chuỗi sự kiện,
lệnh tiền, kết quả và ảnh V1 đến V4. Kiểm qua nửa đêm, đổi chủ lúc giữ hoặc bù, đóng ván khi mất
phản hồi và phát lại kết quả đã rút. Quy tắc kiến trúc chặn bộ xử lý tự ghi nhật ký hoặc gọi ví.
