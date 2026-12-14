# ADR-0028. Hạn ván và phiên bản của kết quả

Bổ sung ADR-0020 và ADR-0027 cho E5. Quyết định ngày 14/12/2026.

Mỗi mốc hết hạn dùng bộ mã phòng, số ván, bước và thời điểm UTC. Chủ dùng giờ PostgreSQL ở lần
phục hồi, sau đó cộng thời gian đơn điệu. Mô phỏng không có giờ cơ sở dữ liệu dùng đồng hồ tiêm.
Không sửa giờ hết hạn khi đổi chủ. Mỗi lần hẹn chỉ có một lượt gọi hợp lệ trong thế hệ đó.

Cửa đầu ghi hạn cùng sự kiện cấp cửa. Từ ván kế, sự kiện mở của phòng tự động chứa cả hạn
và phiên bản. Sự kiện kết quả chứa số đã rút, phiên bản và hạn mở lại. Phản hồi giữ tiền
được chủ xử lý từ hạn đóng trở đi phải đi qua khoá và huỷ. Không bù bằng cách gia hạn.
Không ghi khoá hay trạng thái nguồn sinh số vào nhật ký.

Đọc được cửa tách rời đời trước. Định dạng lượt tức thời cũ tương ứng luật 1. Phiên bản cao hơn
ghi rõ trong ý định, ảnh và biên nhận. Ảnh có dữ liệu mở rộng dùng định dạng 6 bên trong lớp
thu gọn 5 nếu đã lưu biên nhận. Chỉ nâng sau khi mọi chủ có thể đọc các định dạng mới.
Kiểm lùi giờ, lệch giờ giữa chủ, gọi lặp bộ hẹn, giữ đến trễ, đổi chủ giữa mở ván, phát lại kết quả.
