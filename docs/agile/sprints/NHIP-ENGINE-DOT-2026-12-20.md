# Nhip Engine · Sảnh và ví trên Dot

Ngày 20/12/2026 · NH-01 · [Việc hiện tại](../tasks/current.md) · [Cách chạy lại](../../../tools/dot/README.md) · [Quyết định 0083](../architecture/decisions/0083-public-repo-dot.md)

## Phạm vi và tiêu chí

Dot dùng bản sao GitHub của `integration/p0.2` trên máy đám mây Linux x86-64.
[Công cụ đo](../../../tools/dot/load/probe.py) ở `4c73c5b` dùng Python 3.12 và
[các phiên bản đã ghim](../../../tools/dot/load/requirements.txt). Dot kiểm tra gói r2 đã bàn giao,
sau đó dựng lại ứng dụng và dịch vụ từ mốc `1ad81aa`. Không dùng máy phát triển để dựng hay kiểm thử.

**Gói dựng từ Git đạt 1.024/1.024 lần đọc, đúng số dư ở 32 phiên, qua tự kiểm sổ và
thử giao diện Firefox.** Bộ kiểm Java đầy đủ vẫn bị chặn ở bước cần Docker.

Một phiên là một kết nối WebSocket hai chiều đã xác thực. Hai tài khoản thử 21 và 22 mở nhiều
phiên qua hai cổng. Mỗi lượt chạy cần một sảnh mới, đúng bốn phòng, mã phiên riêng, số dư ban đầu
1.000 VIN và 80 XU, không có tiền bị giữ. Mỗi giây, mọi phiên cùng đọc danh sách phòng rồi đọc ví.
Nếu có phản hồi sai, mất kết nối, yêu cầu đồng bộ lại hoặc quá hạn một giây thì lượt đo thất bại.

## Gói r2 đã bàn giao

Dot đã xác minh 887 tệp của gói. Mã SHA-256 của danh mục `SHA256SUMS` là
`0f680aa6f00c5354eb88e4125543a65c84f613696bdfa333ad26806b84eca712`.

Mỗi cặp gồm một lần đọc sảnh và một lần đọc ví. Độ trễ cặp bắt đầu từ lịch gửi chung, tính cả
thời gian chờ ở bên tạo tải. P50 và p99 là các mức bao phủ lần lượt 50% và 99% số mẫu.
Với ít hơn 100 mẫu của hai lượt đầu, p99 là mẫu lớn nhất. Đơn vị thời gian trong năm cột cuối
là mili giây. Không tính đăng nhập, lượt đọc chuẩn bị hoặc ván chơi vào số lần đọc.

| Mốc công cụ | Phiên × giây | Lần đọc đạt / dự kiến | Sảnh p99 | Ví p99 | Cặp p50 | Cặp p99 | Cặp cao nhất |
|---|---:|---:|---:|---:|---:|---:|---:|
| `4c73c5b` | 2 × 4 | 16 / 16 | 28,944 | 11,201 | 25,741 | 39,114 | 39,114 |
| `4c73c5b` | 8 × 8 | 128 / 128 | 43,595 | 22,834 | 27,113 | 63,875 | 63,875 |
| `4c73c5b` | 32 × 16 | 1.024 / 1.024 | 44,238 | 13,612 | 27,211 | 58,696 | 59,691 |
| `1ad81aa` | 32 × 64 | 4.096 / 4.096 | 95,745 | 26,031 | 16,853 | 112,162 | 115,600 |

**Đúng 5.264/5.264 lần đọc qua bốn lượt.** Ở mức 32 phiên, p99 của cặp là 58,696 ms khi chạy
16 giây và 112,162 ms khi chạy 64 giây. Trung vị giảm. Hai lượt dùng cùng mã đo và cùng gói.
Mỗi thời lượng mới chạy một lần nên chưa thể kết luận xu hướng hay nguyên nhân.

Ở cả hai lượt 32 phiên, sau phần đọc, hai người chơi giữ ghế, gửi lại lệnh giữ chỗ và xác nhận vào bàn
với cùng mã của từng thao tác. Công cụ kiểm tra người thứ hai chưa nhìn thấy lựa chọn của
người thứ nhất, sau đó chơi đến hết ván. Máy chủ trả 29 và 10 VIN. Cả 32 phiên đọc đúng
1.009 VIN cho người 21 và 990 VIN cho người 22, mỗi ví vẫn có 80 XU và không có khoản giữ.

Dot xác nhận `/health` trả HTTP 200, tiến trình Python sở hữu cổng sảnh, năm cổng của mỗi lần
chạy chỉ lắng nghe tại `127.0.0.1`. Công cụ và gói r2 đều thoát mã 0. Cả năm cổng được giải phóng
sau từng lần chạy.

### Giao diện gói đã bàn giao

Máy chủ tải Chromium trả HTTP 403. Playwright 1.65.1 tải được Firefox 159.0 từ nguồn dự phòng
chính thức. Dot chạy [bài trình duyệt](../../../tools/dot/probe.mjs) với `ENGINE=firefox` trên một
phiên mới, thoát 0 sau 10,795 giây. Đạt ghép ghế, chơi Giấy và Đá, kiểm duyệt trò chuyện,
đối chiếu số dư và lịch sử ví, chuyển người chơi ở chiều rộng 390 điểm ảnh. Sảnh trả HTTP 200
ở `/health` và đã nhả năm cổng. Chưa kiểm trên Chromium và WebKit trong đợt này.

## Gói dựng lại từ Git trên Dot

Mốc nguồn `1ad81aa7e7171761ac7aef24898b1e2a071f3f59`. Dot thêm công cụ JDK 25 vào đường
dẫn tìm lệnh của phiên để gọi trình biên dịch. Các bước `:server:services:cell:installDist`,
`build-java.sh`, `build-web.sh` và `pack.py` đều thoát 0. Dot dùng lại đúng 840 tệp nền của
Java, PostgreSQL, NATS và giấy phép từ gói trước. Dịch vụ và giao diện được dựng từ mã Git.

Hai ZIP có cùng tên. Cần đối chiếu mã SHA-256 trước khi dùng kết quả kiểm thử.

| Đầu ra | SHA-256 |
|---|---|
| ZIP đã bàn giao | `a9157734c5dbfe606a297af5e17cc6eedb390810b0b9befc070aa434da24e07c` |
| ZIP mới do Dot dựng | `6efec09817afc52b4b34e83dc56425f61c740279298f55d5c3fcf55c3ed8d86d` |
| Danh mục `SHA256SUMS` mới | `d9c31b49c84f21aea450ca806f59e3202f82ab5115a0824fcbeb6e66297a2ac6` |

Gói mới có 887 tệp khớp danh mục. So với gói trước, 879 tệp giống hệt, sáu tệp đổi nội dung
và hai tệp JavaScript mới thay hai tệp cũ. Dot ghi nhận các thay đổi sau.

- `bzn-journal.jar` có thêm hai tệp SQL cập nhật lược đồ. Các thư viện `bzn-protocol.jar`,
  `cell.jar`, `dot-demo.jar` và `gateway.jar` có lớp Java mới hoặc thay đổi.
- Trang sảnh kiểm vé vào phòng. Mã sinh từ giao thức có `SYSTEM_OP_DIRECTORY_WATCH`.
  Tệp HTML đổi tên tham chiếu đến hai tệp JavaScript.

### Kết quả trên bản mới giải nén

- `run.py --check` và `run.py --self-test` thoát 0. Một ván, phí 1 VIN, không sai lệch,
  giao dịch chờ hoặc tiền giữ. Phiên này dùng dữ liệu mới, chưa kiểm nâng một cơ sở dữ liệu có sẵn.
- `--sessions 32 --seconds 16 --play` thoát 0 sau 17,842 giây. 512 lượt đọc sảnh và 512
  lượt đọc ví đều đúng. P99 sảnh 48,309 ms, ví 25,571 ms. Cặp tính từ lịch gửi có p50
  32,824 ms, p99 58,453 ms và cao nhất 61,818 ms. Sau ván, cả 32 phiên khớp số dư
  1.009 và 990 VIN. Lượt này được tính riêng với 5.264 lần đọc trên gói cũ.
- Một phiên mới chạy `probe.mjs` bằng Firefox 159.0, thoát 0 sau 12,848 giây. Đạt ghép ghế,
  Giấy và Đá, trò chuyện, kiểm sổ ví, số dư và màn hình hẹp.
- Cả hai phiên đều có `/health` trả HTTP 200, đúng tiến trình sở hữu cổng sảnh và chỉ lắng nghe
  trên `127.0.0.1`. Mỗi tiến trình r2 thoát 0 và nhả năm cổng. Cuối đợt còn 0 cổng thử.

## Kiểm tra độc lập

- `python3 run.py --check` và `python3 run.py --self-test` trong gói r2 đều thoát 0.
  Tự kiểm dùng một ván riêng với bốn phòng. Sổ ghi một ván, phí 1 VIN, không có chênh lệch,
  giao dịch chờ, bút toán mất cân đối hay tiền còn ở tài khoản trung gian.
- Ở `4c73c5b`, `bash tools/dot/load.sh --test` đạt 10/10. Một trong hai ca của
  `python3 -B -m unittest discover -s tools/dot` phụ thuộc vào tài khoản hệ thống dùng để
  hạ quyền. Dot tái hiện lỗi trên môi trường tối giản và đạt 2/2 khi bổ sung mục còn thiếu
  trong phiên thử. Mốc `1ad81aa` chỉ sửa ca kiểm, mô phỏng kết quả tra cứu và kiểm cả trường hợp
  từ chối khởi chạy với quyền quản trị. Giữ nguyên cơ chế hạ quyền của gói.
  Dot chạy lại ở môi trường tối giản ban đầu, đạt 3/3 và 10/10, cả hai lệnh thoát 0.
- Ở `4c73c5b`, `pnpm check`, `pnpm typecheck`, `pnpm test` và `pnpm proto:lint` đều thoát 0.
  `./gradlew build` bị dừng sau 200 giây, mã tiến trình −15. Tác vụ cuối được ghi là
  `:server:engine:bzn-core:testClasses`.

### Kiểm tra từ mã nguồn ở `1ad81aa`

Dot dùng JDK 25, Gradle 9.9.3, Node 26.14.0 và pnpm 12.26.0. Đã cài bằng
`pnpm install --frozen-lockfile` và sinh mã bằng `pnpm generate` trước khi kiểm kiểu.

| Lệnh hoặc nhóm kiểm | Mã thoát | Bằng chứng |
|---|---:|---|
| `pnpm check`, `pnpm typecheck` | 0 từng lệnh | Đạt quy chuẩn và kiểu |
| `pnpm test` | 0 | 181 ca đạt trong 29 tệp |
| `pnpm proto:lint`, `pnpm proto:breaking` | 0 từng lệnh | Đối chiếu mặc định với `integration/p0.2`. Giao thức giữ nguyên giữa hai mốc |
| `./gradlew build` | 1 | Dừng tại `:server:engine:bzn-journal:test` sau 31,2 giây. Testcontainers không tìm thấy Docker |
| `./gradlew assemble` | 0 | Dựng thành công sau 16,8 giây |
| Kiểm tra Java độc lập với Docker | 0 | Đạt 9/9 ca kiến trúc và 8/8 ca lõi. Mô-đun `bzn-archetypes` không có ca thử |

## Phạm vi kết luận và quay lui

Kết quả trên Dot áp dụng cho hai tài khoản thử qua hai cổng và những phiên bản đã ghi ở trên.
SG-07 vẫn cần kiểm bền nhiều giờ với tải hỗn hợp và thiết bị thật. K7 vẫn cần đo trên hạ tầng đích.
Không suy ra sức chứa người chơi độc lập hay điều kiện phát hành từ số liệu này.

Khi có sai lệch, dừng đúng tiến trình gói thử, xác nhận đã nhả cổng và giữ kết quả lỗi ngoài Git.
Dùng một bản r2 mới với `run.py --self-test` để kiểm sổ riêng trước khi lặp lại bài nhiều phiên.
Thay đổi lần này chỉ liên quan công cụ kiểm tra và tài liệu, giữ nguyên dịch vụ và dữ liệu vận hành.
