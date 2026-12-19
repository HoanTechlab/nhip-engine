# Nhip Engine · Khôi phục sát hạn và kiểm tải theo cặp

Ngày 20/12/2026 · [Kết quả đợt 2 và 3](NHIP-ENGINE-SOCIAL-2026-12-19.md) · [SG-07 và tiêu chí A–H](../tasks/SOCIAL-GAME-EXTRACTION.md) · [Lộ trình](../tasks/NHIP-ENGINE.md)

**Mục tiêu.** Kiểm người chơi chỉ nhận một kết quả khi tiến trình ghi mất ngay sát hạn. Xác minh các vai và nội dung công khai sau khi đổi chủ. Kiểm sảnh khi mất thông báo. Đối chứng lại chênh lệch giữa hai bản cùng ngày và kiểm tải hỗn hợp khi một tài khoản đồng thời chơi Nối Từ và sử dụng ví thử. Toàn bộ phép thử ở máy cục bộ, không thay đổi luật người chơi hay chế độ triển khai.

## Nhóm E · Dừng tiến trình trước và sau khi ghi

[Ca kiểm phục hồi](../../../server/services/cell/src/test/java/bzn/cell/HostedProcessRecoveryTest.java) dùng luật Gián Điệp 6 với ba người chơi và một người xem. Chạy PostgreSQL bật ghi bền và NATS thử. [Tiến trình Java con](../../../server/services/cell/src/test/java/bzn/cell/TurnWriter.java) thực thi lệnh mô tả hoặc đồng hồ hết hạn. Bộ thử chỉ can thiệp tại lệnh xác nhận giao dịch, không thay phần xử lý luật. Trước khi dừng tiến trình, một kết nối độc lập xác nhận phiên bản nhìn thấy trong cơ sở dữ liệu là 0 hoặc 1 đúng theo vị trí dừng.

Rút ngắn riêng hạn đầu tiên trong dữ liệu thử. Đổi nút sở hữu từ n1 sang n2 và tăng thế hệ chủ ghi từ 1 lên 2 bằng giao dịch của bộ thử. Dấu âm là trước hạn ban đầu. Dấu dương là sau hạn. Dùng đồng hồ PostgreSQL cho cả hai mốc. Số đo dưới đây là thời điểm đổi chủ, không bao gồm thời gian chờ phát hiện một nút mất liên lạc trong cụm thật. Bảng ghi một lần chạy trên nhánh thử.

| Việc đang ghi | Dừng | Đổi chủ so với hạn (ms) | Khi gửi lại lệnh mô tả của lượt đầu |
|---|---|---:|---|
| Mô tả | Trước xác nhận | −20 | Lượt cũ bị từ chối, đồng hồ chốt một lần bỏ qua |
| Mô tả | Sau xác nhận | −16 | Trả biên nhận phiên bản 1, giữ đúng nội dung và hạn lượt 2 |
| Hết giờ | Trước xác nhận | +191 | Nút mới chốt một lần bỏ qua và từ chối lệnh cũ |
| Hết giờ | Sau xác nhận | +210 | Giữ nguyên kết quả bỏ qua và hạn lượt 2, từ chối lệnh cũ |

Cả bốn ván đều chuyển trạng thái đúng một lần, có một mô tả (rỗng nếu bỏ qua) và hai khung công khai kể cả khung đầu. Chỉ ván có mô tả đã xác nhận lưu một biên nhận lệnh người chơi. Mỗi người chơi nhận lại đúng từ riêng ban đầu, người xem không nhận từ. Mọi lần rút vai hay từ mới khi khôi phục đều làm ca kiểm thất bại. Chạy lại cả [bài mất kết nối PostgreSQL và nâng lược đồ](../../../server/services/cell/src/test/java/bzn/cell/HostedEntryRecoveryTest.java) để giữ bằng chứng đợt trước.

## Nhóm D · Thoại 12 ghế

[Kịch bản Chromium](../../../client/packages/spy/browser/spy.spec.ts) dùng đường WebSocket do máy chủ chuyển tiếp ở cụm thử. Mỗi ghế nhận tiếng từ đúng 11 ghế khác khi vào ván. Tổng cộng 132 chiều và dừng được cả 12 thiết bị giả lập. Phép thử không xác nhận chất lượng âm thanh, khử vọng, quyền của hệ điều hành trên điện thoại thật hoặc đường truyền Internet.

## NH-04 · Kiểm lại mức giảm đã thấy

Lần trước so mức thấp nhất của ba lần ở mỗi mốc, 400,52 với 338,90 lệnh mỗi giây. Hai nhóm được đo khác thời điểm. Trong một lần thăm dò ngày 20/12, mỗi bản chạy một lần ở cả hai mức trước khi máy hạ xung ở lượt kế tiếp. Không trộn số liệu thăm dò vào đợt đối chứng mới.

Dùng [bộ đo theo cặp](../../../tools/bench/engine-local/paired.py). A là `f4a12bd`, B là `2319ec0`. Hai cây mã riêng, sạch, cùng kịch bản nhiều phòng. Mỗi lượt có 8 phòng, 32 người, 8 lệnh mỗi người, hai nút thực sự giữ phòng, hai cổng và một làn ví. Mỗi chế độ dùng bốn cặp theo thứ tự AB, BA, AB, BA. Khoảng nghỉ 12 giây. Nếu máy hạ xung khi đo, loại cả cặp, chờ thêm 30 giây và chạy lại đúng thứ tự. Mọi lượt được giữ phải đạt kiểm tra lệnh, tin nhắn và sổ. P99 là mức trễ mà 99% mẫu không vượt, tính từ lịch phát.

Loại hai cặp do nhiệt, cặp thứ ba lúc phát tối đa và cặp thứ hai ở 60 lệnh mỗi giây. Cả hai lần đo lại đều đạt. Giữ đủ 16 lượt hợp lệ, kể cả các lượt chậm.

| Chế độ | Cặp | A lệnh/giây | B lệnh/giây | A p99 (ms) | B p99 (ms) | A đúng hạn | B đúng hạn |
|---|---:|---:|---:|---:|---:|---:|---:|
| Tối đa | 1 | 204,29 | 242,65 | 370,84 | 260,07 | Không đặt hạn | Không đặt hạn |
| Tối đa | 2 | 242,97 | 222,28 | 243,45 | 264,80 | Không đặt hạn | Không đặt hạn |
| Tối đa | 3 | 229,58 | 213,35 | 291,97 | 299,35 | Không đặt hạn | Không đặt hạn |
| Tối đa | 4 | 270,77 | 262,10 | 230,81 | 240,22 | Không đặt hạn | Không đặt hạn |
| 60 mỗi giây | 1 | 60,01 | 59,96 | 117,39 | 67,69 | 256/256 | 255/256 |
| 60 mỗi giây | 2 | 59,92 | 60,00 | 73,92 | 87,76 | 255/256 | 256/256 |
| 60 mỗi giây | 3 | 59,91 | 60,01 | 66,17 | 66,27 | 255/256 | 256/256 |
| 60 mỗi giây | 4 | 59,83 | 59,95 | 117,13 | 55,20 | 255/256 | 255/256 |

- **Phát tối đa.** B nhanh hơn ở một trong bốn cặp. Trung vị phần trăm thay đổi tốc độ theo cặp là −5,14%, p99 tăng 3,30%. Tốc độ thấp nhất của A là 204,29 và B là 213,35 lệnh mỗi giây. So hai mức thấp nhất bây giờ cho hướng ngược với lần trước. Biên dao động trong một bản lớn hơn chênh lệch trung vị giữa hai bản. Chưa đủ cơ sở quy nguyên nhân cho phần thay đổi sảnh hay để điều chỉnh cấu hình.
- **60 lệnh mỗi giây.** A đạt 1.021/1.024 lệnh đúng hạn và B đạt 1.022/1.024. Tất cả lệnh trễ sau đó đều hoàn tất. P99 cao nhất của A là 117,39 ms, của B là 87,76 ms. Từng lượt đều đạt tối thiểu 98% đúng hạn và p99 tối đa 250 ms. Trung vị số truy vấn trang từ 38 xuống 37, truy vấn quyền từ 467 lên 476. Độ trễ p99 thấp hơn ở hai trong bốn cặp, chưa đủ để kết luận mức cải thiện bền vững.
- **Tính đúng.** Tổng 4.096 lệnh ví thử, 128 lần gửi lại, 1.024 lượt nhận tin và 14.336 bút toán. Cả hai nút thực sự giữ phòng. Không còn lệnh chưa chốt, khoản giữ hay hàng chờ ví, không sai sổ và không có lần từ chối. Bộ đo giữ tệp riêng cho từng lượt, mã Git và danh sách cặp bị loại.

## NH-05 · Mất thông báo khi vẫn trực tuyến

[Ca trình duyệt](../../../client/packages/spy/browser/spy.spec.ts) dùng hai phiên Chromium. Trình duyệt xem sảnh rộng 390 điểm ảnh. Bộ thử chặn riêng tín hiệu thay đổi danh mục gửi tới trình duyệt này, giữ nguyên phản hồi, nhịp kết nối và giờ của máy. Người mở phòng ở phiên còn lại tạo, rời rồi tạo lại phòng công khai.

- Trong khoảng một phút mất hai tín hiệu, người xem vẫn kết nối. Sau khi tạo, sảnh chưa có phòng mới. Lần đọc định kỳ tiếp theo cho thấy một trong 12 ghế đã có người. Khi chủ rời, phòng còn hiện cho tới lần đọc tiếp theo rồi biến mất. Khoảng cách giữa các yêu cầu đọc lần lượt là 30.022 và 30.026 ms.
- Sau khi cho phép nhận tín hiệu, phòng mở lại xuất hiện theo thông báo. Tổng cộng có bốn lần đọc danh mục trò, gồm lần mở sảnh, hai lần định kỳ và lần nhận tín hiệu. Người xem chỉ mở một kết nối.
- Cả ba ca về phòng công khai, mất thông báo và vé phòng riêng đều đạt. Thử nghiệm xác nhận cơ chế đối chiếu sau 30 giây theo [quyết định 0081](../architecture/decisions/0081-directory-bursts.md). Khi mất thông báo, người chơi có thể thấy chỗ trống đã thay đổi trong thời gian chờ. Máy chủ vẫn xét ghế tại thời điểm vào.

## Nhóm F và G · Tài khoản chơi Nối Từ và dùng ví

[Bài bền](../../../tools/bench/engine-local/soak.py) dùng hai cổng, hai nút, 128 tài khoản và 16 phòng thử ví. Chạy 256 giây ở mức 8 lượt ví mỗi giây. Trong mỗi chu kỳ 16 giây, [mẫu Nối Từ](../../../client/packages/net/test-integration/support/word-chain-soak.ts) mở lại phòng 6200 và chơi đồng thời với trận đội hoặc ghép hạng. Sau từ đầu tiên, chính người mở phòng thực hiện lượt ví đã có trong lịch. Mã ván, trạng thái và hạn của Nối Từ giữ nguyên sau lệnh ví.

| Phép kiểm | Kết quả |
|---|---|
| Phiên và sảnh | 16 chu kỳ, 0 chu kỳ trễ, xác thực lại cả 128 tài khoản một lần, không rớt kết nối. Đủ 2.048 lượt nhận tin phòng và 2.048 lượt nhận tin sảnh |
| Ván | 8 trận đội, 8 trận ghép hạng, 8 ván Nối Từ hai người và 8 ván bốn người. 112 từ được ghi, 144 khung phát lại đúng thứ tự |
| Thử lại và trả phòng | Mỗi ván gửi lại yêu cầu tạo phòng và từ đầu tiên. Sau khi rời, yêu cầu cũ bị từ chối. Không còn chủ, ván đang chạy, người chơi, người xem hay ghế chưa trả. Dọn lâu nhất 34 ms, gồm cả thử yêu cầu cũ và đọc danh mục |
| Ví thử | 2.048 lệnh, 16 lần gửi lặp trả đúng biên nhận. Kiểm số dư cả hai mã cho từng tài khoản. 6.656 bút toán đúng, không còn lệnh dở hoặc khoản giữ. Hàng chờ cao nhất khi lấy mẫu là 2, cuối bài về 0 |
| Từ lịch gửi đến kết quả ví | P99 toàn phiên 34,88 ms, p99 lớn nhất trong một chu kỳ 60,19 ms, lệnh lâu nhất 106,25 ms |
| Bộ nhớ theo mẫu | Tiến trình tạo tải dùng 103–116 MiB bộ nhớ thường trú. Vùng nhớ đối tượng của máy ảo Java cao nhất 65,33 MiB. Thời lượng chưa đủ để kết luận xu hướng |

Một phiên trước bị ngắt sau chu kỳ 14. Bộ kiểm từ chối kết quả thiếu đối soát. Bảng chỉ dùng dữ liệu của lần chạy mới từ đầu. Chỉ ghi kết quả đạt sau khi dừng cụm thử. Đọc lại dữ liệu từng chu kỳ bằng tùy chọn `--check --word-chain` cho cùng kết quả đối soát. Đây là bằng chứng ngắn qua mốc xác thực lại đầu tiên. Giữ mở SG-07.

Chạy lại bài gốc 32 giây với tùy chọn Nối Từ tắt. Đủ 256 lệnh và 1.280 bút toán, không mất kết nối. Đọc lại theo chế độ gốc cho cùng kết quả. Khi yêu cầu bắt buộc có Nối Từ, bộ kiểm từ chối tệp này đúng như dự kiến.

## Chạy lại

Cần JDK 25, Docker, Chromium của Playwright và phiên bản công cụ đúng ma trận dự án. Chuẩn bị thư viện theo tệp khóa, tạo mã giao thức và kiểm cổng trước từng nhóm thử. Chạy từng phép đo tải riêng. [Hướng dẫn đo](../../../tools/bench/engine-local/README.md) mô tả cách chuẩn bị hai thư mục `nhip-before`, `nhip-after` và đọc bằng chứng. Chỉ dùng số CPU bên dưới khi máy có bộ xử lý logic số 2.

```bash
ss -ltnp
pnpm install --frozen-lockfile
pnpm generate
./gradlew :server:services:cell:test --max-workers=2 \
  --tests bzn.cell.HostedEntryRecoveryTest --tests bzn.cell.HostedProcessRecoveryTest
ss -ltnp
pnpm --dir client/packages/spy build:trial
BZN_TEST_VOICE_FULL=1 BZN_VOICE_SOCKET=1 pnpm --dir client/packages/spy exec playwright test \
  browser/spy.spec.ts --project chromium -g 'đủ mười hai ghế'
ss -ltnp
pnpm --dir client/packages/spy exec playwright test browser/spy.spec.ts --project chromium \
  -g 'hai chu kỳ mất thông báo|sảnh công khai, chọn phòng|phòng riêng, mã không đủ'
ss -ltnp
JAVA_TOOL_OPTIONS="-XX:ActiveProcessorCount=2 -XX:TieredStopAtLevel=1 -Dorg.gradle.workers.max=2" \
  taskset --cpu-list 2 python3 -B tools/bench/engine-local/paired.py \
  ../nhip-before ../nhip-after --pairs 4 --rate 60 --pause 12 --retry-hot 2
ss -ltnp
JAVA_TOOL_OPTIONS="-XX:ActiveProcessorCount=2 -XX:TieredStopAtLevel=1 -Dorg.gradle.workers.max=2" \
  python3 -B tools/bench/engine-local/soak.py --seconds 256 --word-chain --summary local/noi-tu-256.json
ss -ltnp
python3 -B tools/bench/engine-local/soak.py --seconds 32 --summary local/doi-chung-32.json
ss -ltnp
pnpm check && pnpm typecheck && pnpm test && pnpm proto:lint && pnpm proto:breaking
pnpm exec buf breaking protocol --against ".git#ref=$(git rev-parse f4a12bd),subdir=protocol"
python3 -B -m unittest discover -s tools/bench/engine-local
python3 -B -m unittest discover -s tools/dot
python3 -B -m unittest discover -s .codex/skills/agile-software-delivery/scripts
ss -ltnp
BZN_DST_SEED=5 BZN_DST_BUG=NONE BZN_P1_RTP=1 ./gradlew build --max-workers=2
```

## Kiểm tra bản tích hợp

Trên `4401f6d`, 357 ca Java trong 77 bộ kiểm đều đạt, không bỏ qua ca nào. Gradle chạy lại kiểm thử dịch vụ phòng và cổng, dùng lại kết quả cho một số mô-đun khác. Khi chạy lại bốn trường hợp dừng tiến trình, thời điểm chuyển chủ lần lượt là −20, −14, +108 và +126 ms so với hạn ban đầu. Kết quả luật, quyền xem và số lượt giống lần đo trong bảng.

Có 181 ca TypeScript và 27 ca Python đạt. Đã kiểm quy chuẩn, kiểu, định dạng giao thức và tương thích với nhánh tích hợp lẫn mốc `f4a12bd`. Các cổng lắng nghe và danh sách định danh dịch vụ Docker sau kiểm tra Java khớp trước khi chạy.

## Nghiệm thu và cải tiến

- **Ứng dụng** · Giữ lịch đối chiếu sau 30 giây và giới hạn đọc do tín hiệu theo quyết định 0081. Mất tín hiệu có thể khiến thông tin trên sảnh trễ một chu kỳ. Chưa có lý do thay lịch cho tất cả người xem.
- **Kiểm thử** · Chuyển từ so hai mức thấp nhất khác ngày sang đo theo cặp, kiểm số liệu gốc và loại cả cặp khi máy hạ xung. Đợt sau cần giữ cùng máy tách biệt, đo thêm khi tăng người xem và ghi riêng chi phí ở nơi ghi dữ liệu trước khi điều chỉnh.
- **Vận hành** · Giữ nguyên thông số triển khai và giới hạn ví. SG-07 còn mở, các kênh dành riêng cho phe chưa được phép bật.

## Phạm vi kiểm tiếp

| Phụ trách | Điều kiện còn thiếu | Bằng chứng cần lưu |
|---|---|---|
| Kiểm thử thiết bị | Điện thoại và máy tính có micrô thật trong cùng phòng. Thử chuyển thiết bị âm thanh, xuống nền rồi trở lại, từ chối quyền, rời ghế, bị thu hồi quyền và nối lại | Phiên bản hệ điều hành, trình duyệt, loại kết nối, số luồng gửi và nhận theo từng giai đoạn. Xác nhận không tự bật micrô. Không ghi âm hoặc lưu từ riêng |
| Vận hành | [Bài nhiều giờ](../../../tools/bench/engine-local/README.md#chạy-bền-nhiều-giờ) trên máy tách biệt, không tranh tài nguyên với tải khác | Đủ 450 cửa sổ trong hai giờ. Không mất lệnh, không rớt phiên, đủ 57.600 lượt ví, không sai sổ, dọn phòng và dịch vụ. Theo dõi các đỉnh bộ nhớ, hàng chờ và thời gian giải phóng |
| Máy chủ và kiểm thử | Diễn tập mất nút thật trong cụm đích, đo cả thời gian phát hiện lỗi và chuyển chủ | Quyền ghi chỉ thuộc một chủ. Đối chiếu phiên bản, hạn, vai, kết quả, lịch sử và độ trễ sau khi phục hồi |
| Phân tích nghiệp vụ và máy chủ | Giữ đóng SG-08 cho tới khi đủ điều kiện. [Giai đoạn kín](../architecture/SOCIAL-GAME-ENGINE.md) cần kiểm riêng | So hai ván cùng ảnh công khai nhưng khác số lựa chọn. So cả thông báo, hạn, lịch sử, phát lại, thoại và quyền theo thiết bị trước khi bật |

**Quay lui.** Các thay đổi chỉ nằm trong bộ thử, phép đo và tài liệu. Bỏ tùy chọn Nối Từ để giữ bài bền gốc. Dùng `loop.py` để đo một phiên bản riêng lẻ. Không thay lược đồ triển khai, giao thức, gói luật phát hành hay cấu hình ví.
