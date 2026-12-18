# Sảnh chung của Mật Hội

Bản phân tích ngày 18/12/2026. Ưu tiên hiện tại là hoàn tất cuộc gọi trong phòng. Đây là đề xuất cho bước sau, chưa mô tả chức năng đã phát hành.

## Mục đích lần ghé đầu

[Trang chủ Đấu Trí](https://dautri.com/) đưa danh mục trò chơi ra ngay đầu trang. [Trang Gián Điệp](https://dautri.com/gian-diep) nêu ngay quy mô nhóm và cách mời bạn. Hai điểm này giúp người mới trả lời nhanh hai câu hỏi “Mình chơi được gì?” và “Nhóm của mình có chơi được không?”. Cần kiểm chứng riêng mức độ hữu ích của từng vị trí nút qua sử dụng thực tế.

Mật Hội nên mở thẳng sảnh ở trang chủ. Giữ nền đêm, một thanh điều hướng, danh sách game và một vùng trò chuyện. Người chơi mở liên kết mời vẫn đi thẳng tới đúng phòng. Không bắt họ tìm lại phòng trong danh sách hay đóng hộp đăng nhập mới xem được trò chơi.

| Ý định của người chơi | Vị trí và hành động | Phản hồi cần thấy |
| --- | --- | --- |
| Vào nhanh với bạn | Trên cùng có hồ sơ khách, tên có thể đổi và nút **Đăng nhập**. Cho phép chơi với tư cách khách. | Phân biệt tên hiển thị và tài khoản đã xác thực. Nêu rõ phạm vi lưu phiên khách. |
| Tìm trò cho nhóm | Mỗi thẻ chỉ có hình riêng, tên, thể loại, số người, thời lượng tham khảo nếu có dữ liệu và một nút vào game. | Chỉ công bố game thực sự mở. Thẻ Gián Điệp ghi 3–12 người, chơi vui. |
| Rủ người chưa quen | Trên máy tính đặt chat sảnh bên phải. Điện thoại dùng nút có nhãn và số tin chưa đọc, mở bảng trò chuyện vừa màn hình. | Hiện nơi sẽ gửi trước khi nhập. Giữ nháp theo kênh. Tin nhắn đến không cướp tiêu điểm hoặc tự cuộn nếu người chơi đang đọc đoạn cũ. |
| Chọn phòng hoặc mở lời mời | Chọn trò mới vào danh sách phòng, tạo hoặc nhận vé. | Giữ danh tính sảnh và tên hiển thị. Lời mời riêng không đưa mã vé vào chat hoặc nhật ký. |
| Nói chuyện trong phòng | Chỉ xin mic khi người có quyền chủ động tham gia. Mic, loa và rời gọi ở cùng một vị trí, tách khỏi rời phòng. | Phân biệt đang nói, đã mở mic, mic tắt và mình đã ẩn tiếng ai. Rời phòng hoặc mất kết nối thì dừng thu. |
| Quay lại | Điều hướng về sảnh qua tên thương hiệu hoặc nút quay lại. | Giữ danh tính cùng kênh sảnh, xóa dữ liệu riêng của phòng đã rời. Nếu đang chơi, báo rõ tác động của rời ván. |

## Thứ tự triển khai đề xuất

1. Thay danh mục tĩnh bằng sảnh dùng kết nối của engine. Cùng một phiên cho trang chủ và game. Danh mục nhận cấu hình riêng để mở rộng game mà không sao chép xác thực hoặc chat.
2. Duy trì phiên khách trong bộ nhớ trong lúc chuyển màn hình. Không lưu khóa đăng nhập vào bộ nhớ lâu dài của trình duyệt. Nối đăng nhập, đăng ký, xác minh và đăng xuất với dịch vụ định danh riêng của game. Ở cụm hiện tại, mã một lần chỉ vào hộp thư nội bộ. Cần kênh chuyển mã thực tới chủ tài khoản trước khi công bố đăng nhập thành viên. Không đưa hộp thư nội bộ ra Internet hay dùng tài khoản quản trị Hub.
3. Dùng chat sảnh chung, tách chat phòng theo quyền. Xử lý gửi lặp, mất kết nối, người bị hạn chế, báo cáo và chặn quấy rối. Không hiển thị số người trực tuyến hoặc số phòng nếu dữ liệu không đáng tin.
4. Khi có thêm game, thử tìm kiếm và bộ lọc theo số người, thể loại và hình thức chơi. Khi danh mục chỉ có một trò, không thêm thẻ trống hoặc mục chưa mở.

## Điều kiện nghiệm thu

- Kiểm tra khách mới, người đã đăng nhập và người vào từ liên kết mời. Cả ba luồng đều có đường đi ngắn đến trò chơi hoặc phòng đích.
- Hai máy thấy cùng lịch sử sảnh, gửi nhận đúng một lần, chuyển trò không mất tên. Tin riêng không xuất hiện trong sảnh. Quay lại không mở mic hoặc phát âm thanh của phòng cũ.
- Thử bàn phím, màn hình hẹp 320 px, màn hình rộng, chữ lớn, giảm chuyển động và mất mạng khi đang nhập. Khi chat mở, người chơi thấy đúng tiêu đề kênh và có thể trở về game bằng một thao tác.
- Đánh giá bằng thời gian tìm được game, tỷ lệ vào được phòng sau khi mở lời mời, lỗi gửi sai kênh và tỷ lệ bỏ cuộc khi đăng nhập. Chỉ tổng hợp số liệu cần thiết, không lưu nội dung thoại, mật khẩu hay vé mời.
