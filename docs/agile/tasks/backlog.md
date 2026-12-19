# Backlog engine và thư viện client

[Lộ trình Nhip Engine](NHIP-ENGINE.md) · [Đợt hiện tại](current.md) · [Sổ nhánh](../changes/branch-register.md) · [Kết quả SG-01 đến SG-07 và NH-05 đến NH-06](../sprints/NHIP-ENGINE-SOCIAL-2026-12-19.md) · [Kết quả NH-01 đến NH-04](../sprints/NHIP-ENGINE-2026-12-19.md)

Ưu tiên hiện tại theo [kế hoạch hoàn thiện lõi](../architecture/ENGINE-CORE-2026-12-15.md) và [kết quả cập nhật](../sprints/ENGINE-CORE-2026-12-16.md). Gián điệp là trò đầu tiên dùng phòng có chủ và đồng hồ của lõi theo yêu cầu thử sản phẩm.

| Hạng mục lõi | Bản tích hợp | Kết quả và việc còn lại |
| --- | --- | --- |
| HUB-2 · Tài khoản và khôi phục | [Quyết định 0075](../architecture/decisions/0075-player-access.md) | [Ba cách đăng ký, đăng nhập và liên kết](PLAYER-ACCESS.md). Kết nối thật Google hoặc Facebook cần cấu hình ứng dụng của chủ dự án. |
| HUB-3 · Thông báo | [Quyết định 0076](../architecture/decisions/0076-notifications.md) | [Hộp thư, mất mạng, thiết bị và kênh đẩy](FIREBASE-NOTIFICATIONS.md). P0 dùng WebSocket, P1 dùng Web Push theo lựa chọn. P2 đã có phía máy chủ, còn ứng dụng Android, iOS và kiểm tra giao tin thật. |
| HUB-1 · Tài khoản sảnh chung | [Quyết định 0074](../architecture/decisions/0074-player-account.md) | [Đã phát hành đăng ký, đăng nhập và đăng xuất](GAME-HUB-LOBBY.md). Một mã người chơi cho sảnh, phòng và ví. Đã kiểm tra sổ trên cụm thử riêng. Chưa kết nối dịch vụ ví với trang công khai. |
| GD-1–4 · Gián điệp | [Kế hoạch trò chơi](SPY.md) | [Chạy thử giao diện và máy chủ](../../SPY.md). Chơi với máy hoặc nhóm 4–8 người, khán giả, suy luận, phiếu kín và lật bài. Chưa mở dịch vụ công khai. |
| K2–K7 · Đồng hồ, đầu vào thời gian thực và vận hành | [ADR-0064](../architecture/decisions/0064-match-clock.md) | [Kiểm lượt, đo nhịp và chuyển chủ](../sprints/ENGINE-CLOCK-2026-12-16.md). [Chấm bằng chứng L1–L4 và F1–F3](../../ENGINE-QUALIFICATION.md). K7 vẫn mở cho hạ tầng đích. |
| K2–K7 · Ghép theo trình độ, chat đội và phát lại | [ADR-0063](../architecture/decisions/0063-ranked-team-replay.md) | [Kiểm thử quyền, tranh chấp, sổ ví và chạy bền](../sprints/ENGINE-COMPETITION-2026-12-16.md). Đạt hai giờ với 128 kết nối, 57.600 lượt, 0 từ chối và 0 lệch sổ ở nhịp 8 lượt mỗi giây. [Cách tích hợp](../../LOBBY.md#ghép-đối-thủ-theo-trình-độ). |
| K2–K6 · Phòng có chủ | [ADR-0062](../architecture/decisions/0062-hosted-rooms.md) | [Phiên khách, lời mời, tự đổi chủ, trận, biểu quyết, điểm mùa và bàn tiền](../sprints/ENGINE-HOSTED-2026-12-16.md). Xem phần mở rộng ở ADR-0063. |
| K2–K7 · Đo chung nhiều phòng | [ADR-0061](../architecture/decisions/0061-multi-room-ingress.md) | [Gom ghi lượt, kiểm quyền theo lô, sảnh và chat](../sprints/ENGINE-MULTIROOM-2026-12-16.md). Kiểm riêng lỗi nhận lệnh, sai sổ, giao tin và trễ lịch. Tiếp tục đo bền trên hạ tầng đích. |
| K1 · Đo tải | `d87389c`, `6f4ed76`, `896e5d5` | Kiểm từng cửa sổ, cơ cấu 70/30 cho hai loại tiền, biên nhận và cả phần hoàn tất sau thời hạn. Chờ hai giờ trên Q1 |
| K3a · Chat | `35342cb`, `25e2177`, `b78f9b9` | Có kênh sảnh, phòng và đội, lịch sử, tắt tiếng, thu hồi, cấp quyền độc lập. Cách ly khi một kênh chờ khóa. Thư viện chờ đúng phòng kết nối lại và bỏ tin đến muộn sau khi thu hồi. Đã kiểm trên ba trình duyệt. Cần đo phát rộng trên cụm đích |
| K2 · Phòng | `d747218` | Đã mô phỏng 100.000 vé, kiểm ghi lô có rào. Chờ L2 thật |
| K3 · Sảnh | `08e7c22`, `25e2177` | Đã thử giữ nhanh, hết chỗ, gọi lặp, vào lại qua cổng khác và đặt phòng khi phòng khác chờ khóa |
| K4 · Vận hành | `d93070d`, `b99d2a8`, `dde1dc5` | Tự trả chủ khi đã chốt hết, đóng và nhận vé ván mới khi mở lại, thu hồi thử 1.000 tài khoản ở kho phòng theo 0049. Chờ đo trên nhiều cổng |
| K5 · Ví | `65d2610`, `b85e9e4`, `afe5072`, `2893796`, `ecb2e7f`, `1b16674`, `687a06c`, `68ac259`, `92a16c9` | Có chỉ mục tra hũ và sổ, ký quỹ, hoàn khoản chuyển thử qua hai người duyệt. V13 kiểm đúng người chốt và hủy. V14 kiểm biên nhận lượt tức thời. V15 gom bút toán. Đã so V14 với V15 và thử [đối chiếu mã cũ](../../WALLET-RECEIPTS.md) trên dữ liệu giả. Chưa có số liệu tải khi đối soát diện rộng |
| K5 · Nhật ký và thu chi | [ADR-0060](../architecture/decisions/0060-wallet-effect-journal.md) | V16 chụp, ghi và kiểm toàn bộ sổ trực tuyến. V17 thêm rút phía máy chủ. [Bài đo chung](../sprints/WALLET-MIXED-2026-12-16.md) chạy trên cơ sở dữ liệu tạm. Còn kiểm chứng thay thế đường ghi, tách kho và khôi phục ngoài máy. |
| K6 · Cách ly | `94e2341`, `e28de8c`, `25e2177`, `925217c` | Đã kiểm 40 bàn, 80 ghế đổi chủ ví, 64 khoản bị khóa và tách sảnh, chat, ghế khi chờ PostgreSQL. Đã thử chặn cả ba lượt đọc ví, chốt được khoản giữ và trả 258 yêu cầu số dư bằng sáu truy vấn. Cần diễn tập hai cụm tách máy theo 0048 |
| K7 · Nghiệm thu | Chưa đạt | Ở lịch 10.200, trung vị ba lượt cục bộ đạt 9.332 giao dịch/giây trên `925217c`, p99 giao dịch 97,791 ms. Cả 843.959 giao dịch đã gửi có biên nhận. Bộ phát bỏ 74.041 trên 918.000 lượt. Cần giảm trễ và đo L3 trên Q1 trước L2. Chờ L1, L4, F1–F3 trên hạ tầng tách máy |

## Phạm vi hiện tại

Đích là engine 1.0 theo [kế hoạch 1.0](../architecture/ENGINE-1.0-PLAN.md) và
[ADR-0022](../architecture/decisions/0022-engine-release-boundary.md): thư viện máy chủ, giao thức, dịch vụ
nền, thư viện client gồm khung ứng dụng, sảnh tham chiếu và công cụ làm trò mới. Game cụ thể chỉ là luật và
dữ liệu để kiểm thử. Giao diện thương mại, phát hành từng game, bắn cá, cổng thanh toán thật và chuyển dữ liệu
từ hệ cũ nằm ngoài phạm vi. Giữ kết quả P0 đã tạm chấp nhận. Kế hoạch 2.1 được lưu để đối chiếu.

### Hàng đợi đợt I (chu kỳ 1–2)

Thứ tự gộp khi chỉ có một luồng: W0a → W0b → E1 → C0 → O1 → W2 → E2. Mỗi việc một nhánh từ
`integration/p0.2`, có ca tái hiện trước khi sửa. Chi tiết và lý do nằm ở mục 3–4 của kế hoạch.

| ID | Phụ trách | Tiêu chí chấp nhận | Trạng thái |
| --- | --- | --- | --- |
| W0a | Ví | `T-W0`: tự tạo phân vùng tháng UTC cho bốn bảng ví lúc khởi động và hằng ngày, có khoá bảo trì; qua tháng 2, năm mới, hai tiến trình cùng chạy; báo khi còn dưới 45 ngày. | Xong ([biên bản](../sprints/W0-WALLET-PARTITIONS.md)) |
| W0b | Ví | `T-W0-ERR`: lỗi thiếu phân vùng, vi phạm ràng buộc khác và trùng khoá thô không thành `TX_EXPIRED`/`DUPLICATE` sai; sửa hạ tầng rồi gửi lại cùng mã, một hiệu lực. | Xong ([biên bản](../sprints/W0-WALLET-PARTITIONS.md)) |
| E1 | Lõi | `T-FAULT`: luật ném lỗi khi rút kết quả hoặc tính thưởng thì phòng bị cô lập có báo động, không treo âm thầm, không huỷ phần đã chốt, phòng khác vẫn chạy. | Xong ([biên bản](../sprints/E1-ROOM-FAULT-ISOLATION.md)) |
| C0 | Client | `T-ACCOUNT`: kho lệnh chờ tách theo tài khoản đã xác thực; B đăng nhập cùng máy không đọc hay gửi lại lệnh của A; A trở lại nhận đúng kết quả cũ. | Xong ([biên bản](../sprints/C0-CLIENT-ACCOUNT-STORE.md)) |
| O1 | Đo lường | `T-MEASURE`: tách thời gian xếp hàng, chờ khoá, xử lý, ghi bền, trả lời; bật đo không chậm quá 5%. | Đạt thông lượng cục bộ. Còn kiểm độ trễ khi bão hoà |
| W2 | Ví, phòng | `T-BOUND`: giới hạn hàng đợi làn ví và phòng, chừa chỗ cho chốt/huỷ, không đảo thứ tự một tài khoản. | Đạt T-BOUND cục bộ và đối chứng gom lệnh. [E10-11](../sprints/E10-11.md) tách lệnh, giao dịch và nguyên nhân gửi lại. Còn trượt p99 tải hỗn hợp |
| E2 | QC | DST thêm chốt đua hết hạn, mất phản hồi sau bù, lượt tức thời, trạng thái không tiền, đổi cổng. | Đạt trên bộ mô phỏng và PostgreSQL cục bộ |

Kết quả, số liệu và các điều kiện còn mở ở [biên bản E10-01](../sprints/E10-01.md).

### Các phần làm tiếp từ đợt I

| ID | Điều kiện nghiệm thu | Kết quả |
| --- | --- | --- |
| B1 | Khôi phục tới điểm trước huỷ và khớp nhật ký, sổ, mã, thông báo chờ | Đạt bài thử tách thư mục dữ liệu. Chưa diễn tập trên cụm dự phòng |
| W1 | Mở VIN và XU một lần trước khi cấp phiên. Mất phản hồi hoặc mở đồng thời không đặt lại tiền | Đạt trong môi trường tích hợp cục bộ. Còn nghiệm thu trên nhiều cụm |
| S1 | Danh mục có chữ ký, hiện diện, bảo trì, thông báo, trò chuyện | Có danh mục phòng phân trang, số người theo tài khoản và quyền theo phòng. Đã gắn số ván H1, còn kiểm xuyên vùng |
| C2 | Sảnh mẫu dùng một kết nối cho nhiều trò, hai màn hình chung ví, tự sửa khi lỡ sự kiện cuối | Đạt thử trên ba trình duyệt với hai màn hình, hũ, bộ lượt và ván, xem [E10-07](../sprints/E10-07.md) |
| E3 | Biên nhận bền và giới hạn lịch sử trong ảnh chụp | Đạt 1.000 và 10.000 ván, gồm đổi chủ trên PostgreSQL. [Biên bản E10-02](../sprints/E10-02.md) |

### Đợt II · Lõi mở rộng

| ID | Điều kiện nghiệm thu | Kết quả |
| --- | --- | --- |
| E4 | Tách bộ xử lý, kiểm thứ tự, ảnh V1 đến V4, sổ tiền và qua nửa đêm | Đạt trên mô phỏng và PostgreSQL cục bộ. [Biên bản E10-02](../sprints/E10-02.md) |
| E5 | Hạn tuyệt đối và phiên bản luật của kết quả có thể phát lại | Đạt kiểm cục bộ, xem [E10-03](../sprints/E10-03.md) |
| E6 | Ràng buộc mã băm gói luật với phiên bản, loại và quyền đọc | Đạt kiểm nâng trong bảo trì với PostgreSQL, xem [E10-03](../sprints/E10-03.md) |
| P1 | Thương lượng phiên bản, giới hạn khung và một mã thao tác duy nhất | Đạt với hai phiên bản và hai cổng, xem [E10-03](../sprints/E10-03.md) |
| C1 | Vòng đời phòng, nền tảng, đổi mạng và khôi phục | Đạt trên ba trình duyệt, xem [E10-04](../sprints/E10-04.md) |
| D1 | Bản thử độc lập và ví dụ ngoài repo | Đã kiểm tự động. Cần nghiệm thu bởi người dùng bộ thư viện, xem [E10-04](../sprints/E10-04.md) |
| A0 | Lượt có tham số, chốt nguyên tử và chống trùng | Đạt trên ví PostgreSQL và hai cổng, xem [E10-05](../sprints/E10-05.md) |
| W7 | Kiểm nguồn, tách hũ theo mức và công bố số đã áp dụng mỗi giây | Đạt thử tranh chấp, phát lại, hai tiến trình ví và hai cổng, xem [E10-06](../sprints/E10-06.md) |
| H1 | Chiếu sự kiện phòng, đếm ván và phát lại qua con trỏ | Đạt trên PostgreSQL và NATS, xem [E10-06](../sprints/E10-06.md) |
| A1 | Khớp hai phía, hoàn dư, huỷ trước khi chốt | Đạt trên mô phỏng và PostgreSQL, xem [E10-05](../sprints/E10-05.md) |

### Đợt IV · Tiền qua phân vùng

| ID | Điều kiện nghiệm thu | Kết quả |
| --- | --- | --- |
| W3 | Mỗi chủ ghi phần mình, phát lại từng chặng và khớp số trung chuyển | Đạt cục bộ, xem [E10-08](../sprints/E10-08.md) |

### Đợt V · Bàn và ký quỹ

| ID | Điều kiện nghiệm thu | Kết quả |
| --- | --- | --- |
| S2 | Giữ ghế có hạn, xác nhận, vào lại, quyền theo tài khoản | Đạt thử trên hai cổng và ba trình duyệt với ghế không tiền, xem [E10-09](../sprints/E10-09.md) |
| W4 | Hai bàn tranh cùng tiền, quyết toán khớp phí và hoàn ra một lần | Đạt kiểm ví nội bộ, xem [E10-08](../sprints/E10-08.md) |
| A4, C4 | Bàn có ký quỹ, hạn lựa chọn, người xem, dữ liệu riêng và quyết toán một lần | Đạt trên mẫu hai ghế, hai cổng và ba trình duyệt. Đã [kiểm ký quỹ](../sprints/E10-10.md) và [thử gói luật ngoài](../sprints/E10-12.md). Còn kiểm nhiều bàn và chuyển chủ xuyên cụm |

### Điều kiện còn mở của kế hoạch 1.0

Các phần đã kiểm trên một máy vẫn phải chạy trên cấu hình đích. Đợt IV và V có các
phần đã làm riêng nên chưa thể nghiệm thu toàn đợt.

| Nhóm | Cần kiểm để đóng |
| --- | --- |
| A3, C3 | Phiên nhiều bước theo tài khoản, hai thiết bị dùng cùng quyền lợi, phục hồi từng bước và thử hai cấu hình ứng dụng. |
| E7, G1, G2 | Chốt theo lô có thứ tự, giới hạn phiên và nguồn, mã hoá đường truyền, phát tổng hợp và xử lý máy khách chậm. |
| H2 | Lịch sử và giới hạn, điều chỉnh qua hai người duyệt, tra soát bất biến và cổng nạp rút thử. |
| W5, A5, A6, C5, S3 | Giới hạn trách nhiệm, quyết toán ván nhà cái, kỳ theo lịch và bộ thư viện cho sáu kiểu, gói ứng dụng có chữ ký. |
| D2, D3, B2 | Phân quyền vận hành, phục hồi bản sao tách miền lỗi, ký bản ứng viên và kiểm tương thích nâng cấp. |
| O2, L1–L4, F1–F3 | Kiểm lưu lượng, độ trễ, độ bền, chuyển vùng, phát lại và khôi phục trên cùng bản và đúng hạ tầng ở mục 6–7 của kế hoạch. |

### Engine nạp luật (đã xong)

| ID | Phụ trách | Tiêu chí chấp nhận | Trạng thái |
| --- | --- | --- | --- |
| ENG-01 | Backend | Biên dịch module riêng bằng API Java. Bản cài lõi nhận phòng khi thiếu toàn bộ luật mẫu. | Xong |
| ENG-02 | Backend | Các tiến trình kiểm cùng danh sách phòng, loại luật, phiên bản, thời gian nhận cược và mã ví. Gán sai bị từ chối. | Xong |
| ENG-03 | Backend và client | Phòng có lệnh và dữ liệu tùy chỉnh chuyển chủ, duy trì biên nhận riêng, không phát sinh lệnh tiền. | Xong |
| ENG-04 | QC | SDK chung và client thử đời trước đọc cùng kết quả. Đọc lại được journal cũ, phát lại không ghi tiền lần hai. | Xong |

Xem [hướng dẫn tích hợp](../../ENGINE-MODULES.md) và [biên bản kiểm thử engine](../sprints/ENGINE-MODULES.md).

## P0 đã tạm chấp nhận

Nguồn: kế hoạch bản 2.1 mục 13.1. Trạng thái: `Xong`, `Đang làm`, `Chưa bắt đầu`, `Chặn`.

## Sprint P0.1 (tuần 1–2): nền móng

| ID | Việc | Tiêu chí chấp nhận | Trạng thái |
| --- | --- | --- | --- |
| P0-01 | Monorepo: Gradle 9.9 + toolchain Java 25, pnpm workspace, Buf, khung `docs/agile` | Clone sạch: `./gradlew build` và `pnpm test` xanh | Xong ([báo cáo](../sprints/P0.1.md)) |
| P0-02 | CI: build, test, `buf lint`/`buf breaking`, ArchUnit, quét phụ thuộc, Renovate | PR phá schema bị chặn; báo cáo phụ thuộc chạy | Xong phần cấu hình. Dùng Git cục bộ, hoãn xác nhận quy tắc và chạy CI trên remote. |
| P0-03 | ADR 0001–0014 | Mỗi ADR có bối cảnh, quyết định, hệ quả, cách kiểm | Xong |
| P0-04 | Môi trường dev: PostgreSQL 18.7, NATS 2.15, Valkey 9.2; Testcontainers; không mở port ra ngoài | Một lệnh dựng được; test tích hợp mẫu xanh | Xong |
| P0-05 | Khung DST (S6) | Lỗi cài cố ý bị DST tìm ra, tái hiện bằng seed | Xong |
| P0-06 | Giao thức v0: envelope, `Balance`, `Currency`, mã lỗi, mã lệnh; sinh mã Java và TS | Sinh ra cả hai; test khứ hồi | Xong |
| P0-07 | Chuyển bộ đo ví sang `tools/bench`, thêm PostgreSQL 18.7 | Chạy từ clone sạch; mã thoát đúng; có phép thử âm | Xong |
| P0-08 | Lược đồ journal và ví bằng Flyway | Migration chạy trên PostgreSQL 18.7; tạo phân vùng tự động | Xong |

## Sprint P0.2 (tuần 3–4): S1, S2, S3

| ID | Việc | Tiêu chí chấp nhận | Trạng thái |
| --- | --- | --- | --- |
| S1 | Sở hữu và rào: `node_lease`, giành phòng (rào → phục hồi → giải quyết việc dở → phục vụ), journal có rào, trao phòng | T-S1-1..7 | Xong nguyên mẫu ([báo cáo](../sprints/P0.2-S1.md)); T-S1-3 đạt hai thứ tự với ví thật qua mạng cục bộ; T-S1-7 giữ kết nối và tiền cược. Chưa nghiệm thu hạ tầng nhiều cụm. |
| S2 | Gateway Netty 4.2: một kết nối đa game, JWT, NATS request–reply, resume, đồng bộ lại | T-S2-1, T-S2-2 | Xong nguyên mẫu ([báo cáo](../sprints/P0.2-S2.md)): T-S2-2 đạt (test tự động); T-S2-1 đo thu nhỏ trên một máy, 100.000 kết nối + 5.000 lệnh/giây, chi phí gateway p99 khoảng 60 µs (chưa đo fan-out, heartbeat, TLS) |
| S3 | Ví nguyên mẫu PostgreSQL 18.7: giữ tạm/chốt/huỷ/bia mộ, lô liên kết, tài khoản cộng dồn, chủ phân vùng có rào, gom commit, outbox | T-S3-1..6 | Xong trên nhánh `feat/p0.2-s3-wallet`. T-S3-1..5 đạt; T-S3-6 đo được, **chưa đạt** p99 < 20 ms trên máy dev (xem `docs/agile/sprints/P0.2-S3.md`) |
| S3b | Cùng tải trên TigerBeetle 0.17 | T-S3-7 | Xong trên nhánh `feat/p0.2-s3b-tigerbeetle`. Đúng đắn đạt (19 test, bất biến, crash client/server); trên máy dev TigerBeetle thấp hơn PostgreSQL (≈ 4.400 so với 11.800 lệnh/giây, p99 ≈ 1,1 s so với 132 ms) do ổ đĩa (một yêu cầu 10,9 ms); tmpfs ≈ 35.000 lệnh/giây. Cần đo lại trên phần cứng đích ở S5 (xem `docs/agile/sprints/P0.2-S3b.md`) |

## Sprint P0.3 (tuần 5–6): S4, S5, cổng P0

| ID | Việc | Tiêu chí chấp nhận | Trạng thái |
| --- | --- | --- | --- |
| S4 | `@bzn/net` + `@bzn/state` trên Cocos 3.8.8 | T-S4-1, T-S4-2 | Lõi không phụ thuộc engine xong, đã gộp vào trunk `integration/p0.2` ([báo cáo](../sprints/P0.3-S4.md)): T-S4-1 và T-S4-2 đạt trên gateway giả và trên gateway Java thật; bundle lõi 31 KB gzip; đã chạy T-S4-1/T-S4-2 trên Chromium, Firefox, WebKit (Playwright) và JavaScriptCore (Bun) với gateway thật; ADR-0015 (int64 = bigint, đề xuất). **Phần Cocos hoãn** (quyết định 05/12/2026): không build Cocos trên máy dev; project Cocos 3.8.8 và thử native Android/iOS làm sau trên máy Windows/macOS |
| S5 | Một ô Kubernetes 1.36 + CloudNativePG 1.30 + PostgreSQL 18.7 | T-S5-1..6 | [Đã triển khai máy đích P0](../sprints/P0.3-SINGLE-HOST.md). [Đợt diễn tập đầu](../sprints/P0.3-S5.md) ghi kết quả T-S5-1/2/3 và phạm vi T-S5-4. T-S5-5 chưa đạt mục tiêu; T-S5-6 chờ môi trường có vùng dự phòng. |
| P0-09 | Tổng hợp, chốt D-V2-2/4/11/12/13 và lớp cụm | Biên bản cổng P0 | Tạm chấp nhận để triển khai P1 trên một máy với ví PostgreSQL Q1. Mục tiêu T-S5-5 thuộc đợt đo khi tăng tải. [ADR-0017](../architecture/decisions/0017-p0-conditional-acceptance.md) |
| P0-10 | Backlog P1.1–P1.2 đủ điều kiện bắt đầu | Mỗi việc đạt Definition of Ready | Đã có kết quả, phạm vi, phụ thuộc và phép kiểm. P1.1 và phần server/SDK của P1.2 đã nghiệm thu cục bộ. [Danh sách P1.1–P1.2](P1.1-P1.2.md) |
| P0-11 | Nối SDK, gateway, phòng cược mẫu và ví PostgreSQL | Đăng nhập, vào phòng, giữ tiền, mất phản hồi, đổi chủ và gateway, lấy lại số dư, gửi lại cùng vé, đối soát journal và ví | Xong trên một ô cục bộ. [Kịch bản và cách chạy](../sprints/P0.3-ROUND-SLICE.md) |
| T-S3-3 | Chốt cược đua với hết hạn | Một trạng thái cuối của khoản giữ. Phòng ghi sự cố và trả đúng phần thắng ròng khi hết hạn | Đạt ở ví và phòng mẫu trên PostgreSQL. Đã kiểm thắng, hoà, thua, mất phản hồi sau khi bù, đổi chủ và phục hồi ảnh chụp. [Kết quả](../sprints/P0.3-ROUND-SETTLEMENT.md) |
| T-S5-2 | Từ chối nâng bản sao thiếu dữ liệu | Ví dừng ghi khi mất bản chính và bản sao nhanh, rồi ghi lại khi bản sao nhanh trở lại | Đạt trên một máy. 0 lệnh được xác nhận trong cửa sổ chỉ còn bản sao chậm, đối soát 116.499 mã. [Biên bản chuyển dự phòng](../sprints/P0.3-S5-RECOVERY.md) |
| T-S5-3 | Mất một zone dưới tải | Xác nhận tiến độ ghi theo Q1/Q2, đối soát tiền và tin JetStream | T-S5-3a/b/c/d đạt trên một máy, gồm ca node cũ bị đóng băng và đổi nút dẫn đầu JetStream. Có lệnh kiểm tra và nối lại sao chép. [Biên bản chuyển dự phòng](../sprints/P0.3-S5-RECOVERY.md) |
| T-S5-5 | Đo ví PostgreSQL Q1 theo lịch gửi cố định | Báo tải gửi, số hoàn tất, p99, số lượt bỏ và đối soát tiền trong cùng lượt | Chưa đạt SLO. Lượt thử trên Kubernetes tốt nhất về thông lượng đạt 8.036 giao dịch/giây với p99 182,30 ms. Cụm nghiệm thu giữ ảnh đối chứng và ghi bền Q1. Đã thêm bộ chấm theo tải cố định. [Biên bản tối ưu](../sprints/P0.3-WALLET-SLO.md) |

## P1 — Kết quả trên môi trường cục bộ

| ID | Trạng thái |
| --- | --- |
| P1.1-01 | Đạt luồng đăng nhập thử, JWT qua WebSocket, khôi phục phiên sau khi khởi động lại và thu hồi mã làm mới. |
| P1.1-02 | Đạt đổi khoá, rút gateway, phát lại hoặc đồng bộ ảnh chụp trên một máy. Đo 100.000 kết nối và 5.000 lệnh/giây. |
| P1.1-03 | Đạt phục hồi phòng dưới 10 giây khi tiến trình chủ bị tắt cưỡng bức sau lúc ví ghi giữ tiền. |
| P1.2-01 | Ví đã chạy độc lập qua NATS. Hai tiến trình trên cùng PostgreSQL phục vụ hai phân vùng, đổi chủ và gửi lại lệnh qua mạng. Đã kiểm outbox, giữ, huỷ và chốt. Triển khai ví v1 trong một ô theo MC-02. [Biên bản tiến trình ví](../sprints/P1.2-WALLET-PROCESS.md) |
| P1.2-02 | Hai phiên qua hai gateway đã nhận số dư VIN và XU của ví thật. Kiểm mất sự kiện và đồng bộ lại trong phòng mẫu. |
| P1.2-03 | Lõi web kiểm chữ ký cấu hình, đọc danh mục phiên bản và sử dụng phiên Identity. |
| P1.2-04 | Giao diện Cocos của sảnh và game thuộc dự án tích hợp ứng dụng. |
| P1.3 | Dùng Bầu cua kiểm ván chung, hạn chốt, tiền giữ, trả thưởng và chuyển chủ trên hai cụm thử. |
| P1.4 | Dùng MiniPoker kiểm lượt tức thời, góp và trả hũ, gửi lại mã qua hai cụm. |
| P1.5 | Đạt 10.000 phiên qua gateway một ô cùng nhận kết quả Bầu cua. Tải xử lý hai game được đo riêng. Hai ô đã có bảng Grafana và 9 quy tắc cảnh báo Prometheus, kiểm bằng đổi số replica và cắt liên kết NATS thật. Còn log tập trung, trace, JFR và kênh nhận cảnh báo khi lên môi trường đích. [Biên bản giám sát](../sprints/P1-MONITORING.md) |
| P1.6 | Đã kiểm engine trên Kubernetes thử, mô phỏng lỗi và đối soát cục bộ. Phát hành thực tế vẫn cần rà soát bảo mật và kiểm tải trên hạ tầng đích. |

Hợp đồng, số đo và lệnh chạy lại nằm trong [biên bản P1.1–P1.2](../sprints/P1.1-IDENTITY-ROOM.md).

## Mở rộng ngang

| ID | Trạng thái |
| --- | --- |
| MC-01 | Đạt luồng nhiều tiến trình ví trên một máy, client tra lại chủ từ PostgreSQL và đối soát sau mất phản hồi. |
| MC-02 | Đã kiểm tăng giảm replica, đồng nhất phiên, cập nhật gateway cuốn chiếu và chuyển chủ hai game qua hai ô. Theo dõi tải và cổng P1 trong biên bản hai game. |
| MC-03 | Đã kiểm mất ô, đứt riêng leaf, quyền ghi và cân lại phòng theo ô, chuyển PostgreSQL chính có rào với hai bản sao. Còn kiểm miền lỗi hạ tầng độc lập. |
| MC-04 | Đã kiểm phát lại stream từ outbox, cổng D-V2-12 với bản sao bất đồng bộ, p95 cập nhật số dư ở 48 vé/giây và giám sát hai ô theo replica. Còn kiểm chuyển vùng độc lập và cổng tải dài P2. |

Phạm vi và điều kiện nghiệm thu ở [kế hoạch nhiều tiến trình và nhiều cụm](../architecture/MULTI-INSTANCE-MULTI-CLUSTER.md).
Số đo và cách dựng lại môi trường ở [biên bản hai ô](../sprints/P1-MULTI-CELL.md).

[Biên bản phục hồi vùng](../sprints/P2-REGIONAL-RECOVERY.md) ghi kết quả MC-02 đến MC-04 trên lab.

Các ca Bầu cua, MiniPoker và tải P1 nằm trong [biên bản hai game](../sprints/P1-GAMES.md).
