# Ghép đối thủ theo trình độ, chat đội, phát lại trận và chạy bền

Ngày 16/12/2026. Phạm vi engine dùng chung, giao thức, thư viện tích hợp và bài thử trên một máy. Xem [quyết định kiến trúc](../architecture/decisions/0063-ranked-team-replay.md), [cách gọi từ ứng dụng](../../LOBBY.md#ghép-đối-thủ-theo-trình-độ) và [cách chạy lại](../../../tools/bench/engine-local/README.md#chạy-bền-nhiều-giờ).

**Đạt bài chạy bền hai giờ trên bản `e97c9b7`.** Có 128 người chơi đồng thời, 57.600 lượt mới ở nhịp 8 lượt mỗi giây và 450 lần thử lại. Không có lệnh bị từ chối, không mất kết nối. Độ trễ p99 tính từ lịch phát là 47,07 mili giây. Đã dựng lại và đối chiếu đủ 224.506 lô, số dư khớp cho từng người.

## Tiêu chí nghiệm thu

| Nghiệp vụ | Cách kiểm |
| --- | --- |
| Tìm đối thủ gần trình độ | Dùng điểm do máy chủ lưu, đúng trò, phiên bản và mùa. Hai bên phải cùng ở trong khoảng điểm. Kiểm vé hết hạn, người bị khóa, phòng hết chỗ, xác nhận đồng thời và yêu cầu trễ. |
| Không cấp ghế trùng | 16 tài khoản cùng tìm, mỗi người xác nhận hai lần. Kiểm 8 trận và 16 người khác nhau giữ ghế. Một tài khoản không mở hai vé ở hai mùa hoặc mở thêm trận xếp hạng bằng tay. |
| Ghi điểm một lần | Biểu quyết chơi lại, hoàn tất trận mới và gửi lại lệnh chốt. Hai người ban đầu 1.500 điểm, kết thúc ở 1.484 và 1.516. Dừng, chơi lại và mở phòng thủ công không tự cộng Elo. |
| Cách ly chat đội | Kiểm hai cổng thật, hai đội và một người xem. Khán giả và đối thủ không nhận, đọc hoặc gỡ được tin của đội khác. Kiểm tắt tiếng, mở lại, gỡ tin và xóa lịch sử cuối trận. Từ chối cấu hình thiếu hoặc thừa người. |
| Xem lại đúng quyền | Tra cứu sau khi rời phòng, đọc nhiều trang, tua, chỉnh tốc độ, hủy và phát hiện dữ liệu đứt đoạn. Không mở trận đang chơi, đã hủy, hết hạn, tắt lưu hoặc vượt số khung. Kiểm hai đợt dọn 129 bản hết hạn còn đúng một bản hợp lệ. |
| Xem lại bàn tiền | Hai người nhìn thấy lựa chọn của chính mình và chênh lệch +9 hoặc −10. Sổ trước và sau khi đọc nhiều lần giống nhau. Phí 1, không còn tiền giữ hoặc bút toán lệch. |
| Chạy bền | Phải đủ thời gian, số lượt, cửa sổ, tin đến và biên nhận trùng. Đối chiếu từng số dư, dựng lại sổ và kiểm tra số lô khớp. Không bỏ qua lệnh bị từ chối hoặc cửa sổ xấu. |

## Các bản đo

- `eecd4fd` là bản đầu có cả ba chức năng và kịch bản hai giờ. Đóng băng bản này để có thể kiểm lại đúng mã đã chạy.
- `3fac4f1` bổ sung khóa ngăn ghép trùng giữa nhiều mùa, quyền do bộ luật chia đội, danh sách xem lại cá nhân, kết quả riêng trên bàn tiền, dọn dữ liệu theo lô và kiểm tra độc lập kết quả. Chạy nhanh 32 giây đạt 256 lượt, sau đó chạy riêng 90 phút. Hai phiên đầu có khoảng thời gian chạy đồng thời trên cùng máy, mỗi phiên dùng tài nguyên thử, cổng và dữ liệu riêng.
- `6fbd2fd` giữ nguyên chức năng engine và tách giới hạn thời gian cho kiểm thử đối soát. Phát hiện bài thử xử lý sai trạng thái chờ cấp phòng.
- `e97c9b7` xử lý bước chờ cấp phòng trong kịch bản thử, chạy lại hai giờ từ dữ liệu mới.

## Điều kiện đo

Mỗi phiên có 128 kết nối WebSocket qua hai cổng, hai nút phòng, 16 phòng tải, thêm một phòng luân phiên đấu đội và ghép theo mùa. Mỗi 16 giây có 128 lượt mới, một lần gửi lại, 16 lần đọc sảnh, 16 tin phòng và một tin sảnh. Kiểm số bản tin đến từng kênh theo tổng. Các kết nối xác thực lại mỗi bốn phút. Mỗi vòng có thêm một trận kết thúc và đọc phát lại. Lệnh đấu đội kiểm người nhận trên cả hai cổng.

Dùng PostgreSQL 18.7 ghi bền, NATS 2.15.3 và một luồng ghi ví. Mỗi phiên có PostgreSQL riêng với giới hạn hai lõi và 256 MiB bộ đệm chung. Nhóm tiến trình ứng dụng dùng hai lõi theo cấu hình, ngưỡng bộ nhớ mềm 4 GiB. Máy dùng chung có tải nền. Bộ đếm giảm xung do nhiệt tăng và có mẫu chạm 100°C. Đã giảm trần CPU của ứng dụng trong phiên đầu, sau đó giới hạn tối đa 66% một lõi cho mỗi phiên và hạ thêm khi máy nóng. Các container cơ sở dữ liệu và NATS nằm ngoài giới hạn đó.

## Theo dõi và đối soát

Phiên nghiệm thu chạy liên tục từ khoảng 16 giờ 12 đến 18 giờ 12 theo giờ Việt Nam. Sau khi dừng phát, bộ thử kiểm số dư, dựng lại và đối chiếu sổ tự động. Mã thoát bằng 0. Đã dọn các container và vùng dữ liệu tạm. Hai phiên đầu có thời gian chồng nhau trên cùng máy nên không dùng chênh lệch độ trễ giữa các cột để so tốc độ từng phiên bản.

| Chỉ số | Hai giờ đầu | 90 phút | Hai giờ sau sửa |
| --- | ---: | ---: | ---: |
| Thời gian phát thực tế, giây | 7.200,00 | 5.407,89 | 7.200,00 |
| Cửa sổ đã kiểm | 450 / 450 | 338 / 338 | 450 / 450 |
| Lượt mới hoàn tất | 57.600 | 43.264 | 57.600 |
| Lần thử lại cùng biên nhận | 450 | 338 | 450 |
| Lần mất kết nối | 0 | 0 | 0 |
| Cửa sổ kết thúc muộn | 0 | 0 | 0 |
| Tin đến ở phòng | 57.600 | 43.264 | 57.600 |
| Tin đến ở sảnh | 57.600 | 43.264 | 57.600 |
| Trận đội | 225 | 169 | 225 |
| Trận ghép | 225 | 169 | 225 |
| p99 cao nhất của một cửa sổ theo lịch, ms | 669,47 | 679,49 | 324,01 |
| Độ trễ lớn nhất theo lịch, ms | 794,41 | 724,72 | 425,61 |
| Bộ nhớ tiến trình tạo tải, MiB | 101–119 | 105–123 | 100–127 |
| Đối soát tự động | Lỗi giới hạn thời gian | Lỗi giới hạn thời gian | Đạt |

### Hai phiên đầu và cách khắc phục

Hai phiên đầu hoàn thành đủ lượt và kiểm tra từng số dư qua kết nối của người chơi. Cả hai trả lỗi khi kiểm toàn bộ sổ ở bước cuối. Kết nối PostgreSQL có giới hạn đọc 3 giây, trong khi lần kiểm độc lập cần 6,13 giây cho một lượt đối chiếu. Hai tệp gốc vẫn ghi trạng thái thất bại. Không có phân vị toàn phiên của hai lượt đầu và không có kết quả dựng lại sổ của lượt 90 phút.

Lần hai giờ đầu đã kiểm tra độc lập như sau.

1. Đọc bộ đếm cuối phiên trước khi dừng. Cả 16 phòng đều hoàn tất 3.600 lượt. Tổng 57.600 yêu cầu, không từ chối, không báo quá tải, không lỗi phòng và không đứt chuỗi ghi.
2. Giữ dữ liệu tạm của đúng phiên đó, tạo bản sao riêng rồi kiểm bằng `WalletJournal.audit()`. Có 214.119 lô đã ghi và đã đối chiếu trực tuyến, không có lô tồn. Kiểm đủ 450 trận, 225 cặp ghép và không còn nội dung tin đội.
3. Đặt lại bản đối chiếu bằng `rewind()`, dựng lại từng nhóm 128 lô bằng `project(128)` và kiểm lại. Sau 33,53 giây, 289.032 dòng khớp, gồm 173.312 bút toán. Đúng 128 người còn 96.400 VIN và 80 XU mỗi người, tổng 12.339.200 VIN. Không có tiền giữ, khoản chờ, giao dịch từ chối hoặc chênh lệch sổ. Đã dọn bản sao cùng dữ liệu tạm.

Bản sửa lưu số liệu phát tải trước khi gọi đối soát. Chỉ kết nối của bài kiểm toàn sổ được dùng giới hạn đọc 900 giây. Kết nối xử lý giao dịch giữ nguyên 3 giây. Thiếu kết quả đối soát hoặc thiếu xác nhận kết thúc vẫn bị từ chối.

### Lần kiểm tra giữa hai bản sửa

Bản `6fbd2fd` dừng ở lượt thứ 11.520 sau gần 24 phút. Công cụ thử biết cả hai bên đã nhận lời nhưng yêu cầu được cấp phòng ngay. Dữ liệu kiểm tra có đúng hai vé đã xác nhận, chưa cấp ghế, phòng trống và không có phòng lỗi. Khi phòng đang khóa để cập nhật, máy chủ được phép trả về `CONFIRMED`.

Bản `e97c9b7` dùng `RankedQueue.wait` để chờ chuyển trạng thái của đúng vé. Không phát vé mới, không tự nhận lại và vẫn phải vào trận trong hạn. Kiểm thử riêng khóa phòng bằng kết nối thứ hai, cho cả hai người xác nhận, thả khóa và hỏi lại. Kết quả có đúng một trận và hai ghế. Lần chạy dừng sớm không được cộng vào thời lượng nghiệm thu.

### Đối soát tự động sau sửa

Đủ 29 đợt xác thực lại toàn bộ 128 người. Mỗi người còn 96.400 VIN và 80 XU. Mỗi phòng ghi đủ 3.600 lượt. Không từ chối, quá tải, lỗi phòng hay mất kết nối.

| Chỉ số | Kết quả |
| --- | ---: |
| Lượt trong sổ | 57.600 |
| Bút toán | 173.312 |
| VIN khả dụng của người chơi | 12.339.200 |
| Đóng góp vào hũ | 57.600 |
| Tiền đang giữ | 0 |
| Lỗi sổ | 0 |
| Lô còn chờ | 0 |
| Lô đối chiếu trực tuyến | 224.506 |
| Lô sau dựng lại | 224.506 |
| Dòng kiểm tra | 289.032 |
| Dung lượng thay đổi, byte | 146.276.505 |
| Xả hàng đợi và kiểm sổ trực tuyến, ms | 6.607 |
| Dựng lại và kiểm sổ, ms | 30.433 |

### Độ trễ của phiên sau sửa

Tính trực tiếp từ toàn bộ mẫu. p99 là mức 99% số mẫu không vượt quá. Thời gian theo lịch gồm cả chậm phát và xác thực lại. Đơn vị mili giây.

| Tác vụ | Số mẫu | Trung vị | p99 | Lớn nhất |
| --- | ---: | ---: | ---: | ---: |
| Lệnh từ lúc gửi | 57.600 | 15,06 | 31,98 | 289,61 |
| Lệnh từ lịch dự kiến | 57.600 | 16,11 | 47,07 | 425,61 |
| Đọc sảnh | 7.200 | 1,12 | 6,21 | 60,46 |
| Trọn kịch bản một trận | 450 | 126,55 | 379,53 | 1.110,71 |

### Diễn biến từng tám phút của phiên sau sửa

Mỗi dòng gồm 30 cửa sổ. Cột p99 lấy giá trị cao nhất trong 30 cửa sổ theo lịch dự kiến. Bộ nhớ chỉ tính tiến trình tạo tải.

| Phút | Cửa sổ trễ | p99 cao nhất, ms | Lớn nhất, ms | Bộ nhớ, MiB |
| --- | ---: | ---: | ---: | ---: |
| 0–8 | 0 | 146,40 | 258,32 | 100–115 |
| 8–16 | 0 | 95,34 | 115,48 | 116–118 |
| 16–24 | 0 | 85,55 | 91,38 | 118–118 |
| 24–32 | 0 | 322,99 | 389,19 | 118–120 |
| 32–40 | 0 | 324,01 | 425,61 | 121–121 |
| 40–48 | 0 | 99,05 | 124,40 | 121–122 |
| 48–56 | 0 | 95,07 | 164,81 | 122–122 |
| 56–64 | 0 | 94,18 | 99,70 | 110–122 |
| 64–72 | 0 | 108,56 | 109,63 | 110–122 |
| 72–80 | 0 | 102,52 | 107,52 | 122–124 |
| 80–88 | 0 | 79,85 | 139,56 | 124–125 |
| 88–96 | 0 | 89,73 | 110,39 | 125–125 |
| 96–104 | 0 | 97,36 | 115,05 | 125–125 |
| 104–112 | 0 | 62,98 | 84,99 | 125–127 |
| 112–120 | 0 | 71,72 | 164,58 | 127–127 |

## Kiểm thử hồi quy

- `./gradlew build` đạt. Kết quả XML ghi 299 kiểm thử máy chủ, 0 thất bại, 0 lỗi, 0 bỏ qua. Trong đó có 21 kiểm thử lược đồ và 2 kiểm thử đội hình.
- 142 kiểm thử ứng dụng đạt. Kiểm tra định dạng, kiểu dữ liệu, quy ước giao thức và tương thích với nhánh tích hợp đều đạt.
- 26 kiểm thử Python đạt, gồm 7 cho môi trường cục bộ, 9 cho ví và 10 cho bộ đo engine.
- 12 kịch bản tích hợp qua hai cổng, gồm ba kịch bản mới và chín kịch bản hồi quy về sảnh, phòng, chat và bàn tiền. Phiên ngắn 32 giây trên `ff9ed02` đạt 256 lượt với 2 lần thử lại, xác nhận sổ, không mất kết nối.

Lần chạy toàn dự án đầu tiên có một lỗi ở ca `settleBeforeExpiryWins`. Khoản giữ của bài thử hết hạn trước khi lệnh chốt được xử lý trong khoảng 150 mili giây, ví trả đúng trạng thái đã hết hạn. Đã sửa riêng phép thử để chủ động cho hai khoản cùng tới hạn sau khi chốt một khoản, chờ khoản đối chứng được giải phóng và kiểm tra lại số dư cùng biên nhận khi gửi trùng. Chạy lại 101 kiểm thử ví và lệnh xây dựng dự án đều đạt. Không đổi thời hạn hoặc mã xử lý của ví.

Trong lần chạy liên tiếp năm tệp tích hợp, hai kịch bản chưa khởi tạo được vì mã phiên thử trong cấu hình Gradle bị dùng lại. Đã chuyển sang tạo mã tại tiến trình Java thực sự mở container và tách cấu hình bài bền. Chạy lại đủ 12 kịch bản, kiểm tra đúng số container khi khởi động và không còn container thuộc phiên sau khi đóng. Các thay đổi sau `3fac4f1` chỉ thuộc phần kiểm thử và tài liệu.

Có thể chạy lại kiểm thử chức năng từ gốc kho. Kiểm kê cổng trước khi khởi động. Các môi trường thử tự chọn cổng loopback còn trống và dùng nhãn riêng cho từng lần chạy.

```bash
ss -ltnp
./gradlew build
pnpm generate
pnpm check
pnpm typecheck
pnpm test
pnpm proto:lint
pnpm proto:breaking
python3 -B -m unittest discover -s tools/bench/engine-local
pnpm --dir client/packages/net exec vitest run -c vitest.integration.config.ts test-integration/competition.it.ts test-integration/hosted-rooms.it.ts test-integration/chat-fanout.it.ts test-integration/lobby.it.ts test-integration/table.it.ts
```

## Kết luận về phạm vi

Ghép theo Elo hiện áp dụng cho một đấu một có tài khoản. Trò xếp hạng tự mở dùng điểm mùa, không được chọn đối thủ để tăng Elo. Chat đội dành cho trận không tiền có bật đội. Phát lại phục vụ người đã thi đấu, có thời hạn. Trò cung cấp cách dựng hình riêng cho trạng thái đã công bố. Không thêm trò mới và không triển khai lên hạ tầng thật.

Đo ở nhịp 8 lượt mới mỗi giây mỗi phiên để kiểm tra xác thực lại, cấp phòng, giao tin, ghi tiền, phục hồi số dư và tính liên tục. Chưa suy ra trần số người đồng thời hoặc công suất thương mại. Cần đo giới hạn riêng trên hạ tầng đích theo [kế hoạch lõi](../architecture/ENGINE-CORE-2026-12-15.md).
