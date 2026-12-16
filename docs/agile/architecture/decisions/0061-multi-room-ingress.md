# 0061 · Chia sẻ đường nhận lệnh, giữ thứ tự từng phòng

Chấp nhận ngày 16/12/2026. Phạm vi K2, K3, K3a, K6, K7.

## Quyết định

Phòng dùng chung bộ nhận NATS của nút. Mỗi phòng vẫn đăng ký đúng hai địa chỉ, một địa chỉ chia tải và một địa chỉ riêng theo tên nút. Bên gửi giữ nguyên giao thức. Chi phí đăng ký vẫn tăng theo số phòng. Số bộ nhận và luồng kiểm quyền trên một nút được giữ cố định.

- Hai hàng đợi phân phòng luân phiên khi nạp danh mục. Mỗi hàng có tối đa 512 lệnh đang chờ. Mỗi phòng có 128 suất tính cả thao tác đang tra quyền, tách khỏi hạn mức 256 trong bước đưa lệnh vào hộp thư. Trả lỗi quá tải trước khi vào hàng đầy. Lệnh chờ từ một giây trở lên không được bắt đầu tra quyền.
- Lấy tối đa 64 yêu cầu đã sẵn sàng trên cùng hàng. Đọc chủ, thế hệ, trạng thái nhận người và quyền theo từng cặp người chơi và thời điểm cấp phiên. Giữ nguyên thứ tự, kể cả khi mã trùng hoặc phòng chưa tồn tại. Hủy lô tra cứu nếu mất kết quả. Không lưu quyền qua lần đọc khác.
- Nếu chủ ở cùng nút, dùng kết quả vừa đọc. Nếu ở xa, chuyển nguyên địa chỉ trả lời, tiêu đề và nội dung đúng một lần. Đích tra lại quyền. Khi chủ lại đổi, trả mã phòng đã chuyển. Vẫn kiểm tư cách thành viên, cờ gói tin, mã thao tác, giai đoạn phục vụ và thế hệ của phòng. Quyền ghi được kiểm ở PostgreSQL tại lúc ghi.
- Dành riêng một kết nối tới cùng cơ sở dữ liệu cho gia hạn quyền nút. Cần dự trù tối đa 13 kết nối mỗi tiến trình phòng, gồm 12 dùng chung và một cho gia hạn. Khi mất vùng hoặc hết hạn, các điều kiện dừng cũ tiếp tục áp dụng.

## Nhật ký và sảnh

Mở rộng [0042](0042-room-journal-batch.md) bằng V21. Mỗi lô chỉ thuộc một phòng và một loại bản ghi liên tiếp, tối đa 64, không đợi đủ số lượng. Cho phép cả ý định lượt tức thời (13) và kết quả của lượt (14) trong các lô riêng. Gọi hàm ghi hiện hữu cho từng mục trong cùng giao dịch để giữ rào thế hệ, số thứ tự và kiểm tra dự phòng. Nếu một mục bị chặn thì cả lô hoàn tác. Chỉ gọi ví sau khi ý định được ghi bền và chỉ trả kết quả sau khi ghi xong kết quả. Khi mất phản hồi phải đối chiếu đủ lô trước khi đi tiếp.

Điều chỉnh [0054](0054-lobby-queue-isolation.md). Một lần đọc và mã hóa một trang công khai phục vụ các yêu cầu cùng con trỏ đã chờ trước lúc đọc. Người đến sau truy vấn lại, mỗi người có thời hạn chờ riêng. Tối đa 512 người chờ kể cả đang đọc, 64 việc đọc. Không áp dụng cách chia sẻ này cho dữ liệu cá nhân.

Chat dùng bốn luồng, tối đa 320 việc gồm việc đang chạy, mỗi kênh tối đa 64. Ghế và bàn dùng hai luồng như trước. V22 gom giao dịch gửi tin vào một lời gọi PostgreSQL, giữ thứ tự khóa người chơi rồi kênh, kiểm phòng còn hoạt động, cấm chat, từ khóa, giới hạn tần suất và giữ 50 tin gần nhất. Chỉ phát tin sau khi giao dịch đã ghi xong. Đọc lịch sử và kiểm duyệt vẫn đi cùng hàng của kênh.

## Phương án đã cân nhắc

Giữ hai bộ nhận cho từng phòng dễ cài đặt nhưng tăng số luồng theo số phòng. Đăng ký mọi địa chỉ bằng ký tự đại diện có thể nhận nhầm phòng của danh mục khác. Dùng bộ nhớ đệm cho quyền có thể giữ phiên đã thu hồi. Tăng thời hạn chờ chat che khuất độ trễ. Chọn bỏ lần chuyển thừa tại nút chủ, ghép những lần đọc đã chờ sẵn và rút ngắn giao dịch gửi tin.

## Phát hành và quay lại

Áp dụng V21 và V22 của nhật ký phòng trước khi nâng dịch vụ phòng. Kiểm tra ngân sách kết nối và quyền thực thi hàm trên bản sao trước. Nếu cần quay lại, dừng nhận lệnh mới, chờ xử lý xong rồi trả dịch vụ về bản trước và giữ hai bản nâng cấp dữ liệu. Từng bản ghi và mã lệnh giữ nguyên định dạng. Không thay đổi phiên bản dữ liệu ví. Phép thử nhiều phòng dùng [bộ đo cục bộ](../../../../tools/bench/engine-local/README.md).
