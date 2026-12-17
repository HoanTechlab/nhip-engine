# Thoại cho phòng có chủ

Thư viện `@bzn/voice` quản lý cuộc gọi WebRTC trong trình duyệt. Máy chủ engine xác thực và chuyển tín hiệu. Phòng có tối đa tám ghế, mỗi cặp trình duyệt duy trì một kết nối âm thanh. Với tám người cùng vào có 28 kết nối, mỗi người có thể gửi bảy luồng. Phải đo băng thông, pin và tải thiết bị trước khi tăng giới hạn. Các tối ưu băng thông, cổng chuyển tiếp và báo hiệu nằm ở [ADR-0066](agile/architecture/decisions/0066-voice-efficiency.md).

## Bật cho một trò chơi

1. Với luật phòng có trận, triển khai `StateRules.Voice` và trả về các mã người được nghe và nói từ `speakers(byte[] state)`. Chỉ lấy mã từ trạng thái máy chủ. Khi chưa mở ván, xét các ghế đã xác nhận. Trò chơi không triển khai giao diện này sẽ tắt thoại.
2. Cấu hình máy chuyển tiếp TURN, cập nhật dịch vụ phòng, gateway và giao thức trước khi bật ứng dụng. Khi không có cấu hình, phòng vẫn chơi được và danh sách thoại rỗng.
3. Nối bộ điều khiển như ví dụ bên dưới. Tạo một lần theo kết nối đăng nhập, gọi `sync` sau mỗi lần đọc trạng thái phòng thành công, kể cả sau khi nối lại. Phải cập nhật ngay khi nhận sự kiện thay đổi quyền, kèm đọc lại định kỳ để bù sự kiện mất.
4. Chỉ gọi `join()` khi người chơi chọn vào thoại. Gọi `clear()` khi đổi hoặc thoát phòng và `dispose()` lúc hủy màn hình. Thư viện đồng thời tự dừng khi bị mời ra, mất phiên, đăng xuất hoặc rời trang. Người dùng tự chọn vào lại sau khi mất mạng.

```ts
import { RoomCall } from "@bzn/voice";

const call = new RoomCall(conn, {
  changed: renderCallControls,
  issue: showVoiceIssue,
  audioContainer: audioRoot
});
call.sync(room, authenticatedUserId, view);
listenButton.onclick = () => void call.join();
speakButton.onclick = () => void call.join({ mic: true });
micButton.onclick = () => void call.toggleMic();
speakerButton.onclick = () => call.toggleSound();
leaveButton.onclick = () => call.hangup();
```

`changed` nhận `CallState` với quyền hiện tại, trạng thái kết nối, yêu cầu cấp quyền, mic, loa và từng người bên kia. `silence(userId)` tắt hoặc bật lại tiếng một người trên máy mình. `toggleSound()` xử lý cả trình duyệt chặn tự phát âm thanh. `issue` trả một trong các mã `permission`, `removed`, `unavailable`, `mic-blocked`, `mic-missing`, `mic-busy`, `device`. Thư viện không truy cập camera. `join()` chỉ mở chiều nghe. Chọn `join({ mic: true })` để yêu cầu mic sau khi máy chủ xác nhận quyền của cùng cuộc gọi. Nếu đã vào kênh, dùng `toggleMic()`. Hàm `checkMicrophone()` dùng riêng khi người chơi bấm thử thiết bị. Nó tắt tất cả các nguồn thu ngay khi trình duyệt trả lời. Tắt mic dừng nguồn thu, kể cả khi đã rời phòng trước lúc hộp thoại xin quyền trả kết quả.

## Chọn cách chuyển tiếp

WebSocket bảo mật mang thông điệp phòng và báo hiệu thiết lập cuộc gọi. WebRTC truyền âm thanh. Ứng dụng web phát hành chỉ đặt kết nối qua TURN. Có thể dùng coturn tự quản lý theo cấu hình dưới đây hoặc [Cloudflare Realtime TURN](https://developers.cloudflare.com/realtime/turn/generate-credentials/). Chỉ chọn một cách. Với Cloudflare, đặt `BZN_VOICE_CLOUDFLARE_FILE` tại dịch vụ phòng trỏ đến tệp hai dòng lần lượt là TURN Key ID và TURN Key API Token. Chỉ tài khoản dịch vụ được đọc. Xem [quyết định 0069](agile/architecture/decisions/0069-managed-turn.md). Chưa cấu hình thì vẫn chơi và chat chữ được.

## Cấu hình hạ tầng

- Web sử dụng HTTPS, WebSocket bảo mật và quyền `Permissions-Policy: microphone=(self), camera=(), display-capture=()`. Xem [điều kiện xin quyền thiết bị](https://developer.mozilla.org/en-US/docs/Web/API/MediaDevices/getUserMedia).
- Dịch vụ phòng đọc `BZN_VOICE_TURN_URLS`, ví dụ `turn:relay.example:3478?transport=udp,turns:relay.example:443?transport=tcp`. Thay bằng máy chủ thực có chứng thư hợp lệ. `BZN_VOICE_TURN_SECRET_FILE` trỏ tới tệp bí mật chỉ dịch vụ được đọc, tối thiểu 32 ký tự ngẫu nhiên. Đồng bộ giờ với máy TURN. Không đưa khóa này vào trình duyệt, ảnh triển khai, log hoặc kho mã.
- TURN dùng cơ chế [xác thực có thời hạn của coturn](https://github.com/coturn/coturn/blob/master/README.turnserver). Engine cấp tài khoản cho chính người vừa vào thoại, mặc định một giờ, đổi bằng `BZN_VOICE_TURN_TTL_SECONDS` (60–86400). `VoiceAccess.ttl_seconds` báo thời hạn cho trình duyệt. Khi đã dùng ba phần tư thời hạn, trình duyệt xin quyền mới, nạp vào các kết nối đang chạy và dò lại đường ICE (ICE restart). Tiếng vẫn đi đường cũ cho tới khi đường mới sẵn sàng nên không bị ngắt. Cấu hình giới hạn phiên, băng thông, chặn đích nội bộ và theo dõi tỷ lệ kết nối thành công, mất gói, độ trễ và chi phí đầu ra. Cấu hình cho phép địa chỉ loopback của thử nghiệm không dùng trên Internet.
- Ứng dụng phát hành chỉ dùng [ứng viên chuyển tiếp](https://developer.mozilla.org/en-US/docs/Web/API/RTCPeerConnection/RTCPeerConnection). Trình duyệt chỉ xin cổng qua các địa chỉ `turn:` dùng UDP. Khi không lấy được ứng viên nào qua UDP, cuộc gọi đó chuyển sang dùng thêm `turn:...?transport=tcp` và `turns:`. Vì vậy vẫn nên cấu hình đủ cả ba loại địa chỉ. Nếu TURN hỏng, giữ trò chơi hoạt động và báo lỗi thoại. Không tự chuyển sang lộ địa chỉ kết nối trực tiếp. Chế độ trực tiếp đòi hỏi đồng thời máy chủ thử, tùy chọn ứng dụng và tên máy 127.0.0.1.

## Quyền và lưu trữ

`RoomView.voicePlayers` cho biết các ghế theo luật khi chính người nhận có quyền. Danh sách này và bước kiểm quyền báo hiệu dùng chung một truy vấn. Mỗi yêu cầu `ROOM_VOICE` được kiểm tra lại trên dữ liệu đã commit mới nhất, gồm định danh đã xác thực, thu hồi phiên, mã tham gia hiện tại, quyền ghế, thời hạn ngồi phòng, đình chỉ, cấm chat trong chính phòng đó và trạng thái trận. Cấm chat ở sảnh không áp xuống phòng, giống chat phòng. Báo hiệu không ghi dữ liệu nên không giữ khóa phòng và không tranh khóa với nước đi hay biểu quyết. Mỗi người được gửi liên tiếp 24 tín hiệu, hồi lại 4 tín hiệu mỗi giây. Tín hiệu thoại có hàng đợi riêng, khóa theo người, không chờ chat hay ghế. Máy chủ chọn người gửi. Nó chỉ định tuyến đề nghị và phản hồi đến ghế đích hợp lệ. `VOICE_EVENT` không có số thứ tự để phát lại. Không ghi mô tả phiên kết nối, khóa TURN hoặc âm thanh vào nhật ký trận. Tín hiệu cuộc gọi không gia hạn ghế.

Trình duyệt đóng kết nối bị thu hồi khi nhận trạng thái mới. Mỗi 25 giây máy chủ đối soát quyền một lần (`presenceMs`). Lỗi tạm thời như hết thời gian chờ hay giới hạn tốc độ được thử lại tối đa ba lần. Lỗi quyền thì dừng ngay. Ba chu kỳ không có tín hiệu từ một máy thì ngắt máy đó. Khi đường truyền mất hơn 3 giây hoặc báo hỏng, bên tạo đề nghị dò lại đường ICE tối đa ba lần trước khi dựng lại kết nối mới. Bên trả lời gửi lại lời chào để bên đề nghị xử lý. Việc chặn báo hiệu không thể buộc hai ứng dụng đã sửa mã ngừng trao đổi luồng cũ. Nếu cần cưỡng chế cắt âm thanh ngay tại máy chủ, kiểm duyệt trực tiếp hoặc mở phòng lớn hơn, cần máy chuyển tiếp đa phương tiện quản lý từng luồng và quy trình riêng về quyền riêng tư.

## Băng thông

Thư viện bật DTX (ngừng gửi khi im lặng), FEC trong băng và âm thanh một kênh cho Opus, giới hạn bitrate trung bình 24 kbps (`bitrate`, trong khoảng 6–64 kbps). Tham số được ghi vào mô tả phiên của cả hai phía, vì bộ mã hóa đọc tham số từ mô tả của bên nhận. Khi chỉ dùng UDP, trình duyệt gửi mô tả ngay khi có ứng viên chuyển tiếp đầu tiên, không chờ dò hết.

## Kiểm tra

```bash
ss -ltunp
pnpm --filter @bzn/voice test
pnpm --filter @bzn/spy test:engine
pnpm --filter @bzn/spy test:browser
```

Ca trình duyệt Chromium dùng thiết bị âm thanh mô phỏng, kiểm tra gói nhận và năng lượng hai chiều, quyền mic bị từ chối, bật tắt mic và loa, rời rồi vào lại và bị mời ra. Để ép tuyến chuyển tiếp, cấu hình cả hai biến TURN bên trên cho máy thử, đặt `BZN_TEST_VOICE_RELAY=1` khi khởi động máy chủ thử và khi chạy bộ kiểm. Khi dùng lại máy chủ qua `BZN_SPY_TEST_URL`, kiểm tra chính máy chủ đó đã nhận cấu hình. Ca kiểm sẽ thất bại nếu đường kết nối được chọn không qua TURN.

Trước phát hành công khai cần kiểm tra cuộc gọi dài qua mốc cấp lại, thiết bị thật, chuyển Wi-Fi sang mạng di động, tai nghe Bluetooth, trình duyệt chạy nền, chất lượng giữa nhiều nhà mạng và khả năng chịu tải máy chuyển tiếp.

Để chạy thêm bài đủ tám ghế, đặt `BZN_TEST_VOICE_FULL=1` và chạy dự án Chromium của Playwright. Bài này cần tám phiên trình duyệt độc lập và đủ cổng chuyển tiếp, với mic mô phỏng trên cả tám máy khách. Khi máy chủ thử đã hoạt động, dùng địa chỉ của máy đó trong `BZN_SPY_TEST_URL`.

```bash
BZN_TEST_VOICE_RELAY=1 BZN_TEST_VOICE_FULL=1 pnpm --filter @bzn/spy test:browser --project chromium
```

Bài đo hai người in thời gian vào thoại, số cổng TURN mỗi kết nối, băng thông gửi và số tín hiệu mỗi phút. Đặt thêm `BZN_VOICE_TURN_TTL_SECONDS=60` và `BZN_VOICE_METRICS_SECONDS=80` để kiểm tra cấp lại quyền giữa cuộc gọi.

```bash
BZN_TEST_VOICE_METRICS=1 BZN_TEST_VOICE_RELAY=1 pnpm --filter @bzn/spy exec playwright test browser/voice-metrics.spec.ts --project chromium
```

Không tính dung lượng TURN chỉ theo số người. Trước tối ưu, phép thử cục bộ có cả UDP và TCP tạo 28 cặp và 112 lượt cấp địa chỉ cho tám người. Khi chỉ dùng UDP còn 56 lượt. Dải 100 cổng trả lỗi 508 và có ghế chỉ kết nối được sáu người. Dải 300 cổng cho phép kiểm tra đủ cả 56 chiều truyền tiếng. Đây là cấu hình thử một phòng. Khi tính dung lượng thực tế cần cộng cả lần cấp còn chờ hết hạn, kết nối lại, số địa chỉ mạng và số phòng đồng thời.
