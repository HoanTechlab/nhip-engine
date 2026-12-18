# 0070 · Thoại cho phòng 12 người trên cụm một nút

Ngày 18/12/2026. Bổ sung [0065](0065-room-voice.md), [0066](0066-voice-efficiency.md) và [0069](0069-managed-turn.md).

## Bối cảnh

Cụm Game đi qua đường hầm HTTPS và chưa có TURN. Chủ phòng muốn người đang ngồi có thể bấm một lần để tham gia thoại và mở mic. Tất cả trừ người tự tắt loa cần nghe được nhau. Khán giả, người bị loại và người chưa tham gia không được nhận tiếng. Khi có 12 người, mạng WebRTC kết nối từng cặp cần tới 66 kết nối và 132 chiều tiếng. Cách kết nối trực tiếp giữa thiết bị có thể để lộ địa chỉ mạng.

## Quyết định

- Giới hạn số ghế cho tính năng thoại là 12. Ứng dụng Gián Điệp dùng 3–12 ghế, vẫn cấp quyền theo luật từng ván. Người chơi phải chủ động bấm **Bật thoại**. Từ chối quyền mic vẫn được nghe. Tắt mic dừng nguồn thu, tắt loa chỉ tác động phần phát của máy mình.
- Cụm một nút có thể bật `BZN_VOICE_SOCKET=1`. Nếu có cấu hình TURN thì ưu tiên WebRTC qua TURN. Cấu hình TURN lỗi không tự chuyển phương thức giữa cuộc gọi. Khi không cấu hình TURN và đã bật tùy chọn trên, máy chủ cấp `VoiceAccess.socket_audio` cho người vào kênh. Máy chủ khác và các trò khác giữ nguyên tùy chọn hiện hành. Nút cục bộ cho thử WebRTC trực tiếp vẫn giới hạn ở môi trường thử.
- Dùng WebSocket bảo mật (WSS) của game. Nguồn mono 16 kHz được nén IMA ADPCM. Một gói 80 ms chứa 643 byte độc lập. Bỏ khoảng lặng, giới hạn bốn yêu cầu đang gửi và bỏ mẫu khi hàng đợi phát vượt 280 ms. Máy chủ cho mỗi người gửi tối đa 15 gói mỗi giây với mức dồn 5, tách khỏi hạn mức báo hiệu. Gói đi theo `VOICE_EVENT` tức thời, không phát lại, không ghi vào nhật ký hay lịch sử.
- Mỗi khung phải có mã cuộc gọi đúng, người gửi đã mở mic, ghế còn hiệu lực và được phép nói. Nút phòng đối chiếu danh sách người nhận đã vào thoại với phiên tham gia, thời điểm thu hồi và quyền hiện tại. Xóa khi rời, khi mất quyền được phát hiện hoặc hết hạn. Trình duyệt báo hiện diện mỗi 25 giây. Giới hạn 75 giây cho trạng thái bị mất liên lạc. Âm thanh không gia hạn ghế.
- Máy chủ xử lý được nội dung tiếng trên đường chuyển tiếp WSS. Không có mã hóa đầu cuối ở phương thức này. Bảo vệ đường truyền, giới hạn truy cập hạ tầng phân phối nội bộ và không ghi nội dung gói vào log. Không cấp quyền micro trước khi người dùng chủ động tham gia.

## Giới hạn và kiểm chứng

Trạng thái tham gia thoại WSS chỉ ở bộ nhớ của một nút. Phải định tuyến nhất quán về cùng nút hoặc chuyển sang hạ tầng thoại riêng trước khi mở rộng nhiều nút. Tiếng dùng chung đường truyền game nên mạng nghẽn có thể làm tăng độ trễ. Một người nói liên tục cần khoảng 64,3 kbit/s dữ liệu âm thanh trước chi phí giao thức. Kiểm tra tải cơ sở dữ liệu và băng thông ra khi tăng số phòng. Các thử nghiệm bằng mic mô phỏng không đại diện cho tiếng vọng và độ trễ trên thiết bị thật.

Kiểm tra bằng `SocketAudioTest`, `RoomVoiceTest`, kiểm thử mã hóa và giải mã, và [kịch bản trình duyệt](../../../VOICE.md). Phòng 12 người cần nhận đủ 11 nguồn riêng ở mỗi máy, vẫn nghe sau khi mở ván. Bài hai người kiểm cả từ chối quyền, bật lại mic, tắt loa độc lập, bị mời ra và trả thiết bị.
