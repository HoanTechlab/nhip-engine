# 0054 · Tách hàng chờ chat, ghế và danh sách phòng

Chấp nhận ngày 15/12/2026. Phạm vi K3, K3a, K6.

Bộ nhận NATS chỉ phân tuyến, không chờ PostgreSQL. Một luồng dành cho danh sách phòng. Hai luồng cho chat, hai cho ghế và bàn. Dùng tối đa năm truy vấn đồng thời từ ba nhóm này trong nhóm 12 kết nối của tiến trình phòng. Khóa tại PostgreSQL và kiểm quyền tại nơi ghi vẫn quyết định kết quả giữa các máy.

Trong một tiến trình, xử lý lần lượt gửi, kiểm duyệt và lịch sử cùng kênh. Ghế và lệnh bàn chọn tay theo mã phòng. Tìm ghế tự động theo mã người chơi. Mỗi lượt lấy một việc của một khóa, xếp lượt tiếp theo sau các khóa khác đang chờ. Tối đa 64 việc mỗi khóa kể cả việc đang chạy. Chat và ghế mỗi nhóm tối đa 128 việc. Danh sách phòng tối đa 64. Giới hạn khung 64 KiB khớp mặc định tại cổng.

Trả `RATE_LIMITED` và hẹn thử sau một giây khi đầy. Việc chờ từ một giây trong hàng sẽ không được phép bắt đầu. Mỗi lần chờ khóa của giao dịch chỉ được 1.200 ms. Danh sách phòng giới hạn truy vấn hai giây. Đây là giới hạn theo từng bước, không phải cam kết tổng thời gian. Khi đóng, ngừng nhận cả ba nhóm trước khi chờ xử lý nốt.
