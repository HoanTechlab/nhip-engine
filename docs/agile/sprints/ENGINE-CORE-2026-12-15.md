# Biên bản hoàn thiện lõi

[Kế hoạch và điều kiện nghiệm thu](../architecture/ENGINE-CORE-2026-12-15.md). Các mốc bên dưới ghi kết quả cục bộ. Chưa cấp chứng nhận tải hoặc vận hành thật.

## Trạng thái mới nhất

Trên bản `1b16674`, đã kiểm sảnh, tìm và giữ ghế, chơi lại sau mất kết nối, kiểm duyệt chat theo kênh, thu hồi quyền chơi, dừng và mở lại phòng, ký quỹ, quyết toán và tra lịch sử cá nhân. Kênh chat hoặc hàng ghế chờ khóa không làm kẹt yêu cầu độc lập đã thử. Phòng thủ công trả sạch nhận vé ván kế tiếp sau khi mở lại. Ví kiểm đúng người khi chốt, hủy và xử lý lại khoản giữ cũ. Xem [hướng dẫn vận hành](../../LOBBY.md) và [điều kiện nâng ví V13](../architecture/decisions/0052-hold-owner.md).

**Chưa đạt mục tiêu tải.** Với lịch 10.200 giao dịch mỗi giây, trung vị ba lượt ngắn trên một máy tăng từ 7.392 lên 8.586 giao dịch mỗi giây trong lịch. Bộ phát bỏ 140.628 trên 918.000 lượt do hết chỗ chờ. Ví hoàn tất đủ 777.372 giao dịch đã gửi, không từ chối và không lệch sổ. Trung vị p99 giao dịch 114,687 ms vẫn vượt ngưỡng 20 ms. [Số liệu sáu lượt so sánh](#so-sanh-v13) tách phần hoàn tất sau thời hạn.

## Điểm xuất phát

Ở `1715681`, mô phỏng xác nhận giữ tiền ngay sau từng yêu cầu cho thấy vé 10.001 bị giới hạn dù không còn lệnh chờ. Bộ đo `CellDrill` chỉ lập lịch tối đa 1.200.000 lượt. Với 612.000 lượt giả lập và 6.000 lượt bỏ, bộ chấm cũ vẫn cho qua ở 10.100 giao dịch mỗi giây. Đây là ba trường hợp cần kiểm lại sau sửa.

## K1 · Bộ đo và chấm ví

Nền `840122a`. Kiểm chương trình bằng `python3 -B -m unittest discover -s deploy/cell-local` và hai lớp Java `DrillWindowsTest`, `FixedRateLoadTest`. Đã kiểm bỏ lượt, lỡ lịch, ngưỡng 20 ms, cửa sổ thiếu, một cửa sổ xấu, biên 300 giây và đọc biên nhận sang lô 20.001.

Mô phỏng đồng hồ với 96 MiB bộ nhớ Java cho phần lập lịch và thống kê, 73.440.000 lượt trong 24 cửa sổ, 40 lượt hoàn tất muộn được tính vào độ trễ nhưng không tăng thông lượng. Phép này không chạy cơ sở dữ liệu. Với PostgreSQL 18.7 cục bộ bật ghi bền, 2.000 người thử, bốn làn, 600 giao dịch mỗi giây trong 12 giây, đủ 7.200 mã, 9.349 lệnh, 7.196 giao dịch trong lịch, 4 sau lịch. Không có mã thiếu, lỡ lịch, từ chối hay lệch sổ. p99 lệnh 18,362 ms. Phân vị trên 20 ms đã được tăng độ phân giải sau lượt ngắn. Đây là kiểm chức năng bộ đo.

Dùng `BZN_T55_GATE=screen` với 1.800 giây hoặc `BZN_T55_GATE=full` với 7.200 giây, `BZN_T55_RATE=10200`, đặt một giá trị `BZN_T55_CLIENTS` và số giây qua `BZN_T55_SECONDS`. Dùng ảnh đo và công cụ cùng mã. Kiểm tài nguyên trước khi dùng lệnh T-S5-5 của cụm đo chuyên biệt. Chưa chạy Q1 dài hoặc xác nhận mục tiêu công suất. Không đưa kết quả ngắn vào biên bản nghiệm thu L3.

## K3a · Phân quyền trò chuyện theo kênh

Nền `d87389c`. Đạt kiểm tra PostgreSQL và NATS với LobbyRoutesTest, thư viện qua hai cổng ở lobby.it.ts, kiểm kiểu và hai ca Chromium ở room-wallet.spec.ts. Có thử từ chối sai quyền, sai kênh, lọc cụm từ cấm, tắt và mở tiếng, thu hồi, rời phòng, không lẫn tin, hiển thị văn bản có thẻ như chữ thường và không đổi sổ vì chat. Tài khoản 21 có quyền quản lý ở bộ thử RoundFixture. Cần đo riêng chi phí phát rộng ở tải thật.

## K2 · Ghi nhật ký theo lô và giới hạn độc lập theo ván

Nền `35342cb`. Đạt kiểm thử cụm, lưu nhật ký và môi trường chạy. RoomCapacityTest mô phỏng 50.000 tài khoản và 100.000 vé cùng ván, từ chối vé 100.001, trả kết quả cũ cho mã lặp, đổi chủ và phát lại. Kiểm riêng mất phản hồi trước và sau khi ghi, từ chối 64 lệnh và mốc khóa. JournalSchemaTest kiểm thứ tự, quyền, bảo trì khi ghi lô trên PostgreSQL. Mô phỏng với ví trả lời ngay chưa đo công suất L2, thời gian phục hồi thực hoặc bộ nhớ trên máy chuẩn.

## K3 · Tìm và giữ ghế đúng điều kiện

Nền `d747218`. Đạt LobbyRoutesTest, RoomCatalogTest, kiểm kiểu, lobby.it.ts với hai cổng và ca hai người của room-wallet.spec.ts trên Chromium. Hai người cùng tranh chỗ cuối được xếp sang hai phòng. Kiểm hết ghế, thay điều kiện, hết hạn, lấy lại chỗ sau mở danh mục trên thiết bị khác, thử đọc ghế trước khi vào và số dư chưa giảm trước khi xác nhận.

## K4 · Kiểm quyền chơi và ngừng nhận tại phòng

Nền `08e7c22`. Đạt LobbyRoutesTest và GatewayIntegrationTest. Có kiểm chặn, mở, thu hồi, mã cũ, người khác, ghế và chat, không đóng khi còn chủ, đóng và mở khi đã dừng, số thao tác lưu vết. Chưa kiểm tải khi thu hồi hàng loạt. Các hàm vận hành dành cho công cụ nội bộ, không có giao diện quản trị công khai.

## K5 · Tra sổ cá nhân và phê duyệt hoàn giao dịch thử

Nền `d93070d`. WalletTransfersTest và TableEscrowTest đạt với PostgreSQL. Kiểm hai danh tính riêng, không tự duyệt, sai quyền, hạn mức ngày, không hoàn hai lần, hai lệnh tranh số dư, chủ cũ, khôi phục, kiểm sổ và tài khoản trung chuyển. Người ngoài tra mã gốc không thấy bút toán. Kiểm tra hai cổng, Chromium hiển thị và tìm bút toán đã ghi. Chưa có quyền phát hành tiền hay cấu hình hạn mức thật.

## K6 · Tách xử lý bàn khi chờ ví

Nền `65d2610`. TableJobsTest giữ một việc treo trong hai suất trong khi 256 việc của bàn khác hoàn tất, kiểm không nhận trùng, đủ tải và dừng. Đây là mô phỏng tại bộ lập lịch. Chưa thực hiện diễn tập nhiều máy với ví thật bị chậm.

Chạy riêng `boundTest --tests '*sameHotAccountWithDefaultBatching*'` trên ví mặc định, PostgreSQL ghi bền cục bộ. Một tài khoản, 372 lệnh mỗi giây trong 60 giây. Hoàn tất 22.320 trong 22.320 mã mới, không từ chối, 22.316 trong phút đo, 4 lệnh cuối trong 8 ms sau ngừng gửi. Hàng chờ quan sát tối đa 18, 11.595 lô. p50 7,869 ms, p95 11,384 ms, p99 16,793 ms, tối đa 60,802 ms. Đạt kiểm số dư và bất biến sổ. Mức cũ 10.674 lệnh bị từ chối là trên tổng 22.320 mã ở bài ép quá tải T-BOUND tắt gom lệnh. Đối chứng hiện tại là T-NORMAL, không suy ra năng lực cực đại hay xác nhận L3.

## Đối chiếu tích hợp và gói thử

Kiểm tra bản tích hợp nền 94e2341. Bộ kiểm Java bật cả phép thử mô phỏng hoàn trả và phát lại hạt giống 5. Kết quả 236 ca, không bỏ qua, không lỗi. Kiểm kiểu và quy tắc dự án cho ứng dụng đã đạt. Có 133 kiểm thử đơn vị phía ứng dụng và hai kiểm thử công cụ chấm tải. Kiểm giao thức so với cả nhánh tích hợp và bản 1715681 đã đạt.

Trong bộ kết nối hai cổng, 11 ca đã đạt, gồm đo cập nhật số dư. Có 13 ca yêu cầu cấu hình cụm riêng hoặc kịch bản tải chưa chạy. Tách các ca này khỏi số đạt. Kết quả cục bộ không thay thế nghiệm thu trên máy đích.

Bổ sung một ca tích hợp với 56 phiên WebSocket, hai cổng thật và hai phòng. Phát 52 tin sảnh, đủ 2.912 lượt nhận trong 804 ms đo từ khi gửi tới lúc mọi phiên nhận đủ. Lịch sử giữ đúng 50 tin rồi còn 49 sau thu hồi. Có một người rời, một người chuyển phòng, hai tin phòng tới đúng 55 phiên còn tham gia. Kiểm trực tiếp khung sự kiện, không thấy lẫn phòng, lặp mã hay tạo lệnh ví. Số này mô tả một lượt thử ngắn, không phải công suất liên tục của sảnh.

Có 15 ca đạt trên Chromium, Firefox và WebKit. Thử rớt kết nối, vào lại, số dư hai loại tiền, tìm ghế, hai người chơi kín, tra sổ, ký tự HTML trong tin chat và thu hồi tin. Gói `BitZero-Dot-r2-linux-x64.zip` có `DOT.md` trùng với bản rời. Đã giải nén, kiểm băm và chạy `--check`, `--self-test`, mở phiên độc lập trên cổng tự cấp nội bộ, kiểm đường sức khỏe và chạy `tools/dot/probe.mjs` trên Chromium. Hai tài khoản từ 1.000 VIN, cuối ván lần lượt 1.009 và 990 VIN, phí 1 VIN. Không còn khoản chờ, ký quỹ hoặc sai lệch. Đã dừng phiên thử. Chưa triển khai lên Dot hoặc máy chủ vận hành.

## Đo ngắn ví hỗn hợp trên máy cục bộ

Mỗi lượt dùng một PostgreSQL 18.7 mới với fsync và xác nhận ghi bền được bật. Có 5.000 tài khoản, hai loại tiền, tám phần mười lượt dùng VIN, 70% tức thời và 30% giữ rồi chốt theo bộ sinh. Gửi 2.000 giao dịch nghiệp vụ mỗi giây trong 30 giây, tối đa 384 giao dịch dở. Đo đường ghi qua dịch vụ ví, chưa tính phát thông báo tới máy khách.

| Số làn ghi | Xong trong 30 giây | Xong sau mốc | Từ chối | p99 giao dịch | p99 lệnh ví |
| --- | ---: | ---: | ---: | ---: | ---: |
| 4 | 59.970 | 30 | 0 | 75,775 ms | 60,415 ms |
| 8 | 59.981 | 19 | 0 | 62,207 ms | 49,151 ms |
| 16 | 59.984 | 16 | 0 | 103,423 ms | 83,967 ms |
| 16 có lấy mẫu | 59.983 | 17 | 0 | 114,175 ms | 91,647 ms |

Mỗi lượt hoàn tất đủ 60.000 giao dịch, 78.060 lệnh ví. Không bỏ lượt, lỡ lịch, thử lại, mất mã, lệch trạng thái, lệch số dư hay vi phạm sổ. Không lượt nào đạt p99 dưới 20 ms cho cả giao dịch lẫn lệnh. Mỗi cấu hình chỉ chạy một lần cho từng chế độ lấy mẫu, giữ nguyên cấu hình mặc định.

Lượt chẩn đoán 16 làn lấy mẫu khoảng một phần mười lệnh. Trong 7.841 mẫu, p99 ở hàng chờ là 40,894 ms, xử lý trong giao dịch 50,331 ms, chờ ghi bền 11,010 ms và kiểm khóa 2,818 ms. Các phân vị rời không cộng được thành phân vị toàn tuyến. Lượt này có chi phí đo riêng. Cần đo lại nhiều lượt, tách giai đoạn khởi động, số lần trao đổi với cơ sở dữ liệu trong mỗi lô, độ trễ ghi bền và thời gian chờ trên mỗi làn.

## Đánh giá ở mốc r2

Chấp nhận bản thử chức năng r2, giữ trạng thái chưa nghiệm thu K6 trên hai cụm và K7. Chưa xác nhận 200.000 phiên mỗi cụm, 50.000 người cùng chơi một phòng, 10.000 giao dịch mỗi giây trong hai giờ có bản sao ghi bền hay thời gian phục hồi khi mất vùng. Chưa mở cổng công cộng, đổi quyền ghi, cấp máy mới hoặc dùng tiền thật.

Trước vòng sau, chuẩn bị máy đo, máy ghi và bản sao độc lập. Chốt dung lượng lưu trữ và địa chỉ kiểm tra, đo riêng L1, sàng lọc L3 trong 30 phút trước phép hai giờ. Chỉ nâng tải L2 khi đủ năng lực ví. Kiểm nhóm bàn có một ví chậm khi đổi chủ. Sau đó mới tổng hợp L4 và F1–F3. Mọi lượt có mất mã, sai sổ hoặc lộ thông tin riêng đều dừng nghiệm thu.

Khi triển khai thử bằng mã nguồn, áp các phiên bản mới V16–V19 của nhật ký và V11 của ví trước khi bật máy chủ mới. Tách quyền chủ dữ liệu, dịch vụ và người vận hành. Các quyết định 0040–0046 ghi cách kiểm tra, cấp quyền và quay lui. Gói Dot tự tạo dữ liệu mới.

## K5, K7 · Tra hũ theo tài khoản và mức chơi

Chạy riêng 3 cặp V11 và V12 trên PostgreSQL 18.7 mới mỗi lượt, bật ghi bền, 8 làn, 5.000 người, trần 384 giao dịch dở, phát 2.000 giao dịch/giây trong 30 giây. Tải trộn có 41.940 lượt tức thời và 18.060 lượt giữ rồi chốt. Mỗi lượt hoàn tất 60.000 giao dịch, 78.060 lệnh. Không từ chối, thử lại, bỏ lịch, mất xác nhận hoặc lệch sổ. Không tính phần xả cuối vào công suất.

| Cặp và thứ tự chạy | Hoàn tất trong 30 giây V11 / V12 | p99 giao dịch V11 / V12 (ms) | p99 lệnh V11 / V12 (ms) |
| --- | --- | --- | --- |
| 1 · V11 trước | 59.980 / 59.978 | 70,143 / 47,615 | 51,967 / 36,095 |
| 2 · V12 trước | 59.982 / 59.980 | 79,871 / 49,407 | 63,231 / 40,959 |
| 3 · V11 trước | 59.980 / 59.979 | 94,719 / 57,087 | 73,215 / 48,127 |

Trung vị của ba giá trị p99 giảm 38,1% với giao dịch và 35,2% với lệnh. Hai lượt đo riêng có bật thống kê hàm cho thấy tổng thời gian tra hũ giảm từ 29,615 xuống 3,213 giây cho 41.940 lần gọi. Số này cộng dồn trên các kết nối. Bản mới vượt qua phép so 864 tổ hợp gồm sai loại tiền, sai tài khoản, sai gợi ý và hũ riêng.

**Chưa đạt L3.** Cả ba lượt V12 vẫn cao hơn 20 ms ở tải thấp hơn mức chuẩn. Cần giảm thời gian chờ ghi bền và đo lại trước khi sàng lọc trên cụm Q1. Không triển khai lên Dot trong đợt này.

## K6 · Cách ly chờ ký quỹ và tiến trình chuyển tiền

- `EscrowIsolationTest` giữ khóa hàng của bàn rồi giữ khóa tài khoản. Xác nhận qua PostgreSQL có bên đang chờ trong lúc bàn khác nhận ghế, đổi chủ ví, chặn chủ cũ, thử lại quyết toán và trả tiền. Bốn người còn lần lượt 100, 109, 90 và 100 đơn vị, phí 1. Không còn tiền ghế hay tiền trung chuyển.
- `WalletTransfersTest` tạo 64 lệnh trừ bị giữ ở một phân vùng. Lệnh thứ 65 của phân vùng khác hoàn tất khi khóa vẫn còn. Thả khóa, 64 lệnh đầu hoàn thành, đối chiếu sổ thành công.
- `ManyTablesTest` chạy 40 bàn qua dịch vụ phòng, định tuyến NATS và hai PostgreSQL tách riêng trên cùng máy. Tạo trước các ghế giữ, gọi hàm vào bàn, đổi chủ ví và khởi động lại bộ xử lý bàn giữa ván. Kết quả 80 người, 40 ván, 160 lượt chuyển, 40 đơn vị phí. Cả 80 ghế được trả, 40 người còn 109 và 40 người còn 90 đơn vị. Không lệch sổ hoặc tồn trung chuyển. Một lượt kiểm cục bộ mất 1.566 ms đến khi đủ ghế và 1.356 ms từ lúc đó tới khi trả xong. Thời gian bao gồm khởi động dịch vụ trong bài thử, không đại diện cho độ trễ một lệnh.
- Chưa kiểm trên hai cụm tách máy, chưa phải nghiệm thu tải L2 hoặc L3. Bài này không phát sinh 80 kết nối trình duyệt.

## K4 · Dừng, trả quyền và mở lại phòng an toàn

Kiểm tra trên PostgreSQL với bộ điều phối thật. Phòng sạch được trả, không rơi vào danh sách nhận lại, chặn cả hai dạng lệnh nhận chủ và ghi bằng thế hệ đã trả. OPEN cấp lại với thế hệ cao hơn. Phòng còn khoản giữ bị chặn đóng. Mốc bàn giao cũ chưa đủ điều kiện đóng, vẫn cho nhận tiếp để hoàn tất công việc.

Giữ khóa thao tác trước khi thu hồi phiên rồi phát sinh mốc cấp trong thời gian chờ. Sau khi thu hồi, mốc này không được chơi. Kiểm riêng 1.000 tài khoản bằng một câu lệnh PostgreSQL, đủ 1.000 dòng kiểm toán, mốc cũ bị chặn, mốc mới hợp lệ. Một lượt mất 38 ms trong kho thử. Đây là kiểm tra quy tắc ở cơ sở dữ liệu, chưa phải 1.000 thiết bị thực kết nối.

Thao tác vận hành và quyền kiểm duyệt được mô tả trong [hướng dẫn sảnh](../../LOBBY.md).

Đã chạy lại 40 bàn với lệnh ngừng nhận giữa ván trên một bàn. Dù đã trả quyền chủ, CLOSE vẫn bị từ chối khi còn hai ghế ký quỹ. Chỉ sau khi chốt xong và hoàn trả đầy đủ mới đóng được. Bộ kiểm thử sau V20 đạt 243 bài Java, 133 bài TypeScript, 2 bài Python, kiểm kiểu và kiểm tương thích giao thức.

## K5 · Dùng chỉ mục người chơi khi phân trang sổ ví

Trong kho thử với 20.000 người có số dư đầu và thêm một tài khoản loại tiền thứ hai, kế hoạch truy vấn chung trước khi sửa lọc bỏ 40.001 bút toán để trả một giao dịch. Truy vấn mới dùng chỉ mục theo tài khoản và lọc bỏ 0 dòng. Sau 62 lượt chơi, đọc ba trang được đủ 63 giao dịch gồm khoản đầu, không trùng. Mã của người chơi khác, loại tiền khác hoặc đúng cận trên đều không trả giao dịch đó. Đối chiếu số dư và sổ đạt.

## K1, K7 · Đối chiếu cơ cấu tải ví trong từng cửa sổ

Báo cáo mô phỏng chỉ có một lệnh mỗi giao dịch từng lọt qua bộ chấm, nay bị loại. Đã kiểm sáu cửa sổ cho 30 phút và 24 cửa sổ cho hai giờ trên dữ liệu mô phỏng, gồm trường hợp sai cơ cấu, thiếu số đếm và ghi nhận quá số giao dịch tới hạn. Chưa chạy hai lượt nghiệm thu trên hạ tầng Q1.

### Tải ví qua dịch vụ, cơ cấu cố định

Chạy [bộ đo một máy](../../../tools/bench/wallet-local/README.md) tuần tự trên PostgreSQL 18.7 riêng từng lượt. Mỗi lịch kéo dài 30 giây, 5.000 người, 8 làn. Ghi bền được bật. Không có bản sao đồng bộ. Cột giới hạn là số giao dịch đồng thời tối đa ở bộ phát. Hai cột p99 tính bằng ms trên mẫu đã xử lý, bao gồm phần xử lý sau mốc kết thúc.

| Lịch mỗi giây | Giới hạn | Đến lịch | Chưa gửi vì đầy | Xong trong 30 giây | Xong sau mốc | Giao dịch xong mỗi giây | Lệnh ví thành công | p99 giao dịch | p99 lệnh |
| ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| 2.000 | 384 | 60.000 | 0 | 59.977 | 23 | 1.999,23 | 78.000 | 49,919 | 38,399 |
| 4.000 | 384 | 120.000 | 310 | 119.645 | 45 | 3.988,17 | 155.598 | 84,479 | 67,583 |
| 10.200 | 384 | 306.000 | 81.528 | 224.104 | 368 | 7.470,13 | 291.834 | 140,287 | 97,279 |
| 4.000 | 768 | 120.000 | 113 | 119.842 | 45 | 3.994,73 | 155.854 | 127,999 | 103,935 |

Cả bốn lượt không lỡ lịch vì hết giờ phát, không gặp phản hồi quá tải từ ví, từ chối sau khi gửi, thử lại, lỗi, mất xác nhận, lệch số dư hoặc vi phạm sổ. Ở mức 2.000, nhóm tức thời gồm 33.600 VIN và 8.400 XU, nhóm giữ rồi chốt gồm 14.400 VIN và 3.600 XU. Các số này đếm giao dịch theo loại tiền. Tổng đúng 60.000 giao dịch và 78.000 lệnh. Tải mới khác lịch ngẫu nhiên của ba cặp so sánh V11 và V12.

**Chưa đạt L3.** Lượt 10.200 thiếu 26,64% số giao dịch ngay từ bộ phát. Nếu chỉ đếm lệnh đã tới ví sẽ bỏ sót vấn đề này. Ở mức 4.000, tăng giới hạn chờ lên 768 vẫn bỏ lượt, p99 quan sát được tăng. Mỗi điểm chỉ có một lượt, không thay cấu hình mặc định từ số liệu này. Cần đo chi phí từng lô ghi và thời gian chờ ghi bền trên máy riêng trước khi nghiệm thu. Lượt 10.200 tạo khoảng 260 MB dữ liệu và bộ đếm nhật ký ghi trước của kho tạm đạt khoảng 490 MB tính cả khởi tạo. Không dùng con số 30 giây để cấp dung lượng cho hai giờ.

## Kiểm tra mốc trước khi nâng ví V13

| Phạm vi | Kết quả |
| --- | --- |
| Máy chủ | `./gradlew build` và dựng bộ đo ví đạt. Tổng cộng 245 bài Java đạt, có dùng bộ nhớ đệm của Gradle |
| Ứng dụng | `pnpm check`, `pnpm typecheck`, `pnpm test`, `pnpm proto:lint`, `pnpm proto:breaking` đạt. 133 bài TypeScript đạt |
| Nghiệm thu số liệu | 4 bài Python đạt. Kiểm cú pháp hai tập lệnh đo tải và chạy lại 4 lượt ngắn trên dữ liệu thử |
| Kết nối | 12 bài tích hợp đạt, gồm kiểm tra 56 phiên qua hai cổng, tin sảnh và phòng, cập nhật số dư tới hai ứng dụng. 13 bài chưa chạy do cần môi trường nhiều cụm, kích hoạt tải riêng hoặc diễn tập sự cố |
| Trình duyệt | 15 bài đạt trên Chromium, Firefox và WebKit. Mỗi trình duyệt qua cả 5 bài |

Trong lượt kiểm cuối, 40 bàn đủ 80 ghế sau 1.587 ms. Đổi chủ ví, chốt ván và trả ghế mất thêm 1.369 ms. Bản này chỉ dùng dữ liệu thử. Không triển khai lên Dot hay thay đổi cụm dịch vụ đang dùng.

Ưu tiên tiếp theo là đo tách chi phí lô và ghi bền, cải thiện p99 rồi sàng lọc L3 trên hạ tầng được phép. Giữ K6 ở mức đã kiểm một máy và K7 chưa đạt. Chưa nghiệm thu 200.000 phiên mỗi cụm, 50.000 người cùng một phòng, lịch ví chuẩn 30 phút và hai giờ, tải trộn đủ sáu kiểu, hoặc phục hồi sự cố trên các máy độc lập.

## K5 · Ràng buộc khoản giữ với đúng người chơi

Kiểm thử trước sửa tái hiện lệnh chốt với sai người vẫn ghi thành công. Sau sửa kiểm cả hai người cùng phân vùng và khác phân vùng, mã hủy tới trước và sau khoản giữ, thử lại chốt đã ghi, dấu hủy cũ và mã tiền vượt phạm vi. Nhóm ví đạt 76 bài trên PostgreSQL 18.7. Số dư của khoản đang giữ chỉ đổi khi đúng người chốt. Tiền đầu 1.000, giữ 300, trả 100, còn 800 và không giữ thêm. Không dùng dữ liệu thật.

<a id="so-sanh-v13"></a>

## K5, K7 · Gửi chung lệnh ví khi đã có lô lớn

So sánh A (`2893796`, đã kiểm người chơi với V13) và B (V13, ghép tối đa ba truy vấn khi lô có ít nhất tám lệnh). Chạy [bộ đo cục bộ](../../../tools/bench/wallet-local/README.md) theo thứ tự A1, B1, B2, A2, A3, B3. Mỗi lượt một PostgreSQL 18.7 mới, bật ghi bền, 5.000 người, 8 làn, tối đa 384 giao dịch chờ, lịch cân bằng 10.200 giao dịch mỗi giây trong 30 giây. Mỗi lượt đến lịch 306.000 giao dịch. p99 tính bằng ms trên phần đã gửi.

| Lượt | Chưa gửi do đầy | Đã gửi và xong | Xong trong lịch | Xong mỗi giây trong lịch | p99 giao dịch | p99 lệnh |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| A1 | 78.164 | 227.836 | 227.477 | 7.582,57 | 136,191 | 95,743 |
| B1 | 44.138 | 261.862 | 261.522 | 8.717,40 | 112,639 | 79,871 |
| B2 | 48.124 | 257.876 | 257.569 | 8.585,63 | 121,343 | 88,063 |
| A2 | 83.889 | 222.111 | 221.747 | 7.391,57 | 136,191 | 95,231 |
| A3 | 89.345 | 216.655 | 216.350 | 7.211,67 | 138,239 | 95,231 |
| B3 | 48.366 | 257.634 | 257.315 | 8.577,17 | 114,687 | 81,919 |

Trung vị tăng 16,2%. Số lượt bộ phát bỏ giảm từ 251.398 xuống 140.628 trên 918.000 lượt mỗi bản. B hoàn tất 776.406 giao dịch trong lịch và 966 sau mốc, tổng 1.010.620 lệnh. Không có lượt lỡ lịch vì hết giờ phát, phản hồi quá tải, từ chối sau khi gửi, thử lại, lỗi, mất xác nhận, sai trạng thái, lệch số dư hoặc vi phạm sổ. Bài lỗi riêng ép hỏng SQL ở giữa nhóm và kiểm 15 biến động đúng thứ tự sau hoàn tác, thử lại và gửi trùng.

Một cặp đối chứng tải nhẹ B, A ở mức 2.000 mỗi giây, cùng điều kiện, đều xử lý đủ 60.000 giao dịch và 78.000 lệnh, không bỏ lượt hoặc sai sổ. p99 giao dịch lần lượt 46,847 và 56,831 ms. p99 lệnh 34,559 và 45,055 ms. Chỉ có một cặp ở tải nhẹ. **Chưa đạt L3** vì còn bỏ lượt ở tải cao và p99 vượt 20 ms. Chưa đo dài trên cụm Q1.

## K3, K3a, K6 · Tách hàng chờ chat, ghế và danh sách phòng

Bản cũ hết thời gian chờ khi gửi tin phòng trong lúc giữ khóa chat sảnh. Đã kiểm với PostgreSQL và NATS sau khi tách hàng. Chat phòng, xem sảnh và giữ ghế trả lời trong khi chat sảnh còn bị chặn. Lịch sử sảnh đọc sau tin vừa gửi. Khi giữ khóa quá lâu, lệnh đang chạy và lệnh quá tuổi trong hàng đều báo không sẵn sàng và không ghi tin muộn. Giữ khóa ghế phòng 3 vẫn đặt được ghế phòng 4. Kiểm thêm giới hạn từng kênh, toàn nhóm, thứ tự luân phiên và dừng nhận việc.

## K4 · Mở ván thủ công sau khi trả phòng sạch

Trước sửa, sau DRAIN, CLOSE, OPEN, chủ đã báo phục vụ nhưng vé ván 2 nhận `MOVED`. Sau sửa, thử trên PostgreSQL với ảnh chụp, gửi hai lần cùng mã, nhận đúng một lần mở ván, một ý định và một xác nhận giữ tiền. Thử lại không có ảnh chụp, thay thêm chủ trước khi mở, đối chứng bằng bàn giao thông thường. Chỉ phòng từng trả sạch mở đúng một lần. Đã kiểm phòng còn tiền không được đóng.

## K5 · Chuyển dữ liệu từ V12 sang V13

`WalletUpgradeTest` tạo kho PostgreSQL ở V12, nạp thử 1.000, giữ 300 và hủy trước một mã khác. Chạy nâng cấp hai lần bằng cùng đường khởi động ví. Hai chữ ký cũ không còn gọi được. Người khác cùng phân vùng không hủy được khoản giữ. Gửi lại hai mã cũ không trừ thêm tiền. Chốt trả 100, lặp lại vẫn chỉ còn 800 khả dụng, 0 giữ, đối soát sổ đạt. Khi triển khai vẫn cần dừng nhận, xả lệnh và dừng hết máy ví cũ trước V13 theo [quy trình nâng cấp](../architecture/decisions/0052-hold-owner.md).

## Kiểm tra tích hợp sau V13

Bản máy chủ và ứng dụng `1b16674`, bộ chấm tải `896e5d5`. Chỉ dùng dữ liệu thử và các dịch vụ cục bộ tạm thời. Không triển khai Dot hoặc thay cụm đang chạy.

- `./gradlew build :server:services:wallet:drillDist` đạt với JDK 25. Báo cáo kết quả có 252 bài Java, gồm 78 bài của mô-đun ví. Không lỗi hoặc bỏ qua. Dùng bộ nhớ đệm của Gradle. Trước khi thêm bài nâng từ V12, lượt đầy đủ có 251 bài, sau đó chạy lại mô-đun ví với bài mới.
- `pnpm check`, `pnpm typecheck`, `pnpm test`, `pnpm proto:lint` và `pnpm proto:breaking` đạt. Có 133 bài TypeScript và 6 bài Python kiểm bộ chấm tải.
- Chạy `BZN_MEASURE_BALANCES=1 pnpm --filter @bzn/net test:integration`. Đạt 12 bài, có 56 phiên qua hai cổng, hai phòng, lịch sử 50 tin, rời phòng và cập nhật số dư cùng tài khoản. Bỏ qua 13 bài cần môi trường nhiều cụm, tải chuyên biệt hoặc diễn tập phục hồi.
- Chạy `pnpm --filter @bzn/web-check test:browser`. Đạt 15 bài, mỗi trình duyệt Chromium, Firefox và WebKit đạt 5 bài, gồm mất kết nối, chat, giữ tiền và chốt một ván hai người.
- Bài 40 bàn trên một máy có đủ 80 ghế sau 1.489 ms. Đổi chủ ví, chốt và trả đủ tiền ghế mất thêm 1.362 ms. Chưa diễn tập K6 trên hai cụm độc lập.

### Chạy lại trường hợp 22.320 lệnh một tài khoản

Dùng cấu hình mặc định của dịch vụ ví trong bài `WalletBoundTest.sameHotAccountWithDefaultBatching`. Mỗi mã gửi một lần ở mức 372 lệnh mỗi giây trong 60 giây, PostgreSQL bật ghi bền. Bài riêng này xử lý đủ 22.320 mã, không từ chối. Có 22.318 lệnh xong trong lịch và hai lệnh cuối xong trong 6 ms sau khi ngừng phát. Đỉnh hàng chờ quan sát được 25, p50 là 7,939 ms, p95 là 11,952 ms, p99 là 18,203 ms. Số dư và sổ khớp.

[Bài quá tải ban đầu](E10-01.md) cố ý dùng một làn và mỗi lô một lệnh. Đối chứng trên dùng gom lệnh mặc định. Kết quả này không thay cho lịch 10.200 giao dịch mỗi giây nhiều tài khoản và hai loại tiền.

### Tác động của số làn ví

Mỗi mức một lần trong 30 giây với 5.000 người, trần 384 giao dịch dở, cơ cấu cân bằng và PostgreSQL 18.7 ghi bền. Thử bằng bộ đo cùng mã trên một máy. Tách số lượt bộ phát bỏ vì đầy và lỡ lịch vì hết giờ. Hai cột p99 dùng ms.

| Lịch mỗi giây | Làn | Gửi và xong | Xong sau lịch | Chưa gửi vì đầy | Lỡ lịch | Xong mỗi giây trong lịch | p99 giao dịch | p99 lệnh |
| ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| 10.200 | 4 | 225.092 | 374 | 80.908 | 0 | 7.490,60 | 123,903 | 89,087 |
| 10.200 | 16 | 254.802 | 333 | 51.192 | 6 | 8.482,30 | 124,927 | 90,111 |
| 4.000 | 8 | 119.881 | 91 | 119 | 0 | 3.993,00 | 74,751 | 58,879 |

Cả ba lượt không có phản hồi quá tải của ví, từ chối nghiệp vụ, thử lại, mất biên nhận, sai trạng thái, lệch sổ hay tài khoản chưa rõ kết quả. Tăng lên 16 làn chưa cải thiện so với ba lượt 8 làn ở cùng lịch 10.200. Giữ nguyên cấu hình, chưa đủ mẫu để kết luận số làn tối ưu.

### K1 · Kiểm chứng số liệu của cả lượt ngắn

Trước sửa, bộ chấm có thể trả về thành công khi thiếu biên nhận hoặc thừa giao dịch đúng hạn ở chế độ đo ngắn. Đã bổ sung kiểm số đếm, từng cửa sổ, số lệnh theo loại giao dịch, số biên nhận và phần xả cuối. Chấm lại 15 báo cáo cục bộ của đợt này, kể cả các lượt thăm dò, đều khớp các số đếm. Việc khớp sổ không cấp chứng nhận năng lực.

Thử đường xuất báo cáo với 128 người, 2 làn và cố ý giới hạn một lượt chờ, 400 giao dịch mỗi giây trong 3 giây. Trong 1.200 lượt có 790 chưa gửi, 410 đã gửi và có biên nhận, gồm 409 đúng hạn và 1 sau mốc. Không bị ví từ chối hay báo quá tải. Tổng 605 lệnh thành công. Dùng phép này để kiểm cách đọc kết quả, không đánh giá năng lực ví.

### Việc còn mở

Giữ K7 ở trạng thái chưa đạt. Tách máy phát và máy dữ liệu, đo chờ ghi bền, hàng chờ và thời gian lô. Chạy lại K6 trên hai cụm độc lập. L3 cần kiểm 30 phút rồi hai giờ trên ba máy dữ liệu với ít nhất một bản sao xác nhận đồng bộ. Chỉ nghiệm thu khi từng cửa sổ 5 phút đáp ứng đủ điều kiện, bao gồm ít nhất 10.000 giao dịch xong mỗi giây, cả hai p99 dưới 20 ms và không bỏ lượt. L1, L2 thật, L4 và các bài phục hồi F1–F3 vẫn cần môi trường đích.
