# Sảnh chung của Mật Hội

Bản phân tích ngày 18/12/2026, cập nhật 19/12/2026. Đợt này ưu tiên đăng nhập, đăng ký và dùng một tài khoản cho mọi trò theo [quyết định 0074](../architecture/decisions/0074-player-account.md). Các đề xuất chat sảnh chung, bạn bè và danh mục động vẫn thuộc các đợt sau.

Xem [HUB-2 về Google, Facebook, liên kết và khôi phục](PLAYER-ACCESS.md) cùng [HUB-3 về thông báo Firebase](FIREBASE-NOTIFICATIONS.md).

## Tài khoản tại trang chủ

- Vào chơi ngay với tư cách khách hoặc mở hộp đăng nhập, đăng ký từ thanh đầu trang. Tên đăng nhập dài 3–16 ký tự, mật khẩu dài 12–256 ký tự, biệt danh tùy chọn.
- Đăng ký thành công mở phiên ngay. Sảnh hiển thị biệt danh và tùy chọn đăng xuất. Tải lại trang, vào Gián Điệp và làm mới phiên đều dùng chung mã người chơi. Không lưu mật khẩu hoặc mã truy cập trong bộ nhớ lâu dài của trang.
- Tài khoản là chủ ví xuyên suốt các trò. Điểm trong Gián Điệp không tạo giao dịch. Cụm web độc lập chưa nối sổ ví. Kiểm tra số dư thực hiện trên kho thử tạm bằng dịch vụ ví của engine.
- [Bài thử trình duyệt](../../../client/packages/lobby/browser/account.spec.ts) kiểm tra tên trùng, mật khẩu sai, xác nhận mật khẩu, dùng lại phiên, phòng riêng, gia hạn khi đang chơi, đăng xuất liên thẻ và đường vào của khách. Đối chiếu các kịch bản trong [hướng dẫn phát hành](../../../deploy/game-hub/README.md).

## Kết quả HUB-1 ngày 19/12/2026

| Kiểm tra | Kết quả |
|---|---|
| Tài khoản và ví | 8 bài kiểm tra định danh đạt. Trong kho tạm, sau khi ghi có 137 VIN, đăng nhập và gia hạn, số dư vẫn là 137 VIN và 0 XU. Tài khoản thứ hai không đổi. |
| Trình duyệt trên cụm dùng một lần | Chromium, Firefox và WebKit đều qua luồng đăng ký, vào phòng riêng, gia hạn ngay trong phòng, đăng xuất liên thẻ và đăng nhập lại. WebKit từng bỏ lỡ thông báo từ bộ nhớ cục bộ. Dùng thêm kênh thông báo trực tiếp giữa các thẻ và kiểm tra lại trên cả ba. |
| Web công khai | Đối chiếu tệp phát hành, kiểm tra nguồn yêu cầu và hiển thị biểu mẫu ở các chiều rộng 320, 390, 1280 điểm ảnh. Hai khách vào phòng riêng bằng liên kết mời rồi rời phòng. Không tạo tài khoản thử trên trang công khai. |
| Kiểm tra hồi quy | Bản dựng Java đạt. Bài chuyển quyền sang máy chủ dự phòng từng quá hạn khi chạy chung tải, đạt khi chạy lại riêng bộ dựng. Kiểm tra mã, kiểu dữ liệu, bài thử máy khách và tương thích giao thức đều đạt. |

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
2. Duy trì phiên khách trong bộ nhớ. Với người đã đăng ký, dùng phiên của tài khoản nền tảng. Xác minh email hoặc điện thoại và khôi phục mật khẩu cần kênh chuyển mã thực. Giữ hộp thư thử nghiệm và tài khoản quản trị Hub ngoài sảnh công khai.
3. Dùng chat sảnh chung, tách chat phòng theo quyền. Xử lý gửi lặp, mất kết nối, người bị hạn chế, báo cáo và chặn quấy rối. Không hiển thị số người trực tuyến hoặc số phòng nếu dữ liệu không đáng tin.
4. Khi có thêm game, thử tìm kiếm và bộ lọc theo số người, thể loại và hình thức chơi. Khi danh mục chỉ có một trò, không thêm thẻ trống hoặc mục chưa mở.

## Điều kiện nghiệm thu

- Kiểm tra khách mới, người đã đăng nhập và người vào từ liên kết mời. Cả ba luồng đều có đường đi ngắn đến trò chơi hoặc phòng đích.
- Hai máy thấy cùng lịch sử sảnh, gửi nhận đúng một lần, chuyển trò không mất tên. Tin riêng không xuất hiện trong sảnh. Quay lại không mở mic hoặc phát âm thanh của phòng cũ.
- Thử bàn phím, màn hình hẹp 320 px, màn hình rộng, chữ lớn, giảm chuyển động và mất mạng khi đang nhập. Khi chat mở, người chơi thấy đúng tiêu đề kênh và có thể trở về game bằng một thao tác.
- Đánh giá bằng thời gian tìm được game, tỷ lệ vào được phòng sau khi mở lời mời, lỗi gửi sai kênh và tỷ lệ bỏ cuộc khi đăng nhập. Chỉ tổng hợp số liệu cần thiết, không lưu nội dung thoại, mật khẩu hay vé mời.
