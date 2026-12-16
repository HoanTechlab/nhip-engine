# 0066 · Thoại tiết kiệm băng thông, cổng chuyển tiếp và báo hiệu

Chấp nhận ngày 17/12/2026. Sửa một phần [0065](0065-room-voice.md). Báo hiệu thoại không còn giữ khóa phòng và không dùng chung hàng đợi chat. Các quyết định khác của 0065 giữ nguyên.

## Quyết định

Thư viện `@bzn/voice`:

- Bật DTX của Opus, tức là gần như ngừng gửi khi im lặng. Bật sửa lỗi trong luồng, dùng một kênh và trần tốc độ mặc định 24 kbps (tuỳ chọn `bitrate`, 6–64 kbps). Áp dụng cho cả mô tả phiên cục bộ và mô tả nhận từ bên kia.
- Chỉ dùng địa chỉ TURN UDP. Chỉ khi không thu được ứng viên chuyển tiếp nào mới chuyển sang TCP/TLS và giữ cách đó đến hết cuộc gọi. Nhà vận hành vẫn cấu hình đủ ba loại địa chỉ.
- Kết thúc thu thập ứng viên 120 ms sau ứng viên đầu tiên, tối đa 3,5 s.
- Khi đã dùng 75% thời hạn, xin quyền TURN mới và dò lại đường ICE trên kết nối đang có. Luồng tiếng không bị ngắt. Kết nối đứt hoặc lỗi được sửa bằng cách dò lại đường trước, tối đa ba lần, rồi mới dựng lại.
- Gửi hiện diện mỗi 25 s thay vì 6 s. Lỗi tạm thời được thử lại tối đa ba lần. Bị từ chối quyền thì gác máy ngay.
- Danh sách người trong mỗi phản hồi báo hiệu thay cho danh sách cũ của khách. Tín hiệu từ người chưa có trong danh sách được giữ lại. Chúng được xử lý sau khi làm mới danh sách.

Máy chủ và giao thức:

- Thêm `VoiceSignal.restart`, chỉ hợp lệ với OFFER, và `VoiceAccess.ttl_seconds`. Thời hạn quyền TURN cấu hình bằng `BZN_VOICE_TURN_TTL_SECONDS` (60–86400, mặc định 3600). Thay đổi chỉ thêm trường, khách cũ bỏ qua.
- Mỗi lệnh vẫn kiểm mã tham gia, `bzn_player_allowed` và ghế. Lệnh đọc dữ liệu đã cam kết mới nhất và không khóa `FOR UPDATE` trên phòng. Danh sách người nói do luật trả về được đệm theo số trận và phiên bản phòng. Trạng thái riêng của trận chỉ được đọc khi phiên bản đổi.
- Ảnh chụp phòng và báo hiệu dùng chung một truy vấn danh sách. Cấm chat trong phòng áp dụng cho thoại. Cấm chat ở sảnh (phòng 0) không áp dụng.
- Mỗi người có hạn mức riêng: dồn tối đa 24 tín hiệu, nạp lại 4 tín hiệu mỗi giây. Vượt hạn mức trả `RATE_LIMITED`.
- Thoại có hàng đợi riêng, xếp theo người, tách khỏi hàng đợi chat xếp theo phòng.

## Kết quả đo

Hai trình duyệt Chromium kết nối qua coturn trên cùng máy. Kịch bản gồm 15 s nói, sau đó 15 s im lặng. Bài đo nằm trong `client/packages/spy/browser/voice-metrics.spec.ts`.

| Chỉ số | Trước | Sau |
|---|---|---|
| Thời gian kết nối | 6,9 s | 0,9 s |
| Cổng TURN mỗi đầu kết nối | 2 (UDP và TCP) | 1 (UDP) |
| Khi nói | 43,7 kbps, 51 gói/s | 34,1 kbps, 50 gói/s |
| Khi im lặng | 24,3 kbps, 51 gói/s | 1,9 kbps, 5 gói/s |
| Tín hiệu mỗi người | 9,6/phút | 2,4/phút |

Thời gian kết nối cũ chủ yếu là chờ nhịp hiện diện 6 s. Khách bỏ qua tín hiệu của người mà ảnh chụp phòng chưa cập nhật.

Phòng tám ghế có 56 luồng âm thanh đi qua chuyển tiếp. Cả hai bài, hai người và tám người, chỉ cần 60 lần cấp cổng trên coturn. Riêng phòng tám người, cách cũ cần khoảng 112 lần. Với thời hạn quyền 60 s, việc gia hạn tạo đúng một lần thương lượng mỗi kết nối. Kết nối giữ nguyên và gói tin vẫn đến liên tục.

## Đánh đổi

- Bỏ khóa phòng nên một tín hiệu có thể lọt qua ngay trước khi lệnh rời ghế hoặc lệnh cấm được cam kết. Ảnh chụp phòng và lần kiểm kế tiếp sẽ loại người đó. Âm thanh không vào sổ tiền hay bản phát lại, nên chấp nhận cửa sổ này để báo hiệu không tranh khóa với lệnh trận.
- Cấm chat ở sảnh không còn chặn thoại trong phòng. Muốn chặn thì dùng cấm của phòng hoặc đình chỉ tài khoản.
- Người rời phòng biến mất khỏi danh sách ở nhịp hiện diện kế tiếp (tối đa 25 s). Người còn trong danh sách nhưng ngừng gửi chỉ bị loại sau 75 s, thay vì 18 s như trước. Trạng thái ICE thường báo đứt sớm hơn.
- Mạng chặn UDP phải chờ thêm một lượt thu thập, tối đa khoảng 3,5 s, trước khi chuyển sang TCP/TLS.
- DTX có thể làm mất một chút đầu câu trên một số thiết bị. Mức 24 kbps đủ cho giọng nói và có thể chỉnh.
- Chưa đo trên thiết bị thật, mạng di động, TURN ở xa, Firefox hoặc WebKit. Các bài thoại tám ghế và hai người trong bộ Gián Điệp đều đã chạy qua chuyển tiếp.
- Kiến trúc chuyển tiếp chọn lọc từng luồng (SFU) vẫn là bước tiếp theo khi cần phòng lớn hơn hoặc cần máy chủ cưỡng chế đóng luồng.
