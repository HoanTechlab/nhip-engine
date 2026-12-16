# Gián điệp · Bản chơi thử

Gián điệp là trò chơi suy luận bằng hai từ cùng chủ đề. Mỗi người thấy đúng một từ và phải nghe mô tả của cả nhóm để đoán xem mình thuộc phe nào. Trò chơi dùng phòng có chủ, đồng hồ và lịch sử của BitZero Next. Mỗi ván có 4–8 người, không đặt cược, không dùng ví. Xem [phân tích, luật và kế hoạch cho giao diện và máy chủ](agile/tasks/SPY.md).

## Chơi trên máy phát triển

Từ gốc BitZero Next, dùng Linux có lệnh `ss`, JDK 25, Docker đang chạy, Node.js từ 24.11 và pnpm theo phiên bản của dự án. Lần đầu cần tải phụ thuộc cùng hai ảnh chứa PostgreSQL và NATS. Kiểm tra các cổng rồi chạy lệnh sau.

```bash
ss -ltnp
pnpm install --frozen-lockfile
pnpm demo:spy
```

Đợi dòng **Gián điệp đã sẵn sàng**. Mở địa chỉ cục bộ in ở đó, giữ tiến trình chạy trong lúc thử. Cổng do hệ điều hành cấp tự động. Có thể đặt `BZN_SPY_PORT` nếu cần giữ một cổng trống cho lần chạy kế tiếp. Chương trình từ chối cổng đã có dịch vụ khác. Dừng bằng Ctrl+C trong cửa sổ đã chạy lệnh. Dữ liệu thử bị xóa khi dừng.

- **Chơi thử với máy** mở phòng riêng gồm bạn và ba máy. Nhấn **Từ bí mật của bạn** để xem hoặc giấu từ. Đến lượt, viết gợi ý ngắn rồi nhấn **Gửi mô tả**. Khi bỏ phiếu, chọn một người và nhấn **Chốt phiếu**. Chờ lật bài, có thể xem lại diễn biến hoặc chơi lại.
- **Tạo phòng** cho nhóm bạn. Dùng **Sao chép link** rồi dán vào thẻ mới trên cùng máy, hoặc bấm **Vào phòng** và nhập mã bốn chữ số. Dùng thẻ mới thay vì nhân bản thẻ đang chơi để mỗi người có phiên riêng. Đặt các biệt danh khác nhau cho dễ phân biệt. Có thể thêm máy nếu chưa đủ người. Mỗi người chọn **Sẵn sàng**, sau đó chủ phòng chọn **Bắt đầu**.
- **Vào làm khán giả** để xem diễn biến. Khán giả không nhận từ, không bỏ phiếu, không xem lịch sử riêng của người trong ván. Người bị loại còn được theo dõi và nhận điểm theo phe.
- **Xin dừng ván** và **Xin chơi lại** chỉ có hiệu lực khi toàn bộ người tham gia đồng ý. Máy đồng ý với đề nghị này trong bản thử. Phiếu quản lý phòng tách biệt với phiếu tìm gián điệp. Chủ phòng có thể mời ra trước trận hoặc hẹn mời ra khi trận kết thúc.
- **Tải lại trang** trong cùng thẻ để vào lại ván. Nếu đã thoát vì không hoạt động, xem thông báo rồi vào lại theo quyền của phòng. Đọc màn hình không tính là thao tác. Khi còn dưới một phút trước hạn tự rời phòng, bấm **Tôi vẫn ở đây** để xác nhận.

Mã nhóm là mã phòng công khai trong môi trường thử. Địa chỉ chỉ phục vụ chính máy chạy lệnh. Đóng máy chủ thử sẽ mất kết quả. Nếu khởi động lại trên cổng cũ, mở một thẻ mới để có phiên mới.

## Luật và dữ liệu

| Thành phần | Trách nhiệm |
| --- | --- |
| [SpyModule](../server/games/spy/src/main/java/bzn/games/spy/SpyModule.java) | Đăng ký gói luật `spy` phiên bản 1 qua `ServiceLoader`. Chọn trong 18 cặp từ. Bản thử cấp bộ sinh số ngẫu nhiên tại máy chủ |
| [SpyRules](../server/games/spy/src/main/java/bzn/games/spy/SpyRules.java) | Nhận danh sách ghế từ engine. Chia từ, chọn lượt, kiểm quyền, tự bỏ lượt, bầu phụ, tính điểm và công bố kết quả |
| [Dữ liệu công khai và riêng](../server/games/spy/src/main/proto/bzn/spy/v1/spy.proto) | `Board` truyền theo `public_state`. `Hand` chỉ có trong `personal_state` của người chơi đã xác thực. Mã người chơi dùng số nguyên 64 bit |
| [Dữ liệu lưu bền](../server/games/spy/src/main/proto/bzn/spy/v1/saved.proto) | `SavedMatch` lưu nguyên cặp từ đã chia, vai, phiếu, người đang tả và lượt. Chỉ sinh mã cho Java. Khôi phục không bốc lại từ |
| [Giao diện TypeScript](../client/packages/spy/src/main.ts) | Mỗi thẻ giữ khóa phiên thử riêng, tự nối lại, đọc thông báo đổi phòng và lấy lại trạng thái. Dựng màn hình bằng [table.ts](../client/packages/spy/src/table.ts) |
| [Máy chơi thử](../client/packages/spy/dev/bots.ts) | Mỗi máy nhận vé mời một lần, kết nối riêng và dùng đúng lệnh của người thật. Chọn gợi ý từ danh mục, bỏ phiếu dựa vào gợi ý công khai và yếu tố ngẫu nhiên. Danh mục không được đóng gói vào trang web |

Các lệnh dùng [đồng hồ chung](MATCH-CLOCK.md) và `HostedRoom.playTurn`. Lệnh 1 gửi mô tả bằng UTF-8, lệnh 2 gửi mã người bị nghi dưới dạng chuỗi chữ số, lệnh 3 bỏ lượt với nội dung rỗng. Mỗi thao tác có mã UUIDv7, mã trận, lượt và phiên bản. Khi nhiều người bỏ phiếu sát nhau, giữ nguyên biểu mẫu cho đến khi chính người đó gửi hoặc máy chủ đổi lượt. Không chuyển phiếu cũ sang vòng mới.

Để tránh lộ đáp án qua lỗi, bộ lọc chỉ đối chiếu gợi ý với từ của người gửi và các gợi ý đã công bố. Máy chủ không phát vai, hai từ hay đích từng phiếu trong lúc chơi. Khi khóa phiếu, phòng thấy tổng theo từng ứng viên. Khi kết thúc tự nhiên, người tham gia đọc lời giải và điểm từ lịch sử. Không thể ngăn người chơi tự tiết lộ, thông đồng hoặc dùng các cách viết lách luật chỉ bằng bộ lọc này.

## Kiểm thử lại

Sau khi cài phụ thuộc, chạy từ gốc repo. Các lệnh kiểm thử xuyên suốt tự dựng và dọn môi trường riêng. Bài trình duyệt cần có các trình duyệt do Playwright quản lý.

```bash
pnpm generate
./gradlew :server:games:spy:test :server:architecture-tests:test
pnpm --filter @bzn/spy test
pnpm --filter @bzn/spy test:engine
pnpm --filter @bzn/spy test:browser
```

Có thể đặt `BZN_SPY_TEST_URL` thành địa chỉ thử trên máy đã in ra nếu muốn tái sử dụng phòng trống cho bài trình duyệt. Chỉ dùng môi trường dữ liệu thử.

## Phạm vi vận hành

Máy chủ thử cấp tài khoản giả theo thẻ, tối đa 512 phiên và 16 phòng cấu hình sẵn. PostgreSQL, NATS và hai cổng WebSocket là các tiến trình thật. Bộ chạy thử hiện dùng hạ tầng kiểm thử chung của engine, bao gồm dịch vụ ví dùng cho các phòng khác. Riêng trò này dùng phòng không tiền và tắt đồng bộ ví phía ứng dụng. Không mở các cổng thử ra mạng. Chưa nghiệm thu vận hành công khai, kiểm duyệt nội dung tự do, tải đồng thời riêng của trò này hoặc cân bằng người máy. Không có trò chuyện thoại trong bản thử.
