# Đối soát ví, tải lúc vào lại và khôi phục trò chuyện

Ngày 16/12/2026. Tiếp theo [biên bản ngày 15/12](ENGINE-CORE-2026-12-15.md) và [kế hoạch hoàn thiện lõi](../architecture/ENGINE-CORE-2026-12-15.md). Mốc đầu `c7116a1` trên `integration/p0.2`. Chỉ dùng tài khoản, ví và dịch vụ tạm cho kiểm thử.

## Kết quả chính

- K5 đã chặn trả nhầm trạng thái giao dịch khi mã thao tác cũ trỏ sai biên nhận. Có công cụ kiểm tra dữ liệu lịch sử chỉ đọc.
- K5 và K6 đã giới hạn lượt đọc khi nhiều người vào lại. Làn ghi đang hoạt động vẫn chốt được khoản giữ trong phép thử chặn cả ba lượt đọc.
- K3a và K4 dùng chung cách nhận tin, khôi phục lịch sử và xử lý thu hồi ở thư viện và giao diện. Một phòng có thể phục hồi sau khi sảnh đã sẵn sàng.
- K7 **chưa đạt**. Thông lượng trung vị tăng 11,2% so với đối chứng V14. Ở lịch 10.200 giao dịch/giây, bộ tạo tải vẫn bỏ 8,07% số lượt vì hết chỗ chờ. Độ trễ còn vượt mục tiêu.

## K5 · Biên nhận và nâng cấp

**Tái hiện trước khi sửa.** Ở V13, thao tác mới dùng lại mã của một giao dịch khác nội dung có thể nhận `MISMATCH` lần đầu rồi `DUPLICATE` kèm trạng thái của giao dịch kia ở lần sau. Người chưa có ví cũng có thể để lại mã thao tác dù chưa tạo giao dịch. Đây là lỗi báo kết quả. Phép thử không phát hiện tiền bị trừ hai lần.

**Điều kiện đạt.** [V14](../architecture/decisions/0056-spin-receipts.md) ở `687a06c` kiểm loại giao dịch, trạng thái, người ghi nợ và dấu nội dung trước khi trả kết quả. Hai người tranh một mã chỉ có một lần ghi. Mở ví sau lỗi chưa có tài khoản rồi gửi lại cùng mã được thực hiện một lần. Dấu cũ sai hoặc thiếu biên nhận không thể chứng minh đã trả tiền.

**Đối soát.** `92a16c9` thêm [truy vấn và hướng dẫn](../../WALLET-RECEIPTS.md). Đọc trang rỗng, 1.001 kết quả hợp lệ gồm cả thiếu tiền và sáu dạng bất thường chèn riêng. Mỗi trang kiểm tối đa 1.000 mã. Chạy hai lần ra cùng báo cáo và giữ nguyên số dư. Khi thiếu phân vùng phải kiểm tra kho lưu trữ. Chưa rà dữ liệu của hệ thống đang vận hành.

**Ghi sổ.** [V15](../architecture/decisions/0057-wallet-write-plans.md) ở `68ac259` dùng lại kế hoạch truy vấn của ba hàm ghi, tránh tra hũ hai lần và gom nhiều dòng sổ trong cùng câu SQL. `WalletWritePlanTest` chạy cùng lệnh trên cùng trạng thái ban đầu ở V14 và V15, so kết quả, tài khoản, dấu thao tác, giao dịch, từng dòng sổ và khoản chờ cộng. Chỉ bỏ qua thời gian do cơ sở dữ liệu sinh. Có ca sai hũ, thiếu tiền, chưa mở ví, gọi lặp và xung đột mã.

**Nâng từ V12 trở về trước.** Ngừng nhận mới, xử lý hết lệnh đã nhận và dừng mọi tiến trình ví cũ theo [quy trình V13](../architecture/decisions/0052-hold-owner.md). Nâng lược đồ theo thứ tự tới V15 rồi chạy phiên mới. Kiểm tra công cụ SQL ngoài repo nếu có dùng hàm trung gian `bzn_wallet_post_spin` đã bỏ ở V15. Đường gọi công khai `bzn_wallet_spin` giữ nguyên chữ ký. Không xóa hay tự sửa dấu cũ.

## K5, K6 · Tách đọc và ghi

Ở `925217c`, [số dư và lịch sử có hàng đợi riêng](../architecture/decisions/0058-bounded-wallet-reads.md). Số dư có hai truy vấn đồng thời, tối đa 64 yêu cầu mỗi truy vấn và 256 yêu cầu chờ. Lịch sử có một truy vấn và 64 chỗ chờ. Khi hết chỗ hoặc lúc lấy ra đã chờ từ 750 ms, máy chủ trả `RATE_LIMITED` kèm gợi ý chờ 250 ms. Lỗi dữ liệu trả `UNAVAILABLE`. Các mức này dùng để kiểm tra cục bộ.

Giữ ba lượt lấy kết nối đọc, thêm đủ việc chờ rồi gửi một yêu cầu vượt trần cho mỗi loại. Chỉ hai yêu cầu đọc vượt trần bị báo bận. Chốt được khoản giữ trước khi mở lại kết nối đọc. Sau khi mở, 258 yêu cầu số dư dùng sáu truy vấn. Kiểm đúng từng người, hai loại tiền, trường hợp chưa mở ví, 65 yêu cầu lịch sử, đối chiếu sổ và trạng thái sau phục hồi. Đã thử hết hạn hàng chờ, hủy, lỗi cả lô, dừng sớm và mã lỗi qua NATS. Số yêu cầu này mô tả tình huống kiểm độ đúng, chưa phải phép đo số phiên đồng thời của cụm.

## K3a, K4 · Sảnh, phòng và người chơi

Trước `b78f9b9`, thư viện có thể hiện lại tin đã bị thu hồi nếu tin gốc đến sau dấu thu hồi. [Kênh trò chuyện chung](../../LOBBY.md#quản-lý-người-chơi-và-trò-chuyện) đăng ký nhận trước khi lấy lịch sử, giữ tối đa 50 tin theo thứ tự mã, theo dõi tối đa 100 mã tính cả dấu thu hồi. Bỏ phản hồi lịch sử và quyền quản lý của kết nối cũ. Xóa kênh khi rời phòng. Chờ phòng phục hồi thành công nếu đã đổi cổng nhưng chưa lấy được trạng thái của phòng. Thử thêm tin trùng, khác kênh, lịch sử lỗi và 160 mã tới liên tiếp.

## K7 · Đo ngắn trên một máy

Dùng [bộ đo ví cục bộ](../../../tools/bench/wallet-local/README.md). Mỗi lượt 30 giây, 5.000 người, 8 làn, tối đa 384 giao dịch đang chờ. Mỗi nhóm 50 giao dịch gồm 35 lượt tức thời, 15 lượt giữ rồi chốt và 65 lệnh ví khi đủ cả nhóm. Tỷ lệ VIN và XU là 80/20. Mỗi lượt dùng một PostgreSQL 18.7 mới, bật `fsync` và `synchronous_commit`, chưa có bản sao. Bộ phát và cơ sở dữ liệu dùng chung máy. Chạy từng lượt riêng, dùng bản Java đã biên dịch trước và bật thống kê thời gian vào ra của PostgreSQL. Có thể lặp lại lịch bằng `tools/bench/wallet-local/bench.sh 2000 10200` trên từng mốc mã.

Mỗi lượt dưới đây có 306.000 giao dịch đến lịch. Cột đúng hạn chỉ đếm giao dịch xong trong 30 giây. Cột sau mốc là phần đã gửi nhưng hoàn tất khi ngừng phát. p99 là ngưỡng độ trễ của 99% mẫu.

| Mốc | Lượt | Đã gửi | Đúng hạn | Sau mốc | Chưa gửi | Đúng hạn/giây | p99 giao dịch (ms) | p99 lệnh (ms) |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| V14 · `687a06c` | 1 | 257.170 | 256.814 | 356 | 48.830 | 8.560,47 | 118,271 | 86,527 |
| V14 | 2 | 252.020 | 251.758 | 262 | 53.980 | 8.391,93 | 119,807 | 87,039 |
| V14 | 3 | 249.046 | 248.673 | 373 | 56.954 | 8.289,10 | 119,807 | 87,039 |
| V15 · `925217c` | 1 | 283.887 | 283.643 | 244 | 22.113 | 9.454,77 | 91,647 | 70,143 |
| V15 | 2 | 280.194 | 279.965 | 229 | 25.806 | 9.332,17 | 97,791 | 74,239 |
| V15 | 3 | 279.878 | 279.690 | 188 | 26.122 | 9.323,00 | 99,327 | 74,239 |

- Trung vị đúng hạn tăng từ 8.391,93 lên 9.332,17 giao dịch/giây. Trung vị p99 giao dịch giảm từ 119,807 xuống 97,791 ms. Trung vị p99 lệnh giảm từ 87,039 xuống 74,239 ms.
- Mỗi bản có 918.000 lượt theo lịch. Lượt chưa gửi giảm từ 159.764 xuống 74.041, giảm 53,66%. Với V15, 843.959 giao dịch đã gửi gồm 843.298 xong đúng hạn và 661 sau mốc, tương ứng tổng cộng 1.097.151 lệnh ví thành công. Cả sáu lượt đều không lỡ lịch do bộ lập lịch, không có phản hồi quá tải từ ví, từ chối nghiệp vụ, gửi lại, biên nhận thiếu hoặc sai, lệch số dư hay tài khoản chưa rõ kết quả.
- Trên V15, thời gian gọi `commit` từ ứng dụng đến khi nhận xác nhận đạt từ 32 ms ở 296/22.581, 288/21.000 và 287/21.297 lô, tổng cộng 871/64.878 lô (1,34%). Tính từ các ngăn 32–63 ms trở lên trong `commitMs`. Mỗi lô có thể chứa nhiều lệnh. Số liệu này chưa tách thời gian chờ cơ sở dữ liệu, thiết bị lưu trữ và lịch chạy tiến trình.
- Đo thêm một lượt mỗi bản ở 2.000 giao dịch/giây. Cả hai gửi đủ 60.000 giao dịch, hoàn thành 78.000 lệnh. V14 hoàn tất 59.972 giao dịch đúng hạn, p99 giao dịch 48,895 ms. V15 hoàn tất 59.982 đúng hạn, 18 sau mốc, p99 giao dịch 46,079 ms và p99 lệnh 35,327 ms.
- Bản thử giữa đợt có trung vị 9.389,47 giao dịch/giây. Sau khi giữ đúng thứ tự báo lỗi khi vừa sai nhà cái vừa trùng mã và tích hợp hàng đợi đọc, đã đo lại từ đầu. Bảng dùng số của bản tích hợp. Bộ đo này chỉ phát giao dịch tiền, không mô phỏng bão yêu cầu đọc.

### Một tài khoản gửi 22.320 lệnh

Chạy riêng `./gradlew --offline :server:services:wallet:boundTest --tests '*WalletBoundTest.sameHotAccountWithDefaultBatching'` trên V15. Dùng PostgreSQL ghi bền, cấu hình ví mặc định gom tối đa 64 lệnh mỗi lô, làm nóng 8 giây rồi mỗi mã gửi đúng một lần ở mức 372 lệnh/giây trong 60 giây. Không chạy bài tải khác cùng lúc.

- Đã gửi và xử lý đủ 22.320 lệnh. Không từ chối. Hoàn tất 22.317 trong lịch, ba lệnh cuối xong trong 10 ms sau khi ngừng phát. Hàng chờ cao nhất quan sát được 18. Có 11.609 lô trong khoảng đo. Số dư và sổ khớp.
- p50 là 7,879 ms, p95 là 11,356 ms, p99 là 17,170 ms, tối đa 71,194 ms.
- [Phép thử quá tải ban đầu](E10-01.md) cố ý giới hạn một làn, một lệnh mỗi lô và phát gấp đôi tốc độ đo được. Kết quả trên đo đường xử lý mặc định ở tốc độ cố định. Cần tiếp tục đọc cả số chưa phát ở bài tải hỗn hợp và số ví báo bận ở bài một tài khoản.

## Kiểm tra bản tích hợp

- Máy chủ dùng JDK 25. Chạy `BZN_DST_SEED=5 BZN_DST_BUG=NONE BZN_P1_RTP=1 ./gradlew --offline --max-workers=3 build :server:services:wallet:drillDist`. Tổng cộng 261 ca trong các bộ kiểm mặc định. Không lỗi, không bỏ qua. Có kiểm công cụ đọc biên nhận bằng psql thật, nâng lược đồ, ngắt kết nối ví, trò chơi, ghế và phòng.
- Phía ứng dụng chạy `pnpm check`, `pnpm typecheck`, `pnpm test`, `pnpm proto:lint`, `pnpm proto:breaking`. Đạt 135 ca TypeScript và không có thay đổi phá vỡ giao thức. Chạy `python3 -B -m unittest discover -s deploy/cell-local` đạt 6 ca.
- Chạy `pnpm --filter @bzn/web-check test:browser` đạt 15/15 ca, mỗi trình duyệt Chromium, Firefox, WebKit đạt năm ca. Kiểm tra nhận trực tiếp, rời và vào lại để lấy tin phòng từ lịch sử, thu hồi, tải lại trang để thấy tin sảnh và xác nhận phòng không còn tin bị gỡ. Cũng đã thử giữ ghế, chốt ván hai người và cập nhật số dư hai loại tiền.
- Chạy `BZN_MEASURE_BALANCES=1 pnpm --filter @bzn/net test:integration` đạt 12 ca, bỏ qua 13 ca cần cấu hình kiểm tải, nhiều cụm hoặc diễn tập phục hồi. Trong bài trò chuyện có 56 phiên qua hai cổng, hai phòng và một sảnh, 52 tin đến từng phiên và 50 mã khác nhau trong lịch sử. Bài số dư riêng chạy 60 lệnh VIN và XU xen kẽ, 95% mẫu cập nhật trên cả hai cổng dưới 200 ms. Không dùng ngưỡng đồng bộ màn hình để đánh giá độ trễ L3 của ví.
- Kiểm thử trình duyệt dùng cùng nhãn tài nguyên tạm với kiểm thử Java. Chạy lần lượt từng bộ. Khi chạy chồng nhau, bước xác nhận dọn dẹp có thể thấy kho tạm của bộ còn lại. Giữ phép kiểm này để phát hiện tài nguyên chưa thu hồi.

## Đợt tối ưu tiếp theo

[Xem vòng thử giới hạn CPU và đối chiếu ví](ENGINE-PERF-LOOP-2026-12-16.md) cùng [ADR-0059](../architecture/decisions/0059-wallet-journal-experiment.md). Đã sửa làn quay rỗng sau khi mất quyền ghi nếu nhận chu kỳ quét bằng 0. Ba lượt 30 giây đạt ngưỡng ở bản thử ghi theo lô chưa thay đổi trạng thái nghiệm thu của V15.

[Đợt kiểm chứng ví và trải nghiệm người chơi](WALLET-MIXED-2026-12-16.md) đã bổ sung ghi nhật ký tùy chọn, thu chi nội bộ và bài đo qua hai cổng. Kết quả đo kèm kiểm sổ và phát lại nằm riêng để tránh trộn với tải ví đơn lẻ.

[Vòng đo nhiều phòng](ENGINE-MULTIROOM-2026-12-16.md) dùng hai cổng, tối đa hai nút phòng, ví và chat cùng lúc. [ADR-0061](../architecture/decisions/0061-multi-room-ingress.md) ghi cách giảm số lần truy vấn và tách riêng kết nối gia hạn quyền giữ phòng.

## Điều kiện còn mở

L3 cần đo sàng lọc 30 phút rồi 2 giờ trên ba máy dữ liệu độc lập có ít nhất một bản sao xác nhận đồng bộ. Từng cửa sổ 5 phút và toàn lượt cần đạt từ 10.000 giao dịch hoàn tất mỗi giây, cả hai p99 dưới 20 ms và không bỏ lượt. Tiếp tục tách thời gian chờ ghi bền, chờ làn và xử lý giao dịch trên máy phát riêng. Đo lại kết nối đồng loạt với nhiều cổng và diễn tập K6 trên hai cụm độc lập. Chưa nghiệm thu L1 với 200.000 phiên, L2 với phòng 50.000 người và ba ván giữ tiền thật trong ví thử, L4 hay các tình huống phục hồi F1–F3 trong [kế hoạch 1.0](../architecture/ENGINE-1.0-PLAN.md).
