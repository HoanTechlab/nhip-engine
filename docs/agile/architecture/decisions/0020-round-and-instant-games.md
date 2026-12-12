# ADR-0020. Ván chung và lượt tức thời trên cùng runtime

## Quyết định

- Bầu cua dùng một actor theo phòng. Hạn nhận cược, phiên bản luật, ba mặt xúc xắc, ý định tiền và các lần
  chốt nằm trong journal có thế hệ chủ. Tới hạn, chỉ vé đã ghi nhận giữ thành công được tính thưởng. Chủ
  mới giải quyết khoản dở rồi tiếp tục từ kết quả đã lưu. Lab dùng một cửa cho mỗi lệnh, 12 giây nhận cược
  và phí 2% trên phần lãi của cửa thắng.
- MiniPoker dùng cùng quyền sở hữu phòng. Actor ghi `SPIN_INTENT` kèm năm lá, tiền thưởng, đóng góp hũ
  và cờ trúng hũ rồi mới gọi ví. PostgreSQL thực hiện trừ, trả thưởng và góp hũ trong một giao dịch.
  Hũ dành riêng theo loại tiền. Khi trúng, khoá dòng tài khoản hũ và trả phần số dư đã áp dụng, ghi đủ
  bút toán của cùng mã lượt. Gửi lặp dùng bút toán phần hũ đã trả để trả lại đúng kết quả.
- Nhóm thưởng MiniPoker lấy trọng số từ `GenerationMiniPoker` của nguồn trước. Kết quả rút chỉ phụ thuộc RNG.
  Các nhóm sinh năm lá đúng loại và không lặp lá. Lab góp 1% mỗi lượt và lấy hũ đã đóng góp làm giải.
  Cần xác nhận toán game, mức hũ khởi điểm và chính sách từng mệnh giá trước phát hành.
- Cổng độ trễ dự phòng dùng chung ngân sách cho ý định cược và ý định quay. Ghi kết quả, bù tiền và huỷ
  khoản giữ tiếp tục theo journal. Lượt trúng hũ dùng nhánh thông điệp nội bộ riêng để worker cũ từ chối
  lệnh chưa hỗ trợ.
- Mã lệnh và trường bổ sung tương thích giao thức hiện có. Triển khai hai room replica và worker mới trước khi
  cấp phòng game mới. Sau khi journal có sự kiện game, bản rollback của room phải đọc được các loại sự kiện
  và phiên bản snapshot đã ghi. Phòng mẫu dùng dữ liệu và định dạng trước đó.

## Kiểm chứng

Chạy đúng một phiên WebSocket để vào cả hai phòng, chuyển quyền từng phòng sang ô kia rồi phát lại mã lệnh.
Đối soát khoản chốt theo xúc xắc đã ghi và tiền trả theo biên nhận MiniPoker. Kiểm trúng hũ đồng thời qua hai
làn ví, mất phản hồi sau commit và vé giữ tiền sát hạn bị loại. Số đo triển khai nằm trong
[biên bản hai game P1](../../sprints/P1-GAMES.md).
