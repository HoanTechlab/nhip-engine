# Gián Điệp · Điều gì giúp một nhóm theo hết vòng chơi?

Ngày đối chiếu 18/12/2026 · Mật Hội · Phòng 3–12 người

**Kết luận.** Khi tới lượt, người chơi thường đang làm việc khác, chẳng hạn đọc lại gợi ý của bạn, nghe một giọng nói hoặc gõ trong ô trò chuyện. Nên để họ nhìn thấy thời gian, nhận ra lúc mình cần hành động và quay lại đúng chỗ chỉ qua một lần chạm. Nút thu phóng chat chỉ có ích nếu cả ba việc này vẫn dễ khi khung chat đã che bàn.

## Phạm vi quan sát

Đã chơi trực tiếp một ván tại [Gián Điệp của Đấu Trí](https://dautri.com/gian-diep) từ tạo phòng đến kết quả và trở về phòng chờ. Ba phiên khách được điều khiển bằng Playwright, công cụ tự động hóa trình duyệt, với ba khung nhìn 1280 × 820, 390 × 844 và 360 × 800. Cả ba chỉ tương tác với nhau trong phòng riêng và đều đã rời sau khi kết thúc. Không thử gọi trên trang tham khảo, không quan sát một nhóm người lạ, không đo rung vật lý. Phần đối chiếu sáu người dựa trên [hướng dẫn của Đấu Trí](https://dautri.com/huong-dan/gian-diep).

Phần đánh giá Mật Hội dựa trên mã nguồn, các ván ở máy chủ thử nghiệm và một ván ba khách chơi tới kết quả trên [trang Gián Điệp đã triển khai](https://game.hoanit.io.vn/gian-diep/). Các nhận định về tâm lý người chơi là giả thuyết sản phẩm cần kiểm chứng với người thật.

## Nhật ký ván trực tiếp

**Ván kéo dài 1 phút 34 giây theo bảng kết quả.** Một phiên nhận bánh xèo và hai phiên nhận bánh khọt. Ba gợi ý do người thử nhập theo thứ tự là “Nhỏ và tròn”, “Hay có tôm bên trên”, “Gập đôi được”. Người thứ hai gửi “Sao lại gập đôi được nhỉ?” trong chat phòng. Hai phiếu cùng chọn người đưa ra gợi ý cuối, một phiếu chọn người đầu tiên. Gián điệp bị loại và phe dân thắng. Vì người thử biết cả ba từ, kết quả này chỉ kiểm tra luồng thao tác và quyền xem, không đánh giá độ khó suy luận.

| Bước đã thử | Phản hồi thực tế | Ý nghĩa với thiết kế |
| --- | --- | --- |
| Tạo phòng | Phiên thử hiện mặc định 20 giây gợi ý, 45 giây thảo luận, 20 giây bầu. Đã đổi hai mốc 20 thành 60. Khi chọn riêng tư, tùy chọn chặn người vãng lai bị khóa. | Đặt quyết định dễ hiểu lên trước. Khi một lựa chọn làm mất tác dụng lựa chọn khác, nên nói rõ lý do. Mốc của ván thử không phải mốc mặc định của Mật Hội. |
| Chờ đủ người | Cả ba vào bằng liên kết. Bắt đầu bị khóa khi hai người chưa sẵn sàng. Khi cả hai xác nhận, nhóm thấy mốc 45 giây để chủ phòng mở ván. | Thành viên biết đang chờ ai. Chưa thử để đồng hồ về 0, chưa kết luận về kết quả chuyển chủ. |
| Xem từ | Đầu ván có khoảng đọc riêng, thấy đồng hồ còn 9 giây. Đã lật và xác nhận đủ ba thẻ. Sau đó mới tới màn gợi ý. | Người đầu tiên không phải đọc luật, ghi nhớ từ và soạn câu cùng một lúc. Ở Mật Hội đồng hồ mô tả có thể chạy khi thẻ đang mở. Nên đo tỷ lệ người đầu bỏ lượt trước khi thêm thời gian chung. |
| Nhập gợi ý | Khi bắt đầu nhập, máy khác thấy trạng thái đang gõ. Tại ô người gửi, câu đầu được gắn nhãn vòng. Khung 390 px xếp hai cột, khung 360 px xếp một cột ở ván ba người. | Tín hiệu đang nghĩ và đang gõ giúp phân biệt im lặng có chủ đích với mất kết nối. Ba chấm trên Mật Hội hiện chỉ phản ánh lượt. Tránh gắn nhãn đang gõ nếu chưa có tín hiệu nhập thật. |
| Giữ chat khi đổi lượt | Đã mở chat trên máy thứ ba trước khi gửi gợi ý thứ nhất. Khi tới lượt, đồng hồ và tên giai đoạn còn thấy ở trên, khung chat vẫn che ô gợi ý bên dưới. | Khung chat cần một nút quay về đúng hành động. Không tự đóng khi còn nháp và không đổi nội dung ô chat sang ô mô tả. |
| Chờ bầu | Câu hỏi trong phòng xuất hiện ngắn trên ghế gửi và bị rút gọn. Nút chat báo một tin chưa đọc. Hủy sẵn sàng thành công khi còn người chưa xác nhận. Khi cả ba sẵn sàng, mở phiếu sớm. | Dấu báo ghế giải quyết câu hỏi ai vừa lên tiếng, lịch sử giữ phần bị cắt. Nếu bổ sung hủy xác nhận, cần xử lý tình huống máy chủ đã mở phiếu trong lúc bấm. |
| Bầu và kiểm phiếu | Máy bầu thấy viền lựa chọn. Máy khác thấy dấu đã bầu, không thấy đối tượng bầu. Đã thử hủy, bầu lại và chốt sớm khi đủ phiếu. Lúc kiểm phiếu thấy số 2 và 1, đồng hồ 7 giây. Sau đó ghế bị loại nổi lên, các ghế khác mờ đi. | Có hai loại thông tin cần tách riêng là tiến độ chung và lựa chọn cá nhân. Tách cả nhịp đọc tổng phiếu khỏi nhịp công bố người bị loại. |
| Sau ván | Có kết quả chung, hai từ, thời lượng và danh sách vai. Đã chuyển qua lại giữa kết quả và bàn còn nguyên gợi ý, sau đó về phòng chờ. | Đây là lúc cả nhóm muốn giải thích vì sao mình đoán đúng hoặc sai. Nên giữ được câu chuyện cũ trong lúc người khác chuẩn bị ván mới. |

### Khác biệt khi trò chuyện

- Trên máy tính đã thu nhỏ và mở lại kênh chung ở ngoài phòng. Trong phòng, nút chat ở thanh dưới bật một khung bên phải. Thấy hai kênh, thời gian tin, biểu tượng cảm xúc, thao tác trả lời và các dòng hệ thống báo sự kiện. Không nhắn ra kênh chung.
- Ở chiều rộng 390 px, chat trong phòng mở cao khoảng nửa màn hình. Đã kéo thanh nắm lên gần hết màn, kéo xuống một lần để thu về cỡ vừa rồi kéo lần nữa để đóng. Mở lại vẫn còn câu đang soạn. Trong ván, thao tác trao đổi tập trung vào kênh phòng.
- Trên Mật Hội, cả nút bấm và thanh kéo đều dùng được. Giữ kênh sảnh tách khỏi phòng để tránh gửi nhầm manh mối ra nơi công khai. Chưa thêm trả lời trích dẫn hoặc bong bóng trên ghế. Kênh thoại vẫn dùng cấu trúc hiện tại.

## Đối chiếu với bàn sáu người

Ví dụ của Đấu Trí có sáu người, gồm bốn dân, một gián điệp và một người không có từ. Vai cuối khiến một lần lộ gián điệp chưa nhất thiết khép lại ván. Mật Hội hiện chia hai phe. Bảng dưới phân biệt điều quan sát được trong [ví dụ chính thức](https://dautri.com/huong-dan/gian-diep) và đề xuất cho Mật Hội.

| Thời điểm | Chi tiết trong ví dụ | Tác động và cách áp dụng |
| --- | --- | --- |
| Nhận từ | Lật thẻ, xác nhận đã nhớ, có thể xem lại. | Người mới vừa sợ lộ từ vừa lo tới lượt đầu. Trên thẻ úp của Mật Hội cần thấy ngay nếu đồng hồ đang đếm cho mình. Không tự mở từ khi rung hoặc khi nối lại. |
| Nghe người trước | Tên người đang mô tả và thời gian ở trên. Từng ghế giữ gợi ý theo vòng. | Người chơi có thể nhớ “ô trái phía dưới” ngay cả khi quên tên. Giữ vị trí khi ai đó bị loại. Với tên trùng, cần dấu hiệu phân biệt nhất quán trên ghế và trong chat. |
| Tới lượt | Chuông thu hút chú ý, ô của người chơi sáng lên. | Nhắc riêng, sau đó chỉ đường đến đúng ô nhập. Người đang gõ trong chat cần giữ được câu dở. Tự giành con trỏ có thể khiến họ gửi nhầm kênh. |
| Thảo luận | Ý kiến hiện gần người gửi. Từng ghế báo ai đã sẵn sàng. | Ở nhóm nói nhanh, người đọc cần ghép một nhận xét với đúng gợi ý. Giữ lịch sử chat để đọc lại. Thử nút dẫn tới ghế thay vì cho nhiều bong bóng che nhau. |
| Bầu | Chọn trên chính ghế đang bị nghi, có phản hồi trực quan và có thể đổi trước khi đóng phiếu. | Tách rõ chọn tạm và gửi phiếu. Mật Hội cho đổi trước khi bấm chốt. Nên hiển thị tên đã chọn cạnh nút chốt và để cả hai cao hơn thanh thoại. |
| Công bố | Người bị loại và kết quả kiểm phiếu được công bố, từ còn kín. | Trước lượt mới, người chơi cần hiểu vì sao ván tiếp tục. Khi bàn chuyển nhanh, kết quả nên còn tìm thấy trong lịch sử. Khách xem cũng cần hiểu diễn biến mà không thấy bài riêng. |

## Bố cục cần giữ theo từng kích thước

- **Máy tính.** Bàn và chat cùng nhìn thấy, đủ để so một lời buộc tội với gợi ý trên ghế. Thu gọn khi ưu tiên đọc nhiều vòng. Phóng rộng cột khi có tin dài. Đồng hồ và nút quay lại bàn nằm trong cột rộng. Giữ thanh thoại tách khỏi ô gửi.
- **Điện thoại.** Khi xem bàn, ưu tiên vòng, người đang nói, thời gian và lối vào chat trên một hàng. Khi mở chat, dùng thanh trạng thái ngay trong khung. Khi phóng hết màn, tránh thông báo nổi che đồng hồ. Chỉ gọi bàn phím sau khi người chơi chạm ô nhập. Trong lúc gọi, nút mic phải dùng được ở cả hai kích thước chat.
- **Bàn đông.** Phòng từ chín người đưa điều khiển mô tả lên trước danh sách ghế, còn phòng ít người đặt sau. Người đổi phòng có thể mất thói quen tìm nút. Cần đo thời gian từ lúc đến lượt đến khi bắt đầu gõ ở bàn 6, 8, 9 và 12 người. Nếu giao điểm 8–9 gây chậm, thử ghim một đường dẫn tới ô nhập ở mọi cỡ phòng.
- **Sau vài vòng.** Sáu gợi ý dài trên một ghế có thể làm người chơi phải cuộn rất xa. Thử chỉ hiện hai vòng gần nhất kèm số vòng cũ có thể mở. Chọn một vòng để so tất cả ghế ở cùng mốc. Không tự đóng nội dung người chơi đang đọc.

## Những điểm đã thay đổi

| Trước đây | Bản cập nhật | Cách tự kiểm tra |
| --- | --- | --- |
| Trên máy tính chat chiếm cột cố định. Điện thoại mở được một cỡ. | Cả sảnh và phòng có thu gọn, mở, phóng lớn và khôi phục. | Nhấn bốn góc, dấu trừ rồi mở lại. Trên điện thoại kéo thanh nắm lên để phóng to, kéo xuống để thu từng mức. Vùng tin nhắn vẫn dùng để cuộn. |
| Mở lại chat dễ bị kéo về cuối. | Giữ dòng đọc nếu tin còn trong 50 tin gần nhất và còn đủ chỗ để cuộn. Báo tin mới, có nút nhảy xuống cuối. | Đọc ở giữa, thu gọn, nhận thêm tin rồi mở. Giữ bản nháp trong cùng kênh. Đổi phòng phải xóa nháp. |
| Đang chat dễ lỡ lượt. | Có thời gian còn lại, đường về bàn, xác nhận sẵn sàng và dẫn đến bỏ phiếu. | Mở hết màn khi chờ. Khi đến lượt bấm **Về bàn** để nhập mô tả. Nội dung chat không tự chuyển thành gợi ý. |
| Người dùng phải nhìn màn hình liên tục. | Nhắc cá nhân mặc định tắt, có thể thử. Thông báo đổi màu, rung nhẹ trên màn hình và yêu cầu thiết bị rung hai nhịp nếu hỗ trợ. | Bấm chuông, chọn **Rung khi đến lượt tôi**. Thử riêng không đổi lựa chọn. Trình duyệt giảm chuyển động giữ màu và chữ. |
| Khi trò chuyện trên màn hình hẹp, khung chat che mic và lời nhắc sắp rời phòng. | Dùng cùng nút mic khi đang gọi, hiện **Tôi vẫn ở đây** trong phút cuối. | Tắt mic trong chat rồi thu gọn. Mic vẫn tắt, cuộc gọi vẫn kết nối. Xác nhận ở lại chỉ sau khi người chơi bấm. |

## Kiểm tra bản Mật Hội ngày 18/12/2026

- Chromium, Firefox và WebKit đều qua bài phòng bốn người và một khách xem. Ba người bật nhắc lần lượt nhận một yêu cầu rung khi tới lượt. Người tắt nhắc và khách xem đã bật nhắc đều nhận 0. Đếm bằng cách ghi nhận lệnh rung trong các phiên thử. Trên Chromium còn tải lại trang giữa lượt, số lần nhắc giữ nguyên.
- Khi tải lại ngay sau khi gửi tin, giao diện từng cho gửi sớm hơn mức một tin mỗi giây của máy chủ. Đã giữ hạn chờ qua lần tải lại. Đã sửa cả lỗi mất sự kiện thả khi kéo liên tiếp trên WebKit. Chạy lại bài chat trên ba trình duyệt đều qua. Thử lối xác nhận ở lại bằng cách mô phỏng thời điểm cảnh báo trên giao diện, sau đó gửi lệnh thật tới máy chủ thử nghiệm.
- Trên tên miền triển khai, ba kịch bản riêng đều đạt. Phòng riêng ẩn khỏi danh sách, nhận vé mời hợp lệ. Một nhóm ba phiên chơi qua mô tả, chat, sẵn sàng, bầu và cùng nhận một kết quả. Một nhóm ba phiên khác kiểm tra chỉ nghe được khi tham gia thoại, dùng mic mô phỏng.
- Chưa kiểm tra cảm giác rung trong tay, chất lượng thoại bằng mic thật hoặc bàn phím ảo trên thiết bị vật lý. Đây là những điểm cần xác minh khi thử trên điện thoại.

## Giới hạn và quyết định nghiệp vụ

**Riêng tư.** Chỉ xét lượt mô tả còn hạn của người đang chơi có mã trùng người được máy chủ chỉ định. Ghi dấu người, phòng, ván và lượt vào bộ nhớ của thẻ trình duyệt. Tải lại cùng lượt không rung thêm. Chỉ bật từ lượt tiếp theo nếu vừa thay đổi giữa lượt. Không gửi sự kiện rung cho phòng, không phát âm, không xin quyền thông báo và không bật mic. Người khác vẫn thấy giai đoạn chung của bàn.

Lựa chọn áp dụng trong thẻ hiện tại, còn khi tải lại và hết khi kết thúc phiên thẻ. Thiết bị có thể bỏ qua yêu cầu rung. [Tài liệu về rung của trình duyệt](https://developer.mozilla.org/en-US/docs/Web/API/Navigator/vibrate) lưu ý rằng người dùng phải tương tác với trang. Không cam kết đánh thức máy khóa màn hình hay rung khi thẻ bị hệ điều hành tạm dừng.

**Nguy cơ bị rời phòng trong lúc chờ.** Với [mức 300 giây của phòng](../../../deploy/game-hub/provision.sql), người thứ 12 có thể phải chờ tới 11 × 40 = 440 giây nếu mọi người trước dùng hết giờ. Đọc màn hình thụ động không xác nhận mình còn ở đây. Người chơi có thể hết hạn trước lượt. Giữ nhắc vào phút cuối ở cả chat và bàn. Không tự gia hạn qua đồng hồ, mở chat hay rung. Nếu vẫn có nhiều ca rời nhầm, thử tách chờ tới lượt khỏi bỏ lượt liên tiếp. Việc đó cần duyệt chính sách chung cho chủ phòng, người chơi và khách xem.

**Giữ luật Mật Hội.** Mỗi mô tả dài 2–60 ký tự, tối đa 40 giây. Trao đổi 45 giây, mở phiếu sớm khi tất cả người đủ quyền đã sẵn sàng. Bầu 25 giây, bầu phụ 15 giây và tiếp tục khi vẫn hòa. Việc chỉ nói qua mic không tự hoàn thành lượt. Chưa đưa thêm vai, công khai từ hay cho phép rút phiếu đã chốt.

## Ưu tiên kế tiếp và cách quyết định

| Ưu tiên | Giả thuyết và thí nghiệm | Dấu hiệu để đánh giá |
| --- | --- | --- |
| 1 | Thêm thao tác **Xem ghế** ở tin nhắn. Cuộn đến đúng người và làm nổi gợi ý gần nhất. Nếu người gửi đã rời, giữ tin và ghi rõ. | Thời gian tìm đúng ghế, số lần mở lại chat, số người chọn nhầm khi trùng biệt danh. |
| 2 | Thử bộ lọc vòng và thu gọn gợi ý cũ với bàn 9–12 người. Tên, thời gian và lượt không di chuyển khi đổi vòng. | Thời gian tìm lại một gợi ý cũ, tỷ lệ bỏ lượt sau vòng ba, số lần cần cuộn. |
| 3 | Thử bản tóm tắt ngắn sau kiểm phiếu, kèm lý do còn chơi hoặc hòa. Không cần thêm bước bắt buộc. | Hỏi người chơi vừa kết thúc vòng ai bị loại, vì sao và ai đi tiếp. Đo tỷ lệ trả lời đúng cùng số lần mở lịch sử. |
| 4 | Quan sát nhóm chỉ nói qua mic trước khi quyết định có cần nút xác nhận đã nói. | Đếm lượt có nói nhưng bỏ trống, kiểm tra khả năng theo dõi của người chơi không nghe tiếng. Cần thống nhất cách lưu lịch sử và chống lợi dụng trước khi đổi luật. |

Các chỉ số này là kế hoạch đánh giá, chưa có dữ liệu người dùng thật. Nếu đo, chỉ cần thời điểm, cỡ bàn, giai đoạn và loại thao tác. Không ghi từ bí mật, nội dung chat, âm thanh hay lựa chọn phiếu cá nhân.
