# Gián điệp · Kế hoạch sản phẩm và tiêu chí dùng thử

## Mục tiêu

Một nhóm có thể mở phòng, suy luận qua mô tả, nghi ngờ nhau và kiểm chứng suy đoán khi lật bài. Người thử một mình vào thẳng ván với ba người máy. Đây là trò chơi vui không dùng ví. Biến thể chọn để thử dùng hai từ cùng chủ đề. Không ai được báo trước mình thuộc phe nào. Khác biệt về mô tả cho phép cả gián điệp phát hiện thân phận và tìm cách hòa vào số đông.

## Luật áp dụng từ phiên bản 4

- 3–12 người ngồi ghế và sẵn sàng. Khách xem ngoài danh sách. Xem [bảng phân vai](../../SPY.md#chia-vai-khi-bắt-đầu-ván). Máy chủ đảo hai từ và chọn ghế bí mật cho từng ván.
- Mỗi vòng, lần lượt mô tả tối đa 60 ký tự trong 40 giây. Không nhắc trực tiếp từ của mình. Hết giờ được ghi bỏ lượt. Người bị loại chỉ theo dõi. Mỗi vòng đổi người mở đầu.
- Sau khi cả vòng hoàn thành mô tả, người còn chơi có 45 giây trao đổi và xác nhận **Sẵn sàng bỏ phiếu**. Chỉ mở phiếu khi tất cả người còn chơi đã xác nhận hoặc máy chủ báo hết giờ. Người quan sát và người bị loại không có quyền xác nhận. Bầu phụ mở ngay sau khi hòa.
- Phiếu kín trong 25 giây. Chọn một người khác còn chơi. Chọn là ghi nhận, có thể đổi hoặc hủy tới khi hết giờ. Máy chủ chốt đúng hạn dù đủ phiếu sớm. Phiếu thiếu tính là trắng. Chỉ công bố tổng phiếu theo ứng viên sau khi khóa. Đồng hạng cao nhất thì bỏ phiếu lại một lần trong 15 giây giữa những người đó. Vẫn hòa hoặc không có phiếu thì không loại ai.
- Từ sáu người có một Mr. White cùng phe Gián điệp, không nhận từ, được đoán một lần trong 20 giây khi bị loại. Đoán đúng thắng riêng. Dân thắng khi loại hết phe Gián điệp. Phe Gián điệp thắng khi số còn lại ít nhất bằng số dân. Hai vòng liên tiếp không loại ai hoặc hết sáu vòng mà chưa phân thắng bại thì hòa. Bên thắng được 1 điểm mỗi người kể cả người đã bị loại, còn lại 0. Không suy ra phe từ điểm giữa ván. Hủy bằng biểu quyết của phòng không công bố bí mật hoặc ghi điểm.
- Người chơi không điều khiển máy chủ qua đồng hồ trên màn hình. Ngắt mạng rồi vào lại nhận đúng lượt và phiếu riêng. Người quan sát được đọc diễn biến công khai. Lịch sử kết quả chỉ dành cho người đã chơi theo quyền của engine.

## Thứ tự thực hiện

| Việc | Phạm vi | Điều kiện đạt |
| --- | --- | --- |
| GD-1 · Luật máy chủ (BE) | Gói Java độc lập, hợp đồng dữ liệu, chia từ, chuyển lượt, loại, điểm | Giải mã lại từ dữ liệu đã lưu vẫn cùng lượt và kết quả. Từ người khác và đích phiếu không đi vào dữ liệu chung trong trận. Từ chối sai ghế, sai lượt, phiếu lặp |
| GD-2 · Phòng chạy thử | Dùng máy chủ phòng, hai cổng kết nối, cơ sở dữ liệu tạm, tài khoản thử tách nhau. Máy chơi qua cùng giao thức | Mở một mình được, mở nhiều cửa sổ được, hết giờ và vào lại qua máy chủ thật. Chỉ lắng nghe trên máy thử |
| GD-3 · Giao diện (FE) | Màn vào chơi, tên, tạo và vào bằng mã, khán giả, sẵn sàng, xem và giấu từ, mô tả, bỏ phiếu, kết quả, chơi lại | Thao tác được bằng chuột và bàn phím, dùng được trên màn hình hẹp, không mất câu đang gõ khi nhận cập nhật |
| GD-4 · Kiểm thử và bàn giao | Kiểm thử luật, nhiều kết nối, trình duyệt, hồi quy engine, hướng dẫn chạy | Có bằng chứng đến hết ván và kiểm quyền. Phân biệt rõ giới hạn thử cục bộ với phát hành công khai |
| GD-5 · Thảo luận và báo chuyển giai đoạn | Lượt thảo luận độc lập, số người xác nhận, thông báo trên bàn và trong khung chat điện thoại | Không cho bầu sớm, xác nhận lặp hoặc cả phòng chờ quá hạn. Lấy lại đúng số xác nhận khi nối lại. Giữ tin nháp và không phát lại hiệu ứng mỗi khi có người xác nhận. |

## Phạm vi sau buổi thử

Thu phản hồi về độ gần của cặp từ, mức dễ đoán của máy và thời lượng. Trước khi mở Internet cần thay tài khoản thử, cấu hình hạ tầng thật, kiểm duyệt nội dung tự do, đo tải và kiểm lại trải nghiệm nhiều thiết bị. Bản đầu chưa có thoại và ghép hạng. Phần thoại được bổ sung trong đợt tiếp theo ở cuối tài liệu.

## Nghiệm thu bản thử ngày 16/12/2026

GD-1 đến GD-4 đã chạy trên máy phát triển. [Hướng dẫn chạy và kiểm tra lại](../../SPY.md) mô tả điều kiện môi trường và giới hạn của tài khoản thử.

| Phép kiểm | Kết quả |
| --- | --- |
| Luật và kiến trúc | 311 kiểm thử Java đạt, trong đó 8 bài của Gián điệp. Bao gồm 200 ván mô phỏng với 4–8 ghế, mã người chơi 64 bit, khôi phục ván từ bản lưu, bầu phụ, loại nhầm, thắng theo phe và hòa |
| Giao diện và công cụ | 148 kiểm thử TypeScript đạt, gồm 4 bài của trò. Đạt 32 kiểm thử Python cho công cụ. Biome, kiểm kiểu, kiểm quy chuẩn giao thức và kiểm tương thích giao thức lõi đều đạt |
| Kết nối thật | Một bài Gián điệp với hai cổng, bốn ghế, một khán giả, gửi phiếu đồng thời, điểm, lịch sử và bản phát lại. Ba bài hồi quy đồng hồ của engine cũng đạt |
| Trình duyệt | Sáu lượt kiểm trên Chromium, Firefox, WebKit đều đạt. Mỗi trình duyệt chạy một kịch bản với máy trên màn hình hẹp và một kịch bản phòng bốn người chơi cùng khán giả |
| Kiểm bổ sung | Để hết hạn 40 giây khi đang nhập, phòng ghi bỏ lượt và không phát câu nháp. Thử hẹn mời ra, hủy hẹn, biểu quyết chơi lại, hẹn lại và biểu quyết dừng. Số ghế lần lượt là 4, 4 và 3 sau lần hẹn đầu, mở ván mới và dừng |

Hai lỗi cần lưu ý khi mở rộng trò tương tự. Thay toàn bộ biểu mẫu mỗi khi có phiếu có thể làm mất thao tác lúc người dùng đang bấm. Giao diện nay giữ biểu mẫu trong cùng lượt và chỉ cập nhật bộ đếm khi người khác bỏ phiếu. Bộ lọc bỏ dấu từng chặn nhầm “chơi” khi từ bí mật là “chó”. Đã chuyển sang so khớp theo cụm trọn chữ và kiểm tra cả cách chèn dấu giữa các ký tự.

Kết quả trên xác nhận luồng chơi thử cục bộ. Chưa đo sức tải riêng của Gián điệp hoặc thử với nhóm người ngoài mạng nội bộ. Chưa dùng số liệu này để kết luận trò chơi cân bằng hay đủ điều kiện phát hành công khai.

## Đợt nâng cấp trải nghiệm và thoại ngày 16/12/2026

Mục tiêu là đưa cuộc gọi vào engine để luật khác dùng được, nâng trải nghiệm bàn chơi và tách bản phát hành khỏi máy chủ thử. Xem [quyết định kiến trúc](../architecture/decisions/0065-room-voice.md), [cấu hình thoại](../../VOICE.md) và [quy trình đóng gói web](../../SPY.md).

| Tiêu chí | Kết quả và phạm vi |
| --- | --- |
| Giao diện bàn chơi | Nhân vật điểm ảnh vẽ riêng, nút có phản hồi, thẻ kín lật theo thao tác, tự ẩn khi đổi thẻ trình duyệt, gợi ý theo từng ghế, cảnh báo cuối lượt, bầu trực tiếp và lật hai từ cuối trận. Có chế độ giảm chuyển động |
| Luồng nhiều người | Chromium, Firefox và WebKit đều qua luồng màn hình hẹp, tải lại, chơi lại, dừng, nhóm bốn người và một khán giả, bỏ phiếu đồng thời và đọc kết quả |
| Quyền trong engine | Thử trên hai cổng kết nối, ván năm người loại một dân, trò có quyền thay đổi theo lượt và trò không bật thoại. Ghế bị loại không gửi hay nhận đề nghị mới. Tín hiệu không gia hạn ghế |
| Thoại Chromium | Thiết bị giả lập nhận năng lượng âm thanh hai chiều qua kết nối trực tiếp và TURN cục bộ. Từ chối quyền mic vẫn nghe được. Tắt mic, tắt loa, rời, vào lại và bị mời ra đều được kiểm tra |
| Đủ tám ghế | Dùng `BZN_TEST_VOICE_FULL=1`. Kiểm tra đường truyền đang dùng từ `selectedCandidatePairId`. Cả tám ghế cùng có bảy kết nối và bảy luồng nhận có âm thanh sau khi mở ván. Dọn hết kết nối và mic khi rời thoại |
| Kiểm tra bổ sung | Firefox nhận đúng hai âm thử xấp xỉ 500 và 1.100 Hz. WebKit nhận đúng âm từ Chromium, chiều phát từ WebKit không xác nhận được tần số. Phép thử WebRTC trực tiếp không qua engine cho cùng sai lệch trên trình duyệt tự động. Cần kiểm tra trên Safari và iPhone thật |
| Phân phối | Gói SDK cài và biên dịch được ở dự án độc lập. Bản web phát hành không có đường dẫn cấp phiên thử, tạo máy hoặc khóa thử. Đã thử mở phòng và vào thoại với gateway Java và phản hồi định danh mô phỏng. Chưa nghiệm thu đăng nhập thật trên tên miền công khai |

Hai ca chuyển chủ phòng ở tầng dịch vụ gặp lỗi thời gian khi chạy đồng thời nhiều bộ kiểm. Bộ Java chạy lại thành công, giữ nguyên các ngưỡng. Một lần biên dịch lại thay tệp JAR của tiến trình thử đang chạy, khiến lớp chat đội không nạp được khi mở trận. Mỗi lần khởi động máy chủ thử nay giữ riêng các JAR trong dự án.

Chưa dùng kết quả một phòng để cam kết tải thương mại. Cần thử nhiều phòng liên mạng trong thời gian dài, đo âm thanh với thiết bị thật, đánh giá chi phí TURN, quản lý khiếu nại và diễn tập vận hành trước mở rộng.

## Đợt đưa Game lên Hub ngày 17/12/2026

| Phạm vi | Kết quả |
| --- | --- |
| Trò chuyện | Sảnh và phòng dùng cùng kết nối. Tách bản nháp, bỏ đăng ký cũ khi chuyển kênh. Giữ 50 tin gần nhất, bỏ trùng theo mã, xử lý tin bị gỡ. Khán giả chỉ đọc. Mật Hội khóa ô nhập của người bị loại trong ván. |
| Trình duyệt | Chromium, Firefox và WebKit qua các bài chơi, vào lại và chat trên màn hình nhỏ. Chromium thêm gọi hai chiều với mic mô phỏng. Mười bài đạt, năm cấu hình bỏ qua theo điều kiện của bộ thử. |
| Web công khai | Từ danh mục vào Gián Điệp qua HTTPS, cấp phiên khách, kết nối WSS. Bốn người chơi và một khán giả cùng nhận tin. Cả bốn người gửi mô tả và bỏ phiếu đến khi có kết quả. Kiểm lại đường đi bằng [bài thử riêng](../../../client/packages/spy/browser/public.spec.ts) sau triển khai. |
| Mic | Hồ sơ Chrome mới không yêu cầu quyền khi mở phòng, chọn Thử mic hiện hộp quyền trên tên miền công khai. Sau khi được cấp, nguồn thu mô phỏng kết thúc. Bật mic trực tiếp và Chỉ nghe đã kiểm ở cụm nội bộ có thoại. |
| Giới hạn | DNS mặc định của mạng kiểm thử từng trả trống bản ghi A trong khi hai trình phân giải công cộng trả đúng. Cần theo dõi. TURN của nhà cung cấp chỉ kiểm với phản hồi mô phỏng. Chưa có khóa thực, chưa nghiệm thu thoại hai mạng Internet. |

Đường triển khai nằm trong [hướng dẫn vận hành](../../../deploy/game-hub/README.md).

## GD-5 · Thảo luận và xác nhận trước khi bỏ phiếu ngày 17/12/2026

- Máy chủ dùng lượt chung 45 giây và lưu các ghế đã xác nhận. Kiểm thử luật có cả người đã bị loại, lệnh trùng, bầu sớm, hết giờ, bầu phụ và vòng kế tiếp. Hai bài kết nối thật xác nhận quyền của khán giả, hạn chót không đổi, nhận nhiều lệnh cùng lúc và phát lại.
- Kịch bản bốn người cùng một khán giả đã đạt trên Chromium, Firefox và WebKit. Sau khi vào lại bằng phiên thử, ghế đã xác nhận vẫn giữ dấu tích. Người dùng màn hình hẹp có thể bấm sẵn sàng từ khung chat và quay lại bỏ phiếu mà không mất nháp.
- Có 11 lượt kiểm trình duyệt đạt. Bài chờ đủ 45 giây khi chỉ ba trong bốn người xác nhận và bài gọi thoại bằng thiết bị mô phỏng chỉ chạy trên Chromium. Bốn lượt tương ứng trên Firefox và WebKit được bỏ qua theo cấu hình.
- Đã thử nâng luật trên bản sao dữ liệu của 16 phòng trống bằng lệnh nâng phiên bản của engine, kiểm tra đủ lịch sử đăng ký gói và giữ lại ván đã hoàn thành.

## GD-6 · Sảnh công khai và mời vào phòng riêng ngày 18/12/2026

Người chơi cần tìm bàn còn chỗ hoặc rủ nhóm riêng mà không công khai tên chủ phòng. Bố cục dùng [lưới đáp ứng](https://mui.com/material-ui/react-grid/), [hộp thoại](https://mui.com/material-ui/react-dialog/) và [ngăn tạm thời](https://mui.com/material-ui/react-drawer/) theo Material UI. Giao diện dùng HTML, CSS và TypeScript hiện có, kèm Roboto tự phục vụ. Luật chơi và thời hạn lượt được giữ nguyên.

| Tình huống | Điều kiện nghiệm thu |
|---|---|
| Tìm phòng | Chỉ hiện các phòng công khai đang phục vụ, có chủ, thuộc đúng trò chơi. Lọc còn chỗ và đang chơi. Đếm ghế riêng với khán giả. Hỗ trợ vào chơi hoặc xem khi đủ ghế. |
| Tạo phòng | Chọn công khai hoặc riêng tư và sửa biệt danh trước khi gửi. Phòng riêng bị loại ngay tại truy vấn sảnh. Người ngoài không vào được bằng mã. |
| Chia sẻ | Liên kết công khai cho phép chọn vai trò. Chủ phòng riêng cấp vé theo vai trò, dùng một lần. Khóa không được gửi qua truy vấn HTTP hoặc lưu trong bộ nhớ phiên. |
| Bàn chơi | Luật, thoại, kênh chữ, thảo luận, nhắc lượt và bỏ phiếu tiếp tục hoạt động trên màn hình rộng và hẹp. |
| Phát hành | Thay dịch vụ phòng, giao thức và tài nguyên web trên cụm trống. Giữ gói luật và dữ liệu hiện có. Kiểm tra người chơi khách từ tên miền thật. |

Kết quả kiểm tra ngày 18/12/2026

- Bản dựng Java, kiểm tra mã, kiểu dữ liệu và giao thức đạt. Có 160 bài kiểm thử ứng dụng và ba bài kết nối engine đạt. Bài kiểm tra phân quyền đọc trực tiếp trang danh mục từ máy chủ với một khách khác.
- Bộ kiểm tra trình duyệt có 17 lượt đạt. Hai tình huống đồng hồ thật và thiết bị thoại mô phỏng chỉ chạy trên Chromium nên có bốn lượt bỏ qua trên Firefox và WebKit. Sau chỉnh sửa cuối, chạy lại chín lượt về danh sách, phòng riêng và chat trên cả ba trình duyệt, đều đạt. Kích thước màn hình được mô phỏng trên máy kiểm thử.
- Hai tình huống qua tên miền công khai đã đạt trên Chromium. Một tình huống kiểm tra phòng công khai với khán giả và thảo luận. Tình huống còn lại xác nhận phòng riêng ẩn khỏi sảnh, từ chối nhập mã và cho phép vào bằng liên kết. Khi đóng phiên thử, cả 16 phòng đã sẵn sàng, không còn người thử hay trận đang chơi.

## GD-7 · Phòng 12 người và cuộc gọi chủ động ngày 18/12/2026

[Gián Điệp của Đấu Trí](https://dautri.com/gian-diep) công bố 3–12 người. Mật Hội cũng nhận 3–12 người chơi và tách khán giả khỏi số ghế. Tỷ lệ chia vai là lựa chọn cân bằng của Mật Hội. Luật 3 có một gián điệp khi có 3–6 người, hai khi có 7–9, ba khi có 10–12. Giữ nguyên lượt thảo luận và cách tính thắng, thua, hòa.

| Việc cần kiểm tra | Điều kiện đạt |
| --- | --- |
| Vào phòng | Tạo công khai hoặc riêng tư. Không cho bắt đầu với hai người. Cho nhóm ba người đã sẵn sàng mở ván. Khi đủ 12 ghế vẫn có thể xem theo quyền của phòng. |
| Màn hình nhỏ | Thấy ngay ô nhập khi đến lượt ở bàn đông. Sau khi chọn người, nút chốt phiếu luôn trong tầm thao tác. Nút chat và thoại không chồng nhau. |
| Bắt đầu gọi | Không thu âm khi vào phòng. Chỉ sau khi bấm **Bật thoại** và được máy chủ chấp thuận mới xin quyền mic. Từ chối quyền vẫn nghe được. |
| Đang gọi | Mic và loa độc lập, tắt riêng được một người. Phân biệt người mở mic và người đang nói. Nút đỏ rời kênh, vẫn ở trong phòng. |
| Mất quyền | Dừng nguồn thu nếu rời cuộc gọi, rời phòng, bị mời ra, bị loại hoặc mất kết nối. Không bật lại mic khi nối lại. Xử lý cả phản hồi xin quyền đến muộn. |
| Đường truyền | Kênh WSS một nút theo [ADR-0070](../architecture/decisions/0070-room-voice-socket.md). Kiểm tra 12 máy với 132 chiều tiếng, thử riêng qua tên miền thật với ba phiên và kiểm quyền khi chưa vào kênh. |

### Vận hành

Thử nâng phòng trên bản sao trước khi cập nhật cụm trống. Việc dừng nút có thể ghi thêm sự kiện. Sau khi nút dừng hẳn, phải đọc lại phiên bản và số thứ tự cuối của từng phòng, loại các phòng đã nâng thành công khỏi danh sách còn lại. Giữ điều kiện kiểm tra số thứ tự của `room-upgrade`. Chỉ mở lại khi đủ 16 phòng ở cùng luật và đúng số ghế. Kiểm tra chủ phòng, lịch sử, mã gói và trạng thái lỗi sau khi mở.

### Kiểm tra ngày 18/12/2026

- Bản dựng Java, kiểm mã, kiểu dữ liệu, giao thức, 161 bài phía ứng dụng và 5 bài kết nối engine đều đạt. Kiểm tra biên 2, 3, 12 và 13 người, 400 ván mô phỏng và bảng 66 mô tả với 12 lượt kiểm phiếu.
- Cuộc gọi WSS hai chiều chạy được trên Chromium, Firefox và WebKit. Chromium dùng mic mô phỏng. Firefox và WebKit dùng âm chuẩn. Bài Chromium 12 người nhận đủ 11 nguồn ở từng máy khi mở trận. Thử thêm đóng mic sau phản hồi quyền muộn, mất kết nối rồi vào lại thủ công và tắt tiếng riêng một người.
- Bài WebKit có bốn người chơi và một khán giả vượt thời hạn khi chạy đồng thời với nhiều phiên khác. Chạy riêng với thời hạn 200 giây đã hoàn thành trong khoảng 90 giây. Bộ thử âm thanh WebKit cần giữ đối tượng thiết bị mô phỏng suốt lần nạp trang.
- Phòng riêng qua tên miền công khai nhận đúng ba phiên, phiên chưa tham gia không nghe tiếng, các phiên đã tham gia nhận đủ hai nguồn còn lại. Kiểm tra lại 16 phòng có chủ xử lý, mỗi phòng 12 ghế, không có phòng lỗi. Còn cần thử trên điện thoại thật qua Wi-Fi và mạng di động độc lập để đánh giá độ trễ và tiếng vọng.

## Chat, nhắc lượt cá nhân và màn hình hẹp

Xem [báo cáo một vòng từ phòng riêng tới bảng kết quả](SPY-ROUND-UX.md). Đợt này thay giao diện, giữ hợp đồng mạng, luật 3, thời hạn ván, quyền người xem và luồng gọi của engine.

| Điều kiện | Nghiệm thu |
| --- | --- |
| Hai máy trong phòng có cùng lúc bật nhắc | Chỉ người còn chơi, đến lượt mô tả và chưa hết hạn mới được nhắc. Không rung ở thảo luận, bầu, nhận tin, cập nhật đồng hồ hay tải lại cùng lượt. Thử hiệu ứng tại chỗ không bật tùy chọn. |
| Đọc hoặc soạn dở | Đổi cỡ không thay kênh. Trên điện thoại kéo lên, kéo xuống, đóng, nhận tin rồi mở lại. Nút tin mới đưa về cuối. Rời phòng xóa nháp của phòng đó. |
| Chat khi đang chơi | Thấy đồng hồ, quay về đúng ô nhập, xác nhận thảo luận bằng nút dùng chung, đổi sang bỏ phiếu mà không mất nháp. Khán giả vẫn chỉ đọc. |
| Chat khi đang gọi | Chuyển cùng nút mic giữa thanh gọi và chat, giữ trạng thái tắt và kết nối. Không tự bật lại. |
| Gần hết hạn | Trong phút cuối xuất hiện lối xác nhận ở chat. Chỉ gia hạn nếu người dùng chủ động thao tác. |

Ngoài bài trong `browser/spy.spec.ts`, có thể chạy riêng một ván qua tên miền đã triển khai. Cần đặt `BZN_GAMES_QA_ORIGIN` cho cụm Game được phép kiểm thử. Kịch bản tạo phòng riêng và ba phiên khách, dùng vé mời, gửi mô tả, nhắn trong phòng, kiểm phiếu tới kết quả rồi rời phòng. Chỉ thêm `BZN_GAMES_QA_SHOTS=1` nếu cần lưu ảnh ở thư mục kiểm thử cục bộ.

```bash
BZN_GAMES_QA_ROUND=1 pnpm --filter @bzn/spy exec playwright test browser/public.spec.ts --project=chromium --grep "ba khách mô tả"
```

## GD-8 · Phân vai, thông báo phòng và phiếu sửa được ngày 18/12/2026

Mục tiêu là để cả nhóm nắm số lượng từng vai ngay khi bắt đầu, nhận ra người vào hoặc rời phòng trong lúc thảo luận và đổi ý khi vẫn còn thời gian bầu. Xem [luật 4 và bảng chia vai](../../SPY.md#chia-vai-khi-bắt-đầu-ván) và [quyết định của engine](../architecture/decisions/0071-room-ballots-notices.md).

| Tình huống | Kết quả kiểm tra |
| --- | --- |
| Chia vai | Kiểm tra từ 3 đến 12 ghế. Từ 6 người có một Mr. White. Khán giả đọc cơ cấu chung, không nhận thẻ. Chỉ Mr. White có thẻ không từ. |
| Bầu loại | Bấm Bầu ghi ngay một lựa chọn. Đổi vẫn tính một phiếu, hủy giảm một. Lệnh cũ không ghi đè lệnh mới. Khán giả và người bị loại không có nút bầu. Chỉ kiểm khi hết 25 giây hoặc 15 giây bầu phụ. |
| Thông báo trong chat | Có dòng vào và rời của cả người chơi và khán giả, tách khỏi tin do người chơi gửi. Nạp lại cùng phiên không ghi trùng, đổi nhóm không lộ lịch sử cũ. |
| Đoán từ | Chỉ Mr. White vừa bị loại có 20 giây đoán một lần. Kiểm tra cả đúng, sai, hết giờ và không lộ câu đoán. Khi Mr. White còn chơi thì loại hết gián điệp chưa đủ để Dân thắng. |
| Máy chủ và trình duyệt | 13 bài luật và 5 bài tích hợp Gián Điệp đạt. Các luồng chat và bầu bốn người có khán giả đạt trên Chromium, Firefox, WebKit. Chromium chạy thêm ván sáu người và thảo luận đủ thời gian. |
| Nâng cấp | Thử trên bản sao trước. Áp dụng V27 và V28, nâng đủ 16 phòng trống lên luật 4, kiểm tra 12 ghế mỗi phòng, không có phòng lỗi. |
| Phòng riêng qua tên miền thật | Sáu khách vào bằng vé mời. Cả nhóm thấy 4 Dân, 1 Gián điệp và 1 Mr. White. Sau 6 phiếu và hết thời gian bầu, chỉ Mr. White được đoán. Đoán đúng nhận 1 điểm, năm người khác nhận 0. Chat báo khi có người rời. |
| Ván nhỏ và thoại | Ván ba người hiển thị 2 Dân, 1 Gián điệp và 0 Mr. White. Ba máy dùng mic mô phỏng kiểm tra quyền nghe, tắt mic và ngắt cuộc gọi. Chưa đánh giá âm thanh qua mic vật lý trong đợt này. |
| Nút bầu trên điện thoại | Ảnh chụp màn hình 390 px phát hiện nền nút Hủy bầu bị đổi khi rê chuột. Đã sửa và kiểm tra lại nền vàng, vùng bấm cao 44 px cho cả bầu chính lẫn bầu phụ. |

## GD-9 · Chủ phòng bắt đầu trong 45 giây ngày 19/12/2026

- Chủ phòng chỉ bấm **Bắt đầu**. Khi có ít nhất ba người ngồi chơi và các ghế ngoài chủ đã sẵn sàng, tất cả thành viên thấy cùng một hạn ở phòng chờ và trong chat. Hủy xác nhận hoặc thiếu ghế thì dừng đếm. Chỉ khởi động lại khi đủ điều kiện.
- Khi hết hạn, chuyển quyền cho đúng một người chơi khác đã sẵn sàng. Giữ ghế của chủ cũ, hủy vé chưa dùng và ghi một dòng thông báo. Chủ mới có thể bắt đầu ngay trong 45 giây tiếp theo. Không đổi quyền theo đồng hồ này trong ván.
- [Quyết định 0072](../architecture/decisions/0072-host-start-clock.md) dùng đồng hồ máy chủ cho nhóm chơi vui có bật luật. Gián Điệp bật từ bản 5. [Cách nâng cấp và kiểm tra](../../../deploy/game-hub/README.md#nâng-phòng-từ-luật-4-lên-5).

| Kiểm tra | Kết quả |
| --- | --- |
| Máy chủ và giao diện | Bản dựng Java đạt. Báo cáo ghi nhận 335 bài, trong đó có 26 bài lược đồ dữ liệu và 13 bài luật Gián Điệp. 161 bài kiểm thử trong bộ pnpm đạt. Kiểm tra định dạng, kiểu và giao thức đạt. |
| Tích hợp | Cả 6 bài Gián Điệp đạt. Máy chủ phát sự kiện đổi chủ dù không ai đọc trạng thái trong 45 giây. Lệnh của chủ cũ và vé chưa sử dụng đều bị từ chối. |
| Trình duyệt | Ba phiên Chromium với hai màn hình hẹp thử hủy rồi sẵn sàng lại. Đủ 45 giây, chủ mới bắt đầu ngay. Sau biểu quyết dừng, chỉ ghế chủ tự sẵn sàng. Rời phòng khi còn hai người dừng đồng hồ. |
| Các luồng liên quan | Phòng bốn người có khán giả, mô tả, thảo luận và bỏ phiếu đạt trên Chromium, Firefox và WebKit. Lần chạy chung bị ngắt khi đang thử WebKit. Đã chạy lại riêng và đạt. Chromium kiểm tra thêm chơi lại với máy, phòng riêng, phòng công khai và ván sáu người. |
| Nâng cấp | Thử trước trên bản sao, sao lưu khi tất cả các phòng đã trống rồi áp dụng V29. Cả 16 phòng mở lại ở luật 5 với 12 ghế mỗi phòng. Web trả đúng các tệp đã dựng. |
| Hai ván riêng qua tên miền thật | Ván sáu người bắt đầu trực tiếp và kết thúc sau khi Mr. White đoán từ. Ván ba người chuyển quyền đúng một lần. Trong lần đo này, thông báo được ghi sau hạn 16 ms và ván bắt đầu sau hạn 0,68 giây. Cả ba người cùng đi qua mô tả, chat, bầu và nhận cùng kết quả. Sau khi khách thử rời đi, không còn phòng bận, hạn chờ hoặc phòng lỗi. |
