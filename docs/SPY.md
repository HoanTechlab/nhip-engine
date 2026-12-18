# Gián điệp · Mật Hội

Gián điệp là trò chơi suy luận bằng hai từ cùng chủ đề. Dân và Gián điệp mỗi người thấy một từ. Mr. White phải dựa vào gợi ý để đoán từ của Dân. Trò chơi dùng phòng có chủ, đồng hồ và lịch sử của BitZero Next. Mỗi ván có 3–12 người, không đặt cược, không dùng ví. Xem [phân tích, luật và kế hoạch cho giao diện và máy chủ](agile/tasks/SPY.md).

## Chia vai khi bắt đầu ván

| Số người chơi | Dân | Gián điệp | Mr. White |
| --- | --- | --- | --- |
| 3–5 | 2–4 | 1 | 0 |
| 6 | 4 | 1 | 1 |
| 7–9 | 4–6 | 2 | 1 |
| 10–12 | 6–8 | 3 | 1 |

Chỉ đếm người thực sự chơi. Thẻ đầu ván, bàn và lịch sử trò chuyện cùng hiện số lượng ban đầu. Người chơi và khán giả vào hoặc rời phòng sẽ có dòng thông báo riêng trong chat phòng. Tối đa 50 dòng gồm cả tin nhắn, không tính thông báo vào huy hiệu tin chưa đọc.

**Mr. White** không được phát từ, cùng phe Gián điệp. Nếu bị loại, người này có một lần đoán từ của Dân trong 20 giây. Có thể gõ không dấu. Đoán đúng thắng riêng, sai hoặc hết giờ thì xét kết quả hai phe. Dân thắng khi loại hết phe Gián điệp. Phe Gián điệp thắng khi số người còn lại của phe này ít nhất bằng số Dân còn chơi.

## Chơi trên máy phát triển

Từ gốc BitZero Next, dùng Linux có lệnh `ss`, JDK 25, Docker đang chạy, Node.js từ 24.11 và pnpm theo phiên bản của dự án. Lần đầu cần tải phụ thuộc cùng hai ảnh chứa PostgreSQL và NATS. Kiểm tra các cổng rồi chạy lệnh sau.

```bash
ss -ltnp
pnpm install --frozen-lockfile
pnpm demo:spy
```

Đợi dòng **Gián điệp đã sẵn sàng**. Mở địa chỉ cục bộ in ở đó, giữ tiến trình chạy trong lúc thử. Cổng do hệ điều hành cấp tự động. Có thể đặt `BZN_SPY_PORT` nếu cần giữ một cổng trống cho lần chạy kế tiếp. Chương trình từ chối cổng đã có dịch vụ khác. Dừng bằng Ctrl+C trong cửa sổ đã chạy lệnh. Dữ liệu thử bị xóa khi dừng.

- **Chơi với máy** mở phòng riêng gồm bạn và ba máy. Lật thẻ riêng và chọn **Đã nhớ**. Khi cần, bấm **Xem từ** để lật lại. Chuyển thẻ trình duyệt sẽ đóng thẻ bí mật. Đến lượt, viết gợi ý ngắn rồi nhấn **Gửi mô tả**. Khi bỏ phiếu, bấm **Bầu** ngay trên thẻ người bạn nghi ngờ. Chờ lật bài, có thể xem lại diễn biến hoặc chơi lại.
- **Phòng công khai** liệt kê tên chủ phòng, số ghế đã ngồi và trạng thái. Chọn **Còn chỗ** để vào chơi hoặc **Đang chơi** để xem. Khán giả không chiếm ghế. Sảnh làm mới mỗi 6 giây khi trang đang hiện, khi trở lại trang hoặc khi bấm nút làm mới.
- **Tạo phòng** mở hộp thoại đặt biệt danh và chọn quyền vào phòng. Mặc định là **Công khai**. Bạn có thể gửi mã bốn chữ số hoặc liên kết từ **Mời bạn**. Người nhận cũng có thể chọn **Vào bằng mã** rồi đánh dấu **Vào làm khán giả**.
- **Riêng tư** ẩn phòng khỏi sảnh. Chủ phòng chọn **Mời bạn** rồi chọn **Mời người chơi** hoặc **Mời khán giả**. Gửi riêng một liên kết cho mỗi người. Vé dùng một lần trong 15 phút, mất hiệu lực khi đổi chủ phòng. Chỉ có mã phòng thì khách mới không vào được. Sau khi mở liên kết, nhập biệt danh và bấm **Tham gia** ngay trên thẻ đó. Nếu tải lại trước khi xác nhận, cần mở lại liên kết vì ứng dụng đã xóa khóa khỏi thanh địa chỉ.
- **Sẵn sàng** dành cho người ngồi chơi ngoài chủ phòng. Khi có ít nhất ba người chơi và tất cả các ghế khác đã xác nhận, chủ phòng có 45 giây để bấm **Bắt đầu**. Khán giả không cần xác nhận. Nếu ai đó hủy sẵn sàng, có thêm người ngồi chưa sẵn sàng hoặc còn dưới ba ghế, đồng hồ dừng. Khi đủ điều kiện trở lại, đồng hồ đếm lại từ 45 giây.
- **Đổi chủ khi hết giờ** diễn ra ngay cả khi cả phòng không thao tác. Máy chủ chọn ngẫu nhiên một người khác đang ngồi chơi và sẵn sàng, thu hồi vé mời chưa dùng và báo trong chat. Chủ mới có 45 giây để bắt đầu. Chủ cũ vẫn ngồi chơi và có thể hủy sẵn sàng.
- Khi thử cục bộ, có thể thêm máy nếu thiếu người. Mở thẻ mới để dùng phiên thử riêng và đặt biệt danh khác nhau cho dễ phân biệt.
- **Trò chuyện ở sảnh** để tìm nhóm. Mọi người ở sảnh đều xem được tin nhắn. Mỗi khách xuất hiện dưới một số rút gọn. Khi vào phòng, **Thảo luận phòng** hiển thị biệt danh và đánh dấu chủ phòng. Trên điện thoại, chạm **Chat sảnh** hoặc **Thảo luận** ở cuối màn hình. Trong ván, nút chat nằm cạnh đồng hồ. Tin nhắn không hoàn thành lượt mô tả. Khán giả chỉ đọc. Ứng dụng khóa ô nhập của người đã bị loại cho đến khi kết thúc ván. Máy chủ kiểm vai trò thành viên và lệnh cấm chat, chưa kiểm tình trạng bị loại đối với chat chữ.
- **Bật thoại** ở góc dưới bên phải để vào cuộc gọi và yêu cầu quyền mic. Chỉ những người đã tham gia mới nghe nhau. Dùng nút mic để ngừng hoặc mở lại nguồn thu, nút loa để tắt hoặc bật riêng tiếng nghe. Bấm nút điện thoại đỏ để rời cuộc gọi. Nếu bị từ chối quyền mic vẫn nghe được. Người bị loại và khán giả không có quyền thoại.
- **Vào làm khán giả** để xem diễn biến. Khán giả không nhận từ, không bỏ phiếu, không xem lịch sử riêng của người trong ván. Người bị loại còn được theo dõi và nhận điểm theo phe.
- **Xin dừng ván** và **Xin chơi lại** chỉ có hiệu lực khi toàn bộ người tham gia đồng ý. Máy đồng ý với đề nghị này trong bản thử. Phiếu quản lý phòng tách biệt với phiếu tìm gián điệp. Chủ phòng có thể mời ra trước trận hoặc hẹn mời ra khi trận kết thúc.
- **Tải lại trang** trong cùng thẻ để vào lại ván. Nếu đã thoát vì không hoạt động, xem thông báo rồi vào lại theo quyền của phòng. Đọc màn hình không tính là thao tác. Khi còn dưới một phút trước hạn tự rời phòng, bấm **Tôi vẫn ở đây** để xác nhận.

Mã nhóm là mã phòng công khai trong môi trường thử. Địa chỉ chỉ phục vụ chính máy chạy lệnh. Đóng máy chủ thử sẽ mất kết quả. Nếu khởi động lại trên cổng cũ, mở một thẻ mới để có phiên mới.

## Thảo luận và bỏ phiếu

Sau lượt mô tả cuối cùng của mỗi vòng, kể cả khi người cuối bỏ lượt hoặc hết giờ, phòng có **45 giây thảo luận**. Xem lại gợi ý và trao đổi trong kênh phòng. Khi đã có quyết định, bấm **Sẵn sàng bỏ phiếu** một lần. Bạn vẫn có thể trò chuyện. Trên bàn có số người đã xác nhận và dấu tích ở từng ghế.

Máy chủ mở bỏ phiếu ngay khi mọi người còn trong vòng đều sẵn sàng, hoặc tự mở khi hết giờ. Khán giả và người bị loại chỉ theo dõi. Xác nhận không chọn ai để loại. Mỗi người còn chơi có trọn **25 giây** để bầu. Bấm **Bầu** để gửi, chọn người khác để đổi hoặc bấm **Hủy bầu** để rút. Máy chủ chỉ chốt khi hết giờ, kể cả khi đủ phiếu sớm. Nếu hòa, mở **15 giây bầu phụ** với cùng cách bầu và chốt. Vòng mới bắt đầu lại từ bước mô tả.

Thông báo đầu màn hình và tiêu đề thẻ trình duyệt báo đổi giai đoạn. Trên điện thoại, chạm biểu tượng chat cạnh đồng hồ để mở cuộc trò chuyện. Bạn có thể bấm **Sẵn sàng** ngay trong khung chat, theo dõi số người đã xác nhận và bấm **Đi bỏ phiếu** khi mở phiếu. Tin chưa gửi được giữ lại khi quay về bàn. Chế độ giảm chuyển động giữ lại nội dung thông báo.

## Bản web qua Server Hub

Mở mục **Game** trong Hub, chọn **Gián Điệp** và bấm **Vào sảnh**. Có thể dùng trực tiếp [trang chọn game](https://game.hoanit.io.vn/) hoặc [Gián Điệp](https://game.hoanit.io.vn/gian-diep/). Khách nhận phiên riêng với thời hạn một giờ. Trong bản phát hành, tải lại toàn bộ trang có thể làm mất tư cách thành viên của phiên khách. Không chia sẻ tài khoản quản trị Hub. Xem [cấu hình cụm Game](../deploy/game-hub/README.md).

## Luật và dữ liệu

| Thành phần | Trách nhiệm |
| --- | --- |
| [SpyModule](../server/games/spy/src/main/java/bzn/games/spy/SpyModule.java) | Đăng ký gói luật `spy` phiên bản 5 qua `ServiceLoader`. Chọn trong 18 cặp từ. Bản thử cấp bộ sinh số ngẫu nhiên tại máy chủ |
| [SpyRules](../server/games/spy/src/main/java/bzn/games/spy/SpyRules.java) | Nhận danh sách ghế từ engine. Chia từ, chọn lượt, kiểm quyền, tự bỏ lượt, bầu phụ, tính điểm và công bố kết quả |
| [Dữ liệu công khai và riêng](../server/games/spy/src/main/proto/bzn/spy/v1/spy.proto) | `Board` truyền theo `public_state`. `Hand` chỉ có trong `personal_state` của người chơi đã xác thực. Mã người chơi dùng số nguyên 64 bit |
| [Dữ liệu lưu bền](../server/games/spy/src/main/proto/bzn/spy/v1/saved.proto) | `SavedMatch` lưu nguyên cặp từ đã chia, vai, phiếu, người đang tả và lượt. Chỉ sinh mã cho Java. Khôi phục không bốc lại từ |
| [Giao diện TypeScript](../client/packages/spy/src/main.ts) | Mỗi thẻ giữ khóa phiên thử riêng, tự nối lại, đọc thông báo đổi phòng và lấy lại trạng thái. Dựng màn hình bằng [table.ts](../client/packages/spy/src/table.ts) |
| [Máy chơi thử](../client/packages/spy/dev/bots.ts) | Mỗi máy nhận vé mời một lần, kết nối riêng và dùng đúng lệnh của người thật. Chọn gợi ý từ danh mục, bỏ phiếu dựa vào gợi ý công khai và yếu tố ngẫu nhiên. Danh mục không được đóng gói vào trang web |

Các lệnh dùng [đồng hồ chung](MATCH-CLOCK.md) và `HostedRoom.playTurn`. Lệnh 1 gửi mô tả bằng UTF-8, lệnh 2 gửi mã người bị nghi dưới dạng chuỗi chữ số, lệnh 3 bỏ lượt và lệnh 4 xác nhận sẵn sàng bỏ phiếu đều dùng nội dung rỗng. Lệnh 5 hủy phiếu với nội dung rỗng. Lệnh 6 gửi đáp án UTF-8 của Mr. White. Mỗi thao tác có mã UUIDv7, mã trận, lượt và phiên bản. Khi nhiều người bỏ phiếu sát nhau, giữ nguyên biểu mẫu cho đến khi chính người đó gửi hoặc máy chủ đổi lượt. Không chuyển phiếu cũ sang vòng mới.

Luật phiên bản 5 bật [đồng hồ bắt đầu ván](agile/architecture/decisions/0072-host-start-clock.md) cho nhóm mới. Vẫn đọc được bản lưu 1–4.

Luật phiên bản 4 bổ sung Mr. White từ sáu người, công bố cơ cấu vai và [cho phép sửa phiếu trước hạn](agile/architecture/decisions/0071-room-ballots-notices.md). Vẫn đọc được bản lưu 1–3.

Luật phiên bản 3 cho phép 3–12 người. Nhóm 3–6 người có một gián điệp, 7–9 có hai và 10–12 có ba. Máy chủ đọc được bản lưu của luật 1 và 2. Đối với nhóm trên 8 người, mô tả sau chuẩn hóa phải vừa 180 byte để giữ tối đa 66 mô tả cùng các phiếu phụ trong bảng công khai 16 KiB. Ô nhập vẫn cho 60 ký tự theo giới hạn của trình duyệt.

Luật phiên bản 2 bổ sung `PHASE_DISCUSSION` và `Board.ready_to_vote`. Mỗi lần xác nhận giữ nguyên số lượt và hạn chót. Vào lượt bỏ phiếu sẽ tăng số lượt, xóa danh sách xác nhận và mở danh sách ứng viên. Dữ liệu của luật 1 vẫn đọc được. Khi triển khai cần [nâng gói cho phòng trống](ENGINE-MODULES.md#nâng-luật-trong-bảo-trì) và cập nhật trang web cùng đợt.

Để tránh lộ đáp án qua lỗi, bộ lọc chỉ đối chiếu gợi ý với từ của người gửi và các gợi ý đã công bố. Máy chủ giữ kín vai người còn chơi, hai từ và đích từng phiếu. Người đã bị loại được nhận diện là Mr. White khi bắt đầu lượt đoán. Đáp án đoán không phát lên bàn. Khi khóa phiếu, phòng thấy tổng theo từng ứng viên. Khi kết thúc tự nhiên, người tham gia đọc lời giải và điểm từ lịch sử. Không thể ngăn người chơi tự tiết lộ, thông đồng hoặc dùng các cách viết lách luật chỉ bằng bộ lọc này.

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

Máy chủ thử cấp tài khoản giả theo thẻ, tối đa 512 phiên và 16 phòng cấu hình sẵn. PostgreSQL, NATS và hai cổng WebSocket là các tiến trình thật. Bộ chạy thử hiện dùng hạ tầng kiểm thử chung của engine, bao gồm dịch vụ ví dùng cho các phòng khác. Riêng trò này dùng phòng không tiền và tắt đồng bộ ví phía ứng dụng. Không mở các cổng thử ra mạng. Chưa nghiệm thu vận hành công khai, kiểm duyệt nội dung tự do, tải đồng thời riêng của trò này hoặc cân bằng người máy. Chế độ chơi một mình không mở thoại với người máy.

## Bản web dùng dịch vụ thật

```bash
pnpm install --frozen-lockfile
pnpm generate
pnpm --filter @bzn/spy build
./gradlew :server:games:spy:jar :server:services:cell:installDist :server:services:gateway:installDist
```

- Phục vụ nội dung `client/packages/spy/dist` qua HTTPS. Chuyển tiếp cùng tên miền `/identity/` đến dịch vụ định danh và `/ws` đến gateway có hỗ trợ WebSocket. Cho phép đúng nguồn web trong các cấu hình liên quan. Ứng dụng lấy phiên hiện có qua `WebIdentity`, xin phiên khách khi dịch vụ báo 401. Khách không có cookie làm mới nên không được hứa giữ ghế sau khi tải lại toàn bộ trang. Dùng tài khoản đăng nhập để thử luồng này lâu dài.
- Chỉ bản nội bộ `pnpm demo:spy` dùng `dev/dist`, tài khoản thử, `/session` và `/bot`. Không triển khai máy chủ bên trong `dev`. Tắt cache dài cho trang HTML. Tệp tài nguyên có mã băm có thể lưu lâu.
- Gắn `server/games/spy/build/libs/spy.jar` cùng thư viện bản cài của dịch vụ phòng. Nạp qua `ServiceLoader`, giữ nguyên tệp của phiên bản đang chạy. Dùng [quy trình đăng ký phòng](ENGINE-MODULES.md), đặt `BZN_ROOM_BINDINGS` cho dải phòng, mỗi mục có dạng `6100:spy:0`. Cấp 12 ghế và bật phòng có chủ theo [hướng dẫn sảnh](LOBBY.md). Chỉ cấp trên phòng trống. Chọn [chế độ thoại](VOICE.md) phù hợp cho dịch vụ phòng.
- Mặc định bản web dùng 16 phòng liên tiếp từ 6100 đến 6115. Đặt `VITE_SPY_FIRST_ROOM` và `VITE_SPY_ROOMS` khi biên dịch nếu cấp dải khác. Ví dụ `VITE_SPY_FIRST_ROOM=6100 VITE_SPY_ROOMS=1 pnpm --filter @bzn/spy build` tương ứng một phòng. Mã phòng phải có bốn chữ số.
- Trước khi chuyển lưu lượng thật, kiểm tra phiên đăng nhập và phiên khách, quyền truy cập từ mạng ngoài, chống spam, báo cáo vi phạm, sức tải thoại, khả năng nối lại, ghi nhận sự cố và quy trình quay lui. Bản địa phương không chứng minh các điều kiện vận hành này.
