# Nhip Engine — từ lõi thử nghiệm đến bộ máy trò chơi 1.0

Ngày lập: 13/12/2026 · Mốc mã: `integration/p0.2` tại `fb36896` · Trạng thái: kế hoạch thực hiện, chưa nghiệm thu.

**Bắt đầu bằng W0: bảo đảm ví còn ghi được khi sang tháng.** Làm song song E1 (phòng gặp lỗi), C0
(cách ly lệnh theo tài khoản) và thiết kế O1 (đo độ trễ). Giữ PostgreSQL, chưa viết lại ví. Không đợi
máy đo tải mới làm thư viện ứng dụng. Không chuyển trò cũ trước khi chứng minh một nhóm khác có thể
làm trò mới mà không sửa lõi.

Nguồn yêu cầu: kế hoạch 2.1, mục 1, 4–8, 11 và 13–15, tệp `docs/project/GAME_ENGINE_PLAN_V2_2026-11-29.md`
trong kho `game-vin-full`, bản `ee933516`. Xem [quyết định kiến trúc](decisions/README.md),
[phạm vi đã làm](../tasks/backlog.md), [kiến trúc nhiều cụm](MULTI-INSTANCE-MULTI-CLUSTER.md) và
[hướng dẫn nạp luật](../../ENGINE-MODULES.md). Kế hoạch này không tự đổi trạng thái nghiệm thu hoặc quyết định cũ.

## 1. Đích bàn giao

Engine (bộ máy trò chơi) gồm thư viện máy chủ, giao thức, dịch vụ nền, thư viện client (phía ứng dụng),
khung sảnh tham chiếu và bộ kiểm thử. Luật và giao diện riêng của từng trò không nằm trong lõi.
Mỗi trò mẫu là phép thử thay thế được, dùng dữ liệu giả. Có ba mức bàn giao:

1. **Bản cho người viết trò:** từ thư mục trống, cài gói Java và TypeScript, tạo một luật và màn hình mới,
   chạy với ví thử mà không nhập mã nội bộ hay sửa lõi. Không có trò mẫu thì dịch vụ phòng vẫn khởi động.
2. **Bản ứng viên:** đủ sáu kiểu nghiệp vụ, mỗi kiểu có gói luật và SDK (bộ phát triển ứng dụng) tương ứng,
   có thể đổi chủ, nâng phiên bản và đối soát sau lỗi. Một tài khoản mở sảnh và nhiều trò qua một kết nối;
   số dư đồng nhất cả khi tài khoản mở thêm một phiên ở cụm khác. Dựng được từ mã sạch, có thể quay lui an toàn.
3. **Bản 1.0:** ứng viên qua tất cả cổng ở mục 6–7 trên đúng môi trường. Còn thiếu máy, quyền hoặc bằng chứng
   thì giữ trạng thái ứng viên. Không dùng nhãn 1.0 để thay phê duyệt vận hành tiền thật.

### Điểm xuất phát và cách đọc bằng chứng

- [Biên bản lõi](../sprints/ENGINE-MODULES.md): đã tách gói luật; có `InstantRules` (lượt tức thời) và
  `RoundRules` (ván chung), tức **2/6** kiểu nghiệp vụ. `StateRules` (lệnh trạng thái không tiền) là tiện ích
  bổ sung. Hai cụm Kubernetes trên cùng một máy đã thử chuyển phòng; chưa chứng minh mất máy vật lý.
- [Thử hai trò](../sprints/P1-GAMES.md): 10.000 phiên cùng nhận kết quả không phải 10.000 cược/giây.
  [Thử hai cụm](../sprints/P2-REGIONAL-RECOVERY.md) ở 48 vé/giây có p95 (phân vị 95) số dư trong/khác ô
  84,81/85,11 ms; ở 64 vé/giây là 272,59/272,01 ms, trượt mốc trong ô. Đây là hai điểm đo, chưa phải trần.
- [Thử ví](../sprints/P0.3-WALLET-SLO.md): 6.619.209 mã khớp qua 35 lượt. Trên Kubernetes tách ổ, mã đối chứng
  `acbd8ee` đạt 6.372,07 giao dịch nghiệp vụ/giây, p99 (phân vị 99) 390,95 ms. Mốc 8.036,17 và 182,30 ms là
  **ứng viên chưa gộp** `fbd4627` với cấu hình ghi khác; 10 giây cuối còn 4.949,20/giây. Không dùng hai lượt này
  để tính mức tăng do mã, hay làm số đo của `fb36896`. [ADR-0017](decisions/0017-p0-conditional-acceptance.md)
  chỉ cho phép đi tiếp, chưa đạt T-S5-5.

## 2. Những lựa chọn chi phối triển khai

- **Một nguồn tiền.** Một sổ kép PostgreSQL cấp vùng, 1.024 phân vùng logic, một chủ ghi mỗi phân vùng.
  Q1 nghĩa là một bản chính đợi ít nhất một trong hai bản sao xác nhận ghi bền; chỉ nâng bản sao khi chứng minh
  đủ giao dịch đã xác nhận. Không hạ `fsync` hoặc `synchronous_commit` để lấy tốc độ. NATS chỉ chuyển tin.
- **Một thao tác, một hiệu lực.** Số nguyên đơn vị nhỏ nhất, tách VIN/XU. Ghi quyết định vào journal (nhật ký bền)
  trước khi gọi ví. `actionId` nhận diện thao tác, `transferId` do máy chủ ghi một lần. Kiểm đúng chủ bằng dấu
  bằng `owner_epoch` ngay trong giao dịch. Mất phản hồi thì tra hoặc gửi lại cùng mã, không tự cộng bù. Khi khoá
  ván, vé chưa xác nhận giữ phải huỷ theo mã gốc, kể cả huỷ tới trước giữ. Xử lý hết hạn theo ADR-0008.
- **Một số dư khả dụng.** Ghi sự kiện chờ phát cùng giao dịch tiền; phát đến mọi phiên. Chống trùng `eventId`;
  so `(epoch, version)` theo tài khoản và loại tiền, không dùng thế hệ chủ phòng làm phiên bản số dư. Khi mất tin,
  đổi cổng hoặc trở lại ứng dụng, đọc lại mọi loại tiền từ ví kể cả khi không phát sinh giao dịch mới. Không cộng
  tiền ký quỹ vào số khả dụng; không duy trì sổ riêng trong từng trò.
- **Luật thuần, lõi chịu trách nhiệm phục hồi.** Giữ Java 25, Netty, Protobuf, PostgreSQL và NATS theo ma trận
  [0012](decisions/0012-supported-version-matrix.md). Đổi phiên bản phải kiểm hỗ trợ chính thức và diễn tập lại.
  Lõi cấp thời gian, bộ sinh số ngẫu nhiên và quyền nhìn dữ liệu. Ghi kết quả, phiên bản luật, đầu vào kiểm toán
  trước khi công bố. Không rút lại khi phục hồi, không can thiệp kết quả theo người chơi, quỹ hoặc lệnh quản trị.
- **Ứng dụng không phụ thuộc trình vẽ.** TypeScript xử lý phiên, số dư, giao thức, vòng đời trò. Cocos Creator
  3.8.8 chỉ bọc hiển thị. Số 64 bit chuẩn hoá thành `bigint` (số nguyên độ chính xác tuỳ ý) tại biên. Kiểm bằng
  trình duyệt trước; dựng di động trên máy phù hợp rồi chạy thiết bị ảo. Không chạy trình biên tập trên máy hiện tại.

Trước khi đổi hành vi, viết ADR (bản ghi quyết định kiến trúc) mới, chỉ rõ phần thay thế. Thứ tự dự kiến:
0022 phạm vi và thiết bị ảo (0013/0015/0021); 0023 vòng đời dữ liệu, lỗi ví và chống trùng (0008/0009);
0024 phát lại, phiên bản và ghi lô (0004–0006/0020/0021); 0025 ký quỹ, hũ và quyền chi (0007/0008/0020);
0026 chế độ dữ liệu đích và chuyển vùng (0011/0017/0019). Đối chiếu lại số trống trước khi cấp.

## 3. Hai tuần đầu: danh sách có thể bắt đầu ngay

Mỗi dòng là một việc, có phép thử tái hiện trước khi sửa. Đường dẫn tính từ gốc kho. S = 1–2 ngày công,
M = 3–5, L = 6–10. Đây là ước lượng để chia việc, không phải thời gian chờ máy hay cam kết ngày xong.

| Mã, chủ trì | Công việc và vị trí | Điều kiện đạt | Phụ thuộc, cỡ |
| --- | --- | --- | --- |
| W0a · Ví | `server/services/wallet`: tạo phiên bản lược đồ mới, không sửa V1. Dùng giờ UTC của PostgreSQL, kiểm rồi tạo phân vùng từ tháng trước đến hết tháng hiện tại + 3 cho `tx_registry`, `ledger_entry`, `action_registry`, `outbox`. Một khoá bảo trì mỗi cơ sở dữ liệu, kiểm lúc khởi động và hằng ngày, ngoài đường ghi lệnh. | `T-W0`: hai tiến trình cùng chạy, chạy lặp, bỏ lịch 4 tháng, qua tháng 2 và năm mới. Đủ khoảng liên tục đúng bảng cha, không chỉ đúng tên. Báo khi còn dưới 45 ngày; thiếu tháng hiện tại thì chặn nhận tiền mới, báo lý do và có cách mở lại sau sửa. | Không, M |
| W0b · Ví | `Lane.mapError`, `PgWalletService.validate`, `RoundWallet`: phân loại lỗi theo bằng chứng. Không suy hết hạn chỉ từ `23514` hay coi mọi `23505` là thành công trùng. Kiểm biên riêng của mã thao tác và mã chuyển tiền. | `T-W0-ERR` + T-S3-5: mã cũ thực sự bị từ chối; thiếu tháng mới, khoảng hổng, vi phạm ràng buộc khác, mất phản hồi khi ghi và trùng khác nội dung không tạo kết quả cuối sai. Sửa hạ tầng, gửi lại cùng mã, một hiệu lực. | W0a, M |
| E1 · Lõi | `RoomHost.scheduleRound`, `RuntimeNode`, `Mailbox`: cô lập phòng khi luật phát sinh lỗi bất ngờ, ngừng nhận lệnh, báo động và chặn vòng nhận lại vô hạn. Lỗi dữ liệu hợp lệ bị từ chối riêng. | `T-FAULT`: gây lỗi lúc rút kết quả, tính thưởng vé thứ hai và lưu ảnh. Không báo sẵn sàng giả, không huỷ phần đã chốt, phòng khác chạy. Sau sửa đọc lại đúng kết quả, tiếp tục phần dở đúng một lần. | Không, M |
| C0 · Ứng dụng | `client/packages/net` và `state`: kho bền tách theo môi trường và tài khoản đã xác thực, không dựa vào khoá mặc định. Cách ly bản cũ không chứng minh được chủ; ghi không thành công thì không gửi lệnh tiền. | `T-ACCOUNT`: A mất phản hồi, tắt ứng dụng, B đăng nhập cùng máy, A trở lại. B không xem hay gửi lệnh A. A nhận biên nhận gốc, VIN/XU đúng kể cả số lớn hơn 2^53. Thử cả hết dung lượng và phiên cũ trả lời muộn. | Không, M |
| O1 · Đo lường | `PgWalletService.submit`, `Lane.runInTransaction`, `tools/bench`, `deploy/cell-local`: đo bằng đồng hồ đơn điệu từ lịch gửi, vào hàng, bắt đầu lô, khoá quyền ghi, xử lý, ghi bền và trả lời. Tách thời gian phát số dư. | `T-MEASURE`: đủ tổng số lượt, phân vị từng đoạn, ghi nhận nguồn chờ bản sao/đĩa và tải bộ phát. So bật/tắt đo trên cùng dữ liệu qua ba cặp lượt; nếu chậm trên 5% thì giảm lấy mẫu và đo lại. | Thiết kế song song, gộp sau W0b, M |

**Vì sao W0 đứng đầu:** `V1__wallet.sql:99–136` chỉ tạo bốn tháng từ tháng trước. `PgWalletService.java:322–334`
chỉ làm mới cận dưới. Nếu khởi tạo tháng 12/2026, không bảo trì ngoài và không tạo thêm, bốn tháng là 11/2026
đến 02/2027. Từ 01/03/2027 bản ghi mới có thể thiếu phân vùng. `Lane.java:441–449` có thể báo nhầm hết hạn.
Không đợi đến tháng 3 mới kiểm, không khẳng định một cơ sở dữ liệu đang chạy đã gặp sự cố.

**Lịch 10 ngày làm việc:** ngày 1–2 tạo các ca lỗi và đóng băng mẫu đo; ngày 3–5 hoàn thành W0a, E1, C0;
ngày 6–8 W0b và O1 trên cùng thứ tự gộp; ngày 9–10 chạy hồi quy, đo nhẹ tuần tự và đối soát. Nếu không đủ
năng lực thì W0a → W0b → E1 → C0 → O1, không bỏ phép thử. Đầu ra là biên bản `E10-01` có mã bản dựng,
ca trước/sau, số mã đối soát, ngưỡng cảnh báo và những phần chưa chạy. Chưa đạt thì không mở tải lớn.

## 4. Lộ trình và đầu ra từng đợt

Một chu kỳ là hai tuần. Dự trù 20 chu kỳ với ba luồng công việc (lõi, ví, ứng dụng), một người duyệt tích hợp
và khung giờ riêng để kiểm tải. Đợt sau có thể chuẩn bị giao diện trước nhưng chỉ gộp khi đủ phụ thuộc.
Sau hai chu kỳ lập lại lịch bằng số việc đã đạt thực tế, không theo số dòng mã. Nếu chỉ có một luồng, xếp nối
các việc cùng đợt và không cam kết 40 tuần. Thời gian chờ môi trường độc lập chưa tính vào lịch.

| Đợt, chu kỳ | Gói bàn giao | Cổng ra |
| --- | --- | --- |
| I · 1–2 | Bảo vệ tiền và ổn định phòng: mục 3, W2, E2, B1 | Qua các ca lỗi, giới hạn tải, phục hồi bản sao lưu thử, không lệch tiền. |
| II · 3–4 | Lõi mở rộng và bộ gói đầu tiên: E3–E6, P1, C1, D1 | Người khác viết mẫu thứ hai từ gói cục bộ, không sửa lõi. Đọc được dữ liệu cũ; đổi chủ không rút lại kết quả. |
| III · 5–7 | Ván chung và lượt tức thời đầy đủ: A0, A1, W1, W7, H1, C2, S1 | Sảnh và hai trò mẫu dùng một kết nối. Khớp và hoàn vé đúng thứ tự, hai người cùng trúng một hũ không chi hai lần. |
| IV · 8–10 | Phiên nhiều bước, đường tải lớn: A3, E7, G1, G2, W3, C3 | Mất phiên không mất quyền lợi; so kết quả ghi lô với từng lệnh; có bộ đo L1–L3. |
| V · 11–14 | Bàn và ký quỹ: W4, A4, S2, H2, C4 | Hai bàn tranh cùng tiền, riêng tư từng ghế, rời giữa ván, chuyển chủ, quyết toán và phí đều đối soát. |
| VI · 15–17 | Nhà cái và kỳ theo lịch: W5, A5, A6, C5, S3 | Đủ sáu mẫu, không nhận vượt trách nhiệm, không trả hai lần khi nhập lại kết quả hoặc phục hồi. |
| VII · 18–20 | Đóng gói ứng viên và chứng minh trên hạ tầng đích: D2, D3, B2, O2, L1–L4, F1–F3 | Toàn bộ mục 6–7 đạt trên cùng bản ứng viên hoặc chạy lại phần bị ảnh hưởng. Không có bằng chứng thì chưa phải 1.0. |

O2 bắt đầu ngay khi có O1, W2 và máy được phép dùng. D2, B2 triển khai tăng dần từ đợt II. Chạy thử L1 khi có G1,
L3 khi có ví đã đo; không đợi đủ sáu kiểu mới tìm giới hạn. L2 cần A1, E7, G2 và năng lực ví đã kiểm. L4 chạy sau L1–L3.

### Việc chi tiết từ chu kỳ 2

Các dòng lớn là gói công việc. Chia thành từng việc 1–5 ngày theo thứ tự hợp đồng → triển khai → kiểm lỗi trước khi nhận.

| Mã · nơi làm | Bàn giao và phép kiểm | Phụ thuộc |
| --- | --- | --- |
| W2 · ví, phòng | Chặn nhận sớm, giới hạn hàng đợi theo làn và phòng, chừa chỗ cho chốt/huỷ, phản hồi và phục hồi. Không đảo thứ tự một tài khoản. Phân biệt chưa nhận và chưa rõ; thử lại có giãn cách. `T-BOUND`: 2 lần sức phục vụ đã đo trong 60 giây, không vượt trần, dừng tải thì giải quyết hết việc đã nhận. | W0, O1, E1 |
| E2 · bộ mô phỏng | DST (mô phỏng tất định) thêm chốt, hết hạn, mất phản hồi sau bù, lượt tức thời, trạng thái không tiền và đổi cổng. T-S1-1…7, T-S3-1…5; phát lại cả ca lỗi cố ý. Kiểm riêng lịch thao tác ví thật có thứ tự tuần tự hợp lệ. | E1, W0 |
| B1 · vận hành | Sao lưu và phục hồi đến thời điểm chọn trên môi trường tách biệt. Nối lại đúng sự kiện, đối chiếu nhật ký phòng, sổ ví, mã cũ và khoản chờ; không đưa bản khôi phục lên làm chính. | W0 |
| E3 · `BetLedger`, nhật ký | Lưu biên nhận bền theo người, phòng, mã và băm nội dung trước khi bỏ lịch sử khỏi ảnh chụp. Giữ mọi việc chưa xong. Thử 1.000 rồi 10.000 ván cùng số việc sống: số mục đã xong không vượt trần, phát lại vé cũ đúng, phục hồi ≤ 10 giây. | E2, B1 |
| E4 · `RoomHost`, `bzn-runtime` | Tách bộ xử lý theo kiểu phòng, giữ một chủ, một thứ tự, một nơi ghi. Không công bố sẵn sàng trước khi khôi phục việc dở. So chuỗi sự kiện và bút toán cũ/mới, đọc ảnh V1–V4; kiểm T-S1-5 qua nửa đêm. | E3 |
| E5 · `bzn-archetypes` | Hạn tuyệt đối ghi cùng chuyển trạng thái, hẹn lại có mã chống trùng. Lưu đầu ra ngẫu nhiên và phiên bản luật, không ghi bí mật. Kiểm lệch đồng hồ, hết giờ lúc đổi chủ, chạy lại không rút số mới. Cấm luật đọc ví, quỹ hoặc mạng trực tiếp. | E4 |
| E6 · `RoomCatalog` | Gắn mã băm gói luật, phiên bản, loại phòng và quyền đọc công khai/riêng. Nâng ở ranh giới an toàn; hai gói cùng phiên bản khác nội dung bị từ chối. Bản cũ không đọc được dữ liệu mới thì không nhận phòng. | E4 |
| P1 · `protocol`, cổng kết nối | Thoả thuận phiên bản, mã lệnh/sự kiện, lỗi tạm thời và giới hạn kích thước. Giữ số trường cũ; không để có hai mã thao tác khác nhau trong cùng lệnh. Kiểm hai chiều Java/TypeScript và hai phiên bản kề nhau. | C0, E2 |
| C1 · `client/packages` | `@bzn/platform`: lưu trữ an toàn, nền/tiền cảnh, đổi mạng. `@bzn/game-sdk`: vòng đời vào, rời, đăng ký và huỷ nhận tin. Chặn phụ thuộc `cc` trong lõi. Kiểm ngắt mạng giữa đồng bộ, thử T-S4-1/2. | C0, P1 |
| D1 · đóng gói | Gói Java và TypeScript có phiên bản, danh sách phụ thuộc, ví dụ tạo dự án, máy chủ thử, kiểm tương thích giao diện và giao thức. Một người chỉ dùng hướng dẫn tạo luật khác, không nhập mã nội bộ. | E5, E6, C1 |
| W1 · định danh, ví | Tạo tài khoản ví theo loại tiền đúng một lần, kể cả khi đăng ký lại sau lỗi. Không nhận lệnh trước khi sẵn sàng. Phiên ngắn hạn, thu hồi, đổi khoá và kênh xác minh thử tách biệt. | W2, P1 |
| A0 · tức thời | Lệnh có tham số được kiểm trước khi ghi tiền. Trừ cược, thưởng và góp hũ nguyên tử. Đổi chủ giữa ghi và trả lời, lấy đúng một kết quả kể cả gửi khác nội dung. | E5, W1 |
| A1 · ván chung | Luật cấp ván: nhiều cửa, khớp hai phía, hoàn dư theo thứ tự nhật ký, huỷ trước khi chốt. Mẫu vé 60 + 40 đối ứng 75: khớp 60 + 15, hoàn 25, dù phản hồi ví đảo thứ tự. Không huỷ cả ván nếu đã chốt một phần. | E5, E6, W1 |
| W7 · hũ | Định danh theo trò, mức và tiền tệ. Một chủ quyết định chi, kiểm nguồn được phép, trả không vượt số đã áp dụng. Công bố số thật mỗi giây. T-S3-4, đồng thời hai yêu cầu rút, phát lặp và mất phản hồi. | A0, H1 |
| H1 · lịch sử | Một danh mục trò, phòng, hũ, mã phí; lịch sử theo `eventId` duy nhất. Phát lại cả luồng hai lần, số bản ghi không tăng. Tách sự kiện công khai cho báo cáo, không đọc bảng ví từ trò. | P1, W1 |
| S1 · dịch vụ nền | Danh mục ký số, trạng thái trò, hiện diện, danh sách phòng, thông báo và trò chuyện giới hạn tốc độ. Khởi động lại không làm đổi số dư hoặc phiên bản luật đang chơi. | E6, H1 |
| C2 · sảnh mẫu | `@bzn/app-shell` (khung ứng dụng), `@bzn/ui-kit` (thành phần giao diện), đa ngôn ngữ, đồng hồ máy chủ, hũ, `InstantKit`, `RoundKit`. Thử một kết nối hai trò, hai cổng hai màn hình, mất sự kiện cuối và không có giao dịch tiếp. | C1, A0, A1, W7, S1 |
| A3 · phiên nhiều bước | `Session` (phiên): lượt thưởng, bước phụ, dừng/nhận, kết thúc khi bỏ dở. Phiên theo người và trò, không theo kết nối. Hai thiết bị tiêu cùng quyền lợi, chỉ một thành công; phục hồi tại mọi ranh giới tiền. | A0, E5, W7 |
| C3 · bộ phiên | `SessionKit` và khung trò quay theo dữ liệu. Thay hai cấu hình mà không viết lại mạng hay tính thưởng ở ứng dụng; nối lại giữa bước phụ. | A3, C2 |
| E7 · nhật ký, ví | Gom ý định, xác nhận và chốt theo lô có giới hạn. Kiểm quyền khi ghi, thứ tự `(seq, vị trí lô)`, ranh giới khoá ván và ngân sách nhận theo số vé, không theo số lô. Chỉ gọi ví sau khi lô bền. So từng vé với bản tuần tự khi mất phản hồi và đổi chủ. | A1, W2, E3 |
| G1, G2 · cổng kết nối | G1: mã hoá đường truyền, nhịp sống, giới hạn phiên và nguồn, tách xác thực khỏi luồng mạng. G2: tin tổng hợp 4 lần/giây, tin riêng đúng người, loại phiên quá chậm có đường đồng bộ lại. Đo bão nối lại và số người thực nhận, không chỉ đếm tin đã gửi. | P1; G2 sau G1, A1 |
| W3, W4 · ví | W3: chuyển khác phân vùng bằng tài khoản trung chuyển với mã bền mỗi chặng, mỗi chủ chỉ sửa phần mình. Tiền đang chuyển không tiêu được; không trả thành công trước xác nhận cuối. W4: ký quỹ theo bàn/ghế, quyết toán trong một phân vùng bàn gồm phí, hoàn ra đúng một lần. Thử đứt ở mỗi chặng và hai bàn cùng đòi 80 từ số dư 100. | W3 sau W1, H1; W4 sau W3 |
| S2, A4, C4 · bàn | Giữ ghế có hạn, xác nhận, vào lại, lượt có hạn, người xem, dữ liệu riêng, phí. `Table` (bàn) và `TableKit`: người khác không thấy bài riêng cả khi nối lại; lệnh hết lượt không được áp dụng; kết ván một lần, tổng ghế và phí bảo toàn. | S2 sau S1; A4 sau S2, W4, E6; C4 sau A4, C2 |
| H2 · quản trị | Tra ván và lịch sử, hạn mức, cảnh báo bất thường, điều chỉnh có hai người duyệt và nhật ký bất biến. Cổng nạp/rút giả lập có mã đối soát. Không lệnh sửa trực tiếp số dư hay kết quả. Thử sai quyền, cùng người duyệt hai lần, lặp yêu cầu. | W3, H1 |
| W5, A5 · nhà cái | Khoá trách nhiệm tối đa trước khi nhận vé; `BankerRound` (ván có nhà cái) cho hệ thống trước, sau đó ký quỹ người chơi và chuyển trách nhiệm một lần trước hạn. Thử vượt quỹ, mua trễ, hai chủ và mất phản hồi. | A1, W4, H2 |
| A6 · kỳ theo lịch | `Lottery` (kỳ mở thưởng): múi giờ, kỳ, hạn mức, vé dài ngày, khoá kỳ, nguồn kết quả có bằng chứng và hai người duyệt. Chốt chia lô có mốc tiếp tục. Chạy lại kỳ qua tháng, không trả trùng, không nhận kết quả mâu thuẫn. | E7, H2, E5 |
| C5, S3 · đủ sáu kiểu | Bộ ứng dụng cho nhà cái và kỳ theo lịch. Danh mục gói ký số, kiểm băm, chặn hạ phiên bản, thay khoá, tải dở và quay lại bản hợp lệ. Máy khách thử không giao diện dùng cùng SDK, tài khoản thử phân biệt với người thật. | A5, A6, C4 |
| D2, B2 · vận hành | Phân quyền dịch vụ, khoá và chứng chỉ, nhật ký tập trung, truy vết, số đo theo cửa sổ, cảnh báo tới người trực, hướng dẫn xử lý. Bản sao lưu tách miền lỗi. Kiểm tăng/giảm số tiến trình theo tải, giới hạn kết nối cơ sở dữ liệu, cập nhật cuốn chiếu, diễn tập khôi phục. | B1, P1, O1; hoàn tất sau H2 |
| D3 · phát hành | Kiểm phụ thuộc, bí mật, danh mục thành phần, chữ ký gói, rà soát bảo mật và tương thích. Dùng gói ứng viên từ nơi cài trống, chạy đủ sáu mẫu, kiểm phiên bản trước/sau. Không còn lỗi nghiêm trọng chưa xử lý. | D1, D2, B2, C3–C5 |

## 5. Đường găng và nguyên tắc dừng

- **An toàn:** W0 → W2 và E2 → E3 → E4 → E5/E6. Không tách `RoomHost` khi chưa có phép phát lại và đối soát.
- **Chức năng:** W1 → W3 → W4 → A4/A5; A1 → E7 → A6. Gói ứng dụng đi cùng từng kiểu. Thiếu ký quỹ thì
  chỉ mô phỏng ghế, tuyệt đối không làm ví tạm trong phòng. Có thể hoàn thành A6 trước A5.
- **Năng lực:** O1 + W2 → O2 → L3; A1 + E7 + G2 + L3 → L2; L1 + L2 + L3 → L4. Dùng bộ giả để định vị
  giới hạn, không dùng kết quả giả để đóng cổng. Mỗi lần đổi đường tiền phải kiểm lại T-S3, T-S5 và tải liên quan.
- Dừng gộp ngay nếu lệch một đơn vị tiền, hai chủ cùng ghi, lộ dữ liệu riêng, mất biên nhận hoặc phát lại khác
  kết quả. Giữ mã và đầu vào tái hiện, cô lập phiên bản, đối soát trước khi mở lại. Không sửa sổ bằng tay.
- Mã lưu trực tuyến dự kiến tối thiểu 90 ngày cho `actionId`, 13 tháng cho `tx_registry`; đánh giá dung lượng
  theo tải thực. Tách riêng cận từng loại. Không dọn khi còn giữ, ký quỹ, chờ bù, sự kiện chưa phát hoặc yêu cầu
  kiểm toán. Chưa duyệt chính sách thì chỉ mô phỏng lưu trữ, không xoá. Mã đã quá hạn không được coi là mới.

## 6. Kế hoạch đo và quy tắc ra quyết định

O2: đo lại mã tích hợp trên máy riêng trước khi cân nhắc thay lõi. Điểm khởi đầu để lập dự toán, **không phải
lệnh cấp máy**: ba máy PostgreSQL tách miền lỗi, mỗi máy 16 bộ xử lý ảo, 64 GB bộ nhớ, ổ ghi nhật ký riêng;
tách máy phát tải khỏi ví và máy dữ liệu. Đo độ trễ ghi bền, mạng liên máy, thời gian chờ bản sao, mức sử dụng
bộ xử lý và tăng trưởng dữ liệu. Đo mẫu 10 phút, ngoại suy cả ba bản, chỉ mục, nhật ký, bản sao lưu và phần dự trữ;
không chạy phép 2 giờ nếu không đủ chỗ. Mức tối thiểu 2 giờ tương ứng 72 triệu giao dịch nghiệp vụ.

| Cổng | Phép kiểm quyết định |
| --- | --- |
| T-S5-5 → T-P2-L3 | Gửi theo lịch cố định 10.200 lượt/giây qua dịch vụ ví, 70% lượt tức thời, 30% giữ rồi chốt, hai loại tiền, nhà cái và hũ chung. Không gọi thẳng cơ sở dữ liệu. Đo sàng lọc 30 phút rồi 2 giờ Q1. Mỗi cửa sổ 5 phút và toàn lượt đạt ≥ 10.000 giao dịch nghiệp vụ hoàn tất/giây, p99 cả nghiệp vụ và lệnh ví < 20 ms. Không dùng số lệnh thay số giao dịch. |
| T-P2-L1 | ≥ 200.000 phiên xác thực đồng thời mỗi ô, giữ 30 phút. Kiểm riêng ≥ 50.000 phiên trên một đơn vị cổng 4 bộ xử lý ảo/8 GB, có mã hoá, nhịp sống và phát tin. Đo riêng T-S2-1 với 100.000 kết nối, 5.000 lệnh/giây, p99 riêng cổng < 5 ms. |
| T-P2-L2 | Một phòng ≥ 50.000 người. Ít nhất 3 ván; trong mỗi ván có 10 giây liên tiếp ≥ 10.000 vé hợp lệ/giây **được giữ tiền thật trong ví thử và xác nhận ở phòng**. Đo cả chốt dồn, số người nhận kết quả, thời gian hết tồn. Hết ván phải đối soát đủ và không dồn nợ sang ván kế. |
| T-P2-L4 | Tải trộn hai ô, đủ sáu kiểu, tối thiểu 60 phút, công bố trước số phiên, nhịp từng kiểu và lịch lỗi. Mốc bắt đầu: 100.000 phiên/ô và tổng 5.000 lệnh nghiệp vụ/giây, mỗi kiểu ≥ 5%. Đo từ cổng vào tới trả kết quả, gồm ví: p99 < 50 ms. Từ lúc gửi đến phiên quan sát nhận số dư: p95 trong ô < 200 ms, khác ô < 300 ms. Báo riêng cửa sổ lỗi và toàn lượt; không loại yêu cầu chậm. |

Mốc thời lượng bổ sung, cửa sổ và tải trộn là tiêu chí đề xuất mới, không phải kết quả đã có. Độ trễ tính từ lịch gửi
cho phép đo ví. Ghi cả lượt lỡ lịch, bỏ do đầy, bị từ chối, hết giờ và kết quả đến sau khi dừng. Không cộng phần
dọn cuối vào thông lượng; không bỏ mẫu thất bại để làm đẹp phân vị. Lượt chuẩn L1–L3 yêu cầu không lỡ lịch,
không bỏ tải, không từ chối yêu cầu hợp lệ. L4 thống kê riêng lần thử và thao tác gốc, kể cả thời gian thử lại khi
có lỗi. Không để mã chưa rõ sau đối soát. Kiểm tổng sổ từng loại tiền, khoản đang chuyển, số dư từng người,
biên nhận và đúng một tác động mỗi mã. Một vi phạm là trượt.

**Nếu trượt:** giữ dữ liệu đầu vào và thay một biến mỗi lần. Chờ ghi bền/bản sao chiếm chủ yếu thì thay bố trí
ổ hoặc mạng trước. Hàng đợi tăng thì kiểm giới hạn nhận và chi phí từng lô. Bão hoà xử lý thì đo hàm ghi,
chỉ mục và số dòng trước khi tối ưu. Chỉ xét lại mã `fbd4627` nếu ba cặp đo đảo thứ tự tăng ít nhất 10%
thông lượng khi tìm trần, không xấu p99 và toàn bộ bất biến đạt. Sau hai vòng có số đo trên máy đích vẫn trượt,
mở quyết định kiến trúc mới; không âm thầm hạ độ bền, đổi ngưỡng, phân mảnh hay đặt nguồn tiền trong bộ nhớ.

## 7. Sự cố, ứng dụng và vận hành

- **F1 — chủ phòng và dữ liệu.** T-S1-1…7, T-S5-1…4 trên hai ô độc lập. Mất tiến trình: từ lúc gây lỗi đến lệnh
  hợp lệ đầu tiên của chủ mới ≤ 10 giây, tính cả phát lại. Tách số đo đổi chủ có kế hoạch. Mất một miền lỗi hoặc
  một ô: không mất bất kỳ giao dịch nào đã báo thành công. Bản sao được phép xác nhận của ví và nhật ký phải
  ngoài miền lỗi của bản chính. Thiếu bằng chứng hoặc mất hai bản dữ liệu: dừng ghi, không tự nâng bản thiếu.
- **F2 — mất vùng.** T-S5-6: ghi nhịp cả khi rảnh, đo bản sao khác vùng. Mốc giảm 5 giây, đóng 30 giây của
  [0019](decisions/0019-regional-placement-and-recovery.md) không chứng minh mất dữ liệu tối đa 5 giây.
  Mục tiêu thử: RPO (khoảng dữ liệu có thể mất) ≤ 5 giây, RTO (thời gian khôi phục) ≤ 15 phút. Đo mọi ghi đã
  xác nhận kể cả chốt đang dở, đối chiếu nguồn độc lập. Không đủ bằng chứng thì không mở ghi ở vùng mới.
  Cần cô lập nguồn cũ, duyệt chuyển và đối soát. Chưa duyệt mức mất cho phép thì không tự chuyển vùng.
- **F3 — dùng được và phục hồi được.** Thử mất luồng tin rồi phát lại từ bảng chờ, khôi phục dữ liệu về mốc
  chọn, thay máy chủ từng bước và quay lui. Phiên tự nối lại, không mất thao tác. Chạy bền 24 giờ có giám sát.
  Theo dõi mục tiêu sẵn sàng 99,95% mỗi ô theo tháng thực tế, không ngoại suy từ một ngày. Có người nhận từng
  cảnh báo, hướng dẫn xử lý và diễn tập chuyển dự phòng mỗi quý.
- **Ứng dụng:** thử ba trình duyệt cùng bản dựng Cocos trên Android và iOS giả lập. Kiểm 2^53 + 1, thứ tự phiên
  bản số dư, mất mạng, về nền, mở hai trò, đóng mở 100 lần không tăng tài nguyên giữ lại ngoài trần đã định.
  Sảnh nén < 2 MB, mỗi trò mẫu < 5 MB, tương tác sau < 3 giây với cấu hình mạng 4G ghi rõ; ≥ 55 khung hình/giây
  trên cấu hình tham chiếu. Ghi rõ giới hạn thiết bị ảo, không suy hiệu năng của điện thoại từ trình duyệt.

## 8. Thực hiện và ranh giới uỷ quyền

- Phát triển chung trên `integration/p0.2` theo [quyết định 0082](decisions/0082-single-development-branch.md). Một người tích hợp cấp số thay đổi lược đồ,
  mã giao thức, phiên bản ảnh và chỉnh tệp cấu hình chung. Tuần tự hoá các thay đổi `Lane`, `RoomHost` và
  các phép đo trên máy dùng chung. Chỉ tách bản phát hành khi chủ dự án xác nhận đưa vào `main`. Không gắn thẻ Git. Không xoá cây chứa dữ liệu thử
  dùng chung. Kiểm kê cổng trước khi chạy, chỉ mở trên máy cục bộ, không dùng cụm hệ cũ để thử tải.
- Mỗi đợt: `./gradlew build --rerun-tasks --no-build-cache`, `corepack pnpm check`, `corepack pnpm typecheck`,
  `corepack pnpm test`, `corepack pnpm proto:lint`, `corepack pnpm proto:breaking`. Đổi quyền ghi hoặc luật:
  thêm ít nhất 10.000 giá trị khởi tạo mô phỏng, kiểm mất phản hồi và đối soát qua hai ô. Mỗi bản toán có
  ngẫu nhiên kiểm ít nhất 10 triệu lượt và so phân phối với kỳ vọng, không dùng tỷ lệ trả thưởng để điều khiển kết quả.
- Mỗi cổng có biên bản trong `docs/agile/sprints/`: mã phiên bản, cấu hình, dữ liệu, cửa sổ, lệnh chạy lại,
  tổng số thao tác, phân vị, mã đối soát, vi phạm, khả năng quay lui và trạng thái đạt/trượt/chưa đo. Giữ dữ liệu
  thô riêng, không đưa khoá, bản sao dữ liệu hoặc nhật ký máy vào Git. Đổi mã liên quan sau khi đo thì đo lại.
- Không cần đợi quyết định bên ngoài để làm I–VI bằng dữ liệu thử. Chưa có ngân sách thì không cấp máy;
  chưa duyệt kho từ xa thì đóng gói và kiểm cục bộ, không đẩy mã. Dùng kênh thử cho xác minh, khoá và thông báo.
  Chưa có máy dựng di động thì để cổng đó mở. Việc phát hành thật, chứng nhận, pháp lý, thời hạn huỷ dữ liệu,
  người duyệt chuyển vùng và ngân sách phải được chấp thuận riêng.
- Ngoài 1.0: chuyển từng trò thương mại và dữ liệu cũ (P3/P4, T-P4-1/2), cổng thanh toán thật, giao diện quản trị
  đầy đủ, bắn cá, chiến dịch tiếp thị. Không nhập mã cũ, can thiệp kết quả, tạo hũ giả hay dùng tài khoản thử lẫn
  người chơi thật. Không chuyển quyền ghi tiền hệ cũ trong bất kỳ đợt nào ở đây.
