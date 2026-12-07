# ADR-0019. Phân công phòng theo ô và phục hồi lớp dữ liệu vùng

## Bối cảnh

Phép thử trước đã phục hồi khi tắt VM ứng dụng. Cắt riêng liên kết NATS có thể để tiến trình game chạy và
tiếp tục gia hạn ở PostgreSQL. Phép thử PostgreSQL cũng cần tách việc cô lập bản chính cũ khỏi việc chọn
bản sao có WAL đủ để phục hồi.

## Quyết định

- PostgreSQL lưu nhóm journal, ô ưu tiên, ô dự phòng, ô hoạt động và thế hệ phân công trong `room_placement`.
  Hàm giành phòng khoá `room_head` trước khi chọn ô. Tiến trình thuộc ô hợp lệ và còn lease mới được nhận
  phòng. Giữ ô hoạt động khi còn node hợp lệ. Journal của phòng đã phân công kiểm cả thế hệ chủ và lease
  tại giao dịch ghi. Khi điều phối chuyển phòng sang ô khác, kiểm thế hệ phân công mong đợi và lease đích,
  tăng thế hệ chủ rồi trả quyền hiện tại trong cùng giao dịch. Chủ mới đọc journal và tiếp tục việc dở.
  Phòng chưa có cấu hình tiếp tục dùng hợp đồng cũ.
- Gateway và game node dùng request–reply trên kết nối leaf để kiểm đường tới bộ trả lời trên broker vùng.
  Bộ trả lời có vòng đời riêng với PostgreSQL và worker ví.
  Game node dừng gia hạn khi mất đường. Gateway phát tín hiệu rút kết nối và huỷ bộ đệm phiên có thể thiếu
  sự kiện. SDK kết nối lại, vào phòng và đọc trạng thái. Worker ví xác nhận đường đến NATS trước khi gia hạn.
- Lab dùng PostgreSQL 18.7 với hai bản sao streaming và `synchronous_commit=on`, `ANY 1` trong danh sách
  bản sao cấp vùng. Diễn tập kiểm cả hai bản sao cùng hệ thống, timeline và nguồn trước khi cắt bản chính.
  Lệnh nâng phải có bằng chứng cô lập bản cũ và chọn bản sao có WAL nhận bền xa nhất. Khi thiếu một bản sao
  trong lượt diễn tập, giữ cấu hình ghi đồng bộ và từ chối nâng. Sau khi nâng, một bản sao hợp lệ tiếp tục
  tham gia xác nhận trước khi cổng ghi có thể hoạt động. Bản cũ giữ lại tách mạng và được dựng lại từ bản
  chính mới ở volume khác. Ứng dụng dùng danh sách địa chỉ PostgreSQL và chọn bản chính qua pgJDBC.
  [Sao chép đồng bộ PostgreSQL](https://www.postgresql.org/docs/18/runtime-config-replication.html) ·
  [Hàm WAL và nâng bản sao](https://www.postgresql.org/docs/18/functions-admin.html) ·
  [Chọn bản chính trong pgJDBC](https://jdbc.postgresql.org/documentation/use/)
- Bật giữ dòng outbox bằng `BZN_WALLET_RETAIN_BALANCE_EVENTS=true` trên mọi worker của ledger cần phục hồi
  stream. Dòng vẫn được đánh dấu đã phát. Mỗi lượt phát lại lưu mã lượt, điểm bắt đầu, điểm cuối và mốc
  đã xử lý. Cập nhật mốc cùng giao dịch đưa dòng về hàng chờ. Thế hệ phát tăng để ACK cũ không thể xác
  nhận một lượt phát mới. Client và bên tiêu thụ dùng lại `eventId`, phiên bản số dư và ảnh chụp để đồng bộ.
  Lịch sử bắt đầu khi toàn bộ worker bật lưu, trong thời gian còn giữ các phân vùng outbox.
- Khi bật D-V2-12, tiến trình giám sát ghi nhịp sống ở bản chính và đọc nhịp sống đã áp trên bản sao bất
  đồng bộ. Mẫu đi kèm định danh cụm và timeline. PostgreSQL dùng cùng một ngân sách vé mới cho mọi ô,
  hạ theo ngưỡng 5 giây và đóng ở ngưỡng 30 giây, khi mất mẫu hoặc mẫu quá hạn. Vé đã ghi ý định vẫn
  được phục hồi và quyết toán. Chỉ người vận hành mở lại sau khi thấy mẫu khoẻ ổn định. Bản sao bất đồng
  bộ đứng ngoài tập xác nhận nội vùng. Ghi lỗi từ cổng theo mã tạm thời để SDK thử lại cùng mã lệnh.

## Hệ quả và cách kiểm

Lab chứng minh quy trình trên tiến trình và đĩa riêng trong một máy. Hạ tầng đích vẫn cần lưu bản sao ở
miền lỗi riêng, cấu hình an toàn của operator, quyền NATS theo chủ đề và kiểm chứng các cổng tải P1/P2.
Phân công phòng chuyển ô trong cùng nhóm journal. Chuyển vị trí vật lý của journal cần quy trình di chuyển
dữ liệu riêng. Các lệnh và bằng chứng nằm trong [biên bản diễn tập vùng](../../sprints/P2-REGIONAL-RECOVERY.md).
