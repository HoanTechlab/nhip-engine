# 0081 · Giới hạn số lần đọc lại khi sảnh thay đổi liên tục

Áp dụng ngày 19/12/2026 cho NH-05. Điều chỉnh cách xử lý tín hiệu trên ứng dụng tại [quyết định 0080](0080-directory-watch.md). Giữ giao thức, quyền truy vấn, danh sách phòng và cách nhận thông báo.

## Bằng chứng và lựa chọn

Trong [bài thử 16 phòng](../../../../client/packages/net/test-integration/directory-measure.it.ts), 128 lần đổi ghế cách nhau 520 mili giây. Đọc lại sau 100 mili giây cho mỗi đợt thông báo cần 129 lần đọc, so với 13 lần khi đọc theo chu kỳ 6 giây. Thử giới hạn hai giây cần 35 lần đọc. Ba người xem đều thấy đủ 128 thay đổi. Mức trễ mà 99% mẫu không vượt lần lượt khoảng 0,61 giây, 5,91 giây và 2,01 giây. Đây là kết quả đo ban đầu để chọn phương án, không phải cam kết độ trễ.

Chọn hai giây để giảm lượng đọc khi sảnh bận. Người đang xem có thể thấy chỗ đã có người ngồi trong thời gian chờ cập nhật. Việc nhận ghế luôn do máy chủ quyết định trong giao dịch. Sảnh chỉ cung cấp thông tin tham khảo.

## Cách áp dụng

- Tin đầu tiên đặt lịch sau 100 mili giây. Hai lần đọc do thông báo cách nhau ít nhất 2 giây. Các tin đến trong lúc chờ giữ nguyên hạn, kể cả khi đến liên tục. Nếu đang đọc, đánh dấu để đọc lại sau khi hoàn tất.
- Đọc khi mở sảnh, người dùng làm mới và khi kết nối lại không phải đợi giới hạn này. Hủy lịch khi rời sảnh, xóa hạn của phiên trước. Giữ đối chiếu sau 30 giây nếu im lặng và chu kỳ 6 giây với cổng cũ.
- Khi cần hoàn tác, dùng cách hẹn 100 mili giây của 0080. Không cần đổi dữ liệu hay nâng cổng. So số lần đọc, dung lượng khung và độ trễ theo cùng kịch bản trước khi thay tham số. Không kỳ vọng thấy từng trạng thái trung gian khi một ghế đổi nhiều lần trong một khoảng gom.
