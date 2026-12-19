# Nhip Engine · Phòng dùng chung và sự kiện sảnh

Ngày 19/12/2026 · [Lộ trình](../tasks/NHIP-ENGINE.md) · [Bộ tiêu chí A–H](../tasks/SOCIAL-GAME-EXTRACTION.md) · [Kiến trúc](../architecture/overview.md)

Mốc trước đợt 2 là `f4a12bd`. Máy chủ và vòng đo nhiều phòng dùng mã `131cb4f`. Ứng dụng tại `e482b43` có thêm giới hạn đọc sảnh theo 0081. Các thay đổi nằm trên nhánh tích hợp. Toàn bộ dữ liệu trong biên bản là dữ liệu thử cục bộ. Không phát hành lên môi trường người dùng.

## Trình diễn

1. Từ giao diện Gián Điệp, tạo phòng công khai. Trên thẻ khác, quan sát chủ và số ghế rồi tham gia. Thử lại bằng vé riêng. Ứng dụng nhận ghế qua một yêu cầu cấp phòng, sau đó đăng ký và đọc lại để xác minh tư cách thành viên.
2. Từ [bộ công cụ](../../ENGINE-SDK.md#mẫu-nối-từ-dùng-lại-phòng-có-chủ), chạy mẫu Nối Từ với hai hoặc bốn người. Thử “cay xanh” rồi “cây xanh”, chuyển cổng, nối tiếp hoặc chờ hết 30 giây. Điều kiện mở ván lấy từ máy chủ. Hai trò dùng chung chức năng phòng và bộ đếm chờ chủ.
3. Quan sát phòng công khai trên hai cổng. Thay đổi ở trò khác và phòng riêng không gửi thông tin đến nhóm đang xem. Khi mất kết nối, thẻ tải lại danh sách sau khi đăng ký trên cổng mới.

## Những gì đã kiểm

| Việc | Bằng chứng | Phạm vi kết luận |
|---|---|---|
| SG-01, SG-06 | [Dấu đối chứng luật 5](../../../server/games/spy/src/test/java/bzn/games/spy/SpyReferenceTest.java) trên bàn 3, 5, 6, 7, 9, 10, 12 người. [Hàm dùng chung và dữ liệu v5](../../../server/games/spy/src/test/java/bzn/games/spy/SocialTurnsTest.java) | 18 ca kiểm luật. Giữ nguyên dấu đối chứng khi nâng gói lên 6, gồm góc nhìn theo người, quyền thoại, hạn, kết quả và điểm. Nạp bản lưu v5 còn phiếu và chốt đúng kết quả. Không thay định dạng công khai |
| SG-02, SG-03 | [Thư viện phòng](../../../client/packages/social-room/src/index.ts), [ca kiểm phiên](../../../client/packages/social-room/test/), kịch bản Gián Điệp trên trình duyệt | Danh mục, lời mời, ghế, phòng chờ, quản lý, đồng hồ, trò chuyện, thoại và nhắc lượt tách khỏi luật. Chromium kiểm bàn phím, 360 và 390 điểm ảnh, tắt micrô, mất quyền và nối lại với thiết bị âm thanh giả lập. Firefox và WebKit kiểm sảnh, tin nhắn, chủ phòng, khán giả, phiếu và vé riêng |
| SG-04 | [Kiểm cấu hình](../../ENGINE-MODULES.md), `RoomCatalogTest` và `RoomView.profile` | Chặn sai phiên bản, thiếu gói và mã băm không khớp khi bật kiểm. Mã băm bao phủ tài nguyên trong gói. Chưa cách ly mã bên thứ ba |
| SG-05, nhóm A | [Hai cổng và ghế cuối](../../../client/packages/spy/engine/entry.test.ts), [quyết định 0079](../architecture/decisions/0079-social-entry.md) | Một mã yêu cầu tạo đúng một nhóm. Từ chối nội dung đổi, yêu cầu hết hạn và biên nhận nhóm cũ. Hai người tranh ghế cuối, một người được ngồi, người kia giữ vé để vào khi có chỗ. Mất kết nối trước khi đăng ký vẫn nhận lại được ghế |
| Nhóm B–D | [Máy chủ Gián Điệp](../../../client/packages/spy/engine/spy.test.ts), [trình duyệt](../../../client/packages/spy/browser/spy.spec.ts) | Sáu ca máy chủ qua hai cổng. Đổi chủ sau 45 giây và vô hiệu vé cũ, loại người phải mất quyền thoại, đủ phiếu, sửa và rút phiếu, khán giả không nhận vai, phát lại. Bàn 12 người đã kiểm luật và kết quả. Chưa đo đồng thời 12 micrô thật |
| Nhóm E | [Nâng dữ liệu và cắt kết nối](../../../server/services/cell/src/test/java/bzn/cell/HostedEntryRecoveryTest.java) | Nâng dữ liệu thử từ V29 lên V31 hai lần, giữ phòng cũ. Ngắt PostgreSQL trước và sau khi ghi phòng, rồi ngắt trước và sau khi ghi lượt. Tạo lại bộ xử lý và đổi thế hệ chủ. Không có lượt thứ hai, đổi tư cách thành viên hay dời hạn. Kiểm dọn biên nhận và giữ tín hiệu khi trạng thái thay đổi rồi quay về như cũ |
| SG-07, nhóm F | [Gói luật ngoài](../../../tools/sdk/example/WordChainModule.java), [bàn thử](../../../client/packages/social-room/example/word-chain.ts), [trình duyệt](../../../client/packages/social-room/browser/word-chain.spec.ts) | Hai, bốn người qua hai cổng. Mời, trò chuyện, sai dấu, lặp từ, hết hạn, đổi cổng, gửi lặp, hết từ và từ điển mới. Ván cũ giữ bảy từ, ván mới được dùng thêm “trời mưa”. Không công bố trò trong sảnh thật |
| Nhóm G | [Ví và phòng](../../../client/packages/net/test-integration/), đối chiếu đồng thời với Nối Từ | 12 ca tích hợp ở năm tệp. Chơi vui không đổi sổ. Cùng tài khoản gửi lệnh 100 đơn vị thử trên bàn khác trong lúc nối từ, kiểm đúng một khoản giữ và số dư còn 900. Bài ví hỗn hợp hoàn tất 72 trên 72 lệnh, 247 bút toán, không lệch sổ hoặc tồn đọng |
| Nhóm H | [So ảnh đêm giả lập](../../../client/packages/spy/test/night-contract.test.ts) | Có bộ phát hiện khác biệt cho hai ảnh giả lập. Phiếu v5 công khai số lượt gửi. Chưa có cơ chế đêm kín thực, không bật trò cần quyền theo phe |

## Danh mục theo nhóm

[Quyết định 0080](../architecture/decisions/0080-directory-watch.md) dùng một ứng dụng chung, một nhóm theo mã trò cho mỗi kết nối đang xem sảnh. Một tín hiệu chỉ chứa mã trò. Ứng dụng đọc lại qua cùng truy vấn có lọc quyền. Không dùng tên nhóm làm ranh giới bảo mật. Giữ cơ chế đọc định kỳ khi cổng cũ chưa hỗ trợ.

[Đối chứng 30 giây](../../../client/packages/net/test-integration/directory-measure.it.ts) cho hai người cùng theo dõi một phòng trên cổng B. Trên cổng A, khách ngồi vào giây 1, sẵn sàng ở giây 10 và rời vào giây 15. Người đọc định kỳ tải lúc bắt đầu và mỗi 6 giây. Người đăng ký tải lúc bắt đầu, sau mỗi tín hiệu đã gom 100 ms và đối chiếu tại giây 30. Tính cả yêu cầu đăng ký và hủy. Chỉ đếm khung giao thức danh mục, loại phần bao truyền tải, xác thực và giữ kết nối.

| Chỉ số quan sát | Đọc định kỳ | Theo dõi nhóm |
|---|---:|---:|
| Yêu cầu qua cổng | 6 | 6 |
| Lượt đọc trang | 6 | 4 |
| Byte cả hai chiều | 432 | 336 |
| Từ khi khách vào đến khi thấy hai ghế (ms) | 5.010 | 576,8 |
| Từ khi khách rời đến khi thấy một ghế (ms) | 3.012 | 132,2 |

Tín hiệu đúng hai lần. Sẵn sàng không làm đổi danh sách. [Thử hai nhóm](../../../client/packages/net/test-integration/directory.it.ts) xác nhận cổng chỉ gửi cho người còn đăng ký, chặn mã sai và nối lại bằng ảnh mới. Trong bài đối chứng, hai tín hiệu không đồng thời với chu kỳ đọc của người còn lại. Số trang là số lệnh đọc ở ứng dụng. Không dùng số này để suy ra tổng truy vấn PostgreSQL, vì máy chủ còn gộp yêu cầu và cập nhật cờ thay đổi. Hai mẫu trễ không đủ để ước lượng p99 (mức trễ mà 99% mẫu không vượt).

Phát hiện lúc thử Firefox có trường hợp phòng cũ còn hiện sau khi mọi người đã rời. Cơ chế so hai lần quét có thể mất trạng thái trung gian. V31 giữ cờ ngay khi trạng thái đổi và chỉ xóa khi đã gửi thành công. Bổ sung ca đổi ngược hai lần giữa hai lần quét và kiểm phòng riêng. Chạy lại sảnh và vé trên cả ba trình duyệt đạt 6 trên 6.

### Khi nhiều phòng cùng thay đổi

[Bài đo mở rộng](../../../client/packages/net/test-integration/directory-measure.it.ts) dùng 16 chủ và 16 khách trên cổng A. Ba người trên cổng B cùng quan sát trong 72 giây. Cứ 520 mili giây một khách ngồi hoặc rời ghế, luân phiên 16 phòng trong tám vòng. Một phòng thay đổi sau mỗi 8,32 giây. Tính từ khi bắt đầu thao tác đến lần đầu thấy số ghế tương ứng. Không bỏ mẫu chậm. Mỗi cách phải quan sát đủ 128 thay đổi. Với 128 mẫu xếp tăng dần, p99 là mẫu thứ 127.

| Cách cập nhật trong lần kiểm bản 0.1.0-dev.10 | Thấy đúng | Đọc trang | Yêu cầu | Byte hai chiều | Trung vị (ms) | p99 (ms) |
|---|---:|---:|---:|---:|---:|---:|
| Đọc mỗi 6 giây | 128/128 | 13 | 13 | 12.415 | 3.014,90 | 5.912,5 |
| Đọc sau 100 mili giây mỗi khi có tin | 128/128 | 129 | 131 | 124.441 | 288,95 | 604,4 |
| [Giới hạn khoảng cách hai giây](../architecture/decisions/0081-directory-bursts.md) | 128/128 | 36 | 38 | 35.562 | 1.020,90 | 2.014,9 |

Hai người theo dõi đều nhận 128 tín hiệu. Máy chủ ghi nhận tổng cộng 178 yêu cầu đọc trang và 176 truy vấn trang. Số truy vấn là tổng của cả ba người do máy chủ có thể gộp yêu cầu. Lần thăm dò trước khi đưa vào thư viện có 13, 129, 35 lần đọc và 175 truy vấn trên 177 yêu cầu. Không dùng kết quả để tính số truy vấn kiểm quyền hoặc chi phí ghi cờ.

Mức hai giây giảm 72,1% số lần đọc so với xử lý từng tin. Đổi lại, p99 tăng khoảng 1,41 giây. So với đọc định kỳ, cách này cần thêm 23 lượt đọc và giảm p99 khoảng 3,90 giây. Giữ mốc 100 mili giây cho tin đầu tiên, giới hạn các lần kế tiếp khi tin đến dồn. Người dùng có thể chủ động làm mới. Chỉ máy chủ có quyền xác nhận chỗ ngồi. Khi một ghế thay đổi liên tiếp trong thời gian chờ, sảnh chỉ cần hiển thị trạng thái mới nhất.

## Từ mở phòng đến vào ván

[Phép thử bắt cặp](../../../client/packages/spy/engine/reference.test.ts) dùng hai cổng, ba người chơi, một khán giả và một thiết bị nữa của cùng người chơi. Tính từ trước khi chủ tạo phòng đến khi chủ nhận kết quả bắt đầu. Đếm riêng lệnh `ROOM_CONTROL`, gồm kiểm lại trạng thái sau đăng ký. Đo cả hai đường trên cùng cụm, 12 cặp với thứ tự luân phiên, giữ cả lượt khởi động.

| Cách vào | Số lệnh điều khiển mỗi ván | Trung vị (ms) | Nhỏ nhất đến lớn nhất (ms) |
|---|---:|---:|---:|
| Tạo hoặc vào, sau đó chọn ghế | 16 | 104,59 | 90,13–305,23 |
| Cấp phòng và ghế cùng giao dịch | 13 | 91,74 | 81,08–183,74 |

Bớt 3 lệnh trên 16, tương đương 18,75%. Đường mới nhanh hơn trong 9 trên 12 cặp. Hai phép thử ngắn trước đó cho kết luận trái chiều về thời gian, lần lượt 152,67 so với 142,31 ms và 146,04 so với 180,91 ms. Vì vậy dùng số lệnh làm kết quả ổn định của thay đổi. Chưa đủ dữ liệu để ước tính độ trễ đuôi của luồng tạo phòng.

## Vòng đo nhiều phòng

Dùng lại [bài đợt 1](NHIP-ENGINE-2026-12-19.md) với 8 phòng, 32 người, 8 lượt mỗi người, 2 nút và một làn xử lý ví. Ba lần phát tối đa rồi ba lần theo lịch. Bài này đo đường xử lý tiền thử, sảnh và tin nhắn. Số liệu riêng của Nối Từ và sảnh đăng ký nằm ở các mục khác.

```bash
ss -ltnp
export JAVA_TOOL_OPTIONS="-XX:ActiveProcessorCount=2 -XX:TieredStopAtLevel=1 -Dorg.gradle.workers.max=2"
taskset --cpu-list 2 python3 -B tools/bench/engine-local/loop.py \
  --rooms 8 --players 32 --turns 8 --nodes 2 --lanes 1 --repeat 3 --rates 60
```

| Lượt | Chế độ | Lệnh/giây thực đo | p99 từ lịch (ms) | Trong hạn | Truy vấn trang | Truy vấn quyền |
|---|---|---:|---:|---:|---:|---:|
| 1 | Tối đa | 423,20 | 145,90 | 256/256 | 25 | 385 |
| 2 | Tối đa | 338,90 | 186,31 | 256/256 | 25 | 358 |
| 3 | Tối đa | 425,31 | 139,16 | 256/256 | 26 | 372 |
| 4 | 60 mỗi giây | 60,02 | 43,91 | 256/256 | 32 | 480 |
| 5 | 60 mỗi giây | 60,05 | 56,48 | 256/256 | 30 | 462 |
| 6 | 60 mỗi giây | 60,05 | 47,60 | 256/256 | 31 | 469 |

Sáu lượt đạt kiểm tự động, hai nút thực sự giữ phòng. Tổng 1.536 lệnh chính, 48 lần gửi lặp, 384 lần nhận tin, 5.376 bút toán. Không từ chối, không ghi trùng, không lệch sổ, không còn khoản giữ hoặc hàng chờ. Dọn tài nguyên và kiểm lại danh sách dịch vụ thử.

Ở 60 lệnh mỗi giây, trung vị p99 là 47,60 ms, mốc đợt 1 là 47,55 ms. Trung vị số truy vấn trang là 31 so với 32 và truy vấn quyền là 469 so với 481. Cả ba lượt vượt điều kiện 98% đúng hạn và p99 tối đa 250 ms. Mức phát tối đa thấp nhất là 338,90 lệnh mỗi giây, giảm 15,38% so với 400,52 ở đợt 1. Số lượt và tải nền trên máy cá nhân khác nhau. Chưa thể kết luận nguyên nhân hay dùng số này làm sức tải cam kết.

## Kiểm tra bản tích hợp

- Chạy `pnpm generate`, `pnpm check`, `pnpm typecheck`, `pnpm test`, `pnpm proto:lint` và `pnpm proto:breaking`. Kiểm thêm tương thích với giao thức tại `f4a12bd`. Cả 181 ca TypeScript đều đạt. Có 21 ca Python cho vòng đo, Dot và quy trình Agile.
- `./gradlew build` thành công. Kết quả 76 bộ kiểm Java có 356 ca, không bỏ qua, không lỗi. Gradle dùng lại một phần kết quả đã lưu. Chạy riêng phép phát lại với hạt giống 5 cho 8.359 bước, không phát hiện vi phạm.
- Trên bản có V31, chạy lại hai ca Nối Từ trong trình duyệt, một ca tranh ghế và 12 ca tích hợp về phòng và ví. Sau khi giới hạn lượt đọc, kiểm lại sáu ca sảnh, vé và hai ca Nối Từ. Tất cả đều đạt. Số dịch vụ Docker và danh sách định danh đang chạy trở về đúng mốc trước phiên.
- Giải nén bộ công cụ `0.1.0-dev.10` ngoài kho, đối chiếu mã băm của 26 tệp, biên dịch mẫu máy chủ, cài thư viện ứng dụng ngoại tuyến, kiểm kiểu và chạy ví dụ. Gói Dot r2 và bộ công cụ đợt 1 giữ nguyên để đối chiếu.

## Cách kiểm lại

Dùng JDK 25, công cụ theo ma trận dự án, Docker, Chromium, Firefox và WebKit của Playwright. Kiểm cổng đang lắng nghe trước mỗi nhóm. Chỉ dùng dịch vụ thử trên loopback. Chạy đo tải riêng khi máy đã hạ nhiệt.

```bash
ss -ltnp
pnpm install --offline --frozen-lockfile
pnpm generate
pnpm check
pnpm typecheck
pnpm test
pnpm proto:lint
pnpm proto:breaking
python3 -B -m unittest discover -s tools/bench/engine-local
python3 -B -m unittest discover -s tools/dot
python3 -B -m unittest discover -s .codex/skills/agile-software-delivery/scripts
pnpm exec buf breaking protocol --against ".git#ref=$(git rev-parse f4a12bd),subdir=protocol"
BZN_DST_SEED=5 BZN_DST_BUG=NONE ./gradlew :server:engine:bzn-cluster:test --rerun --max-workers=2
BZN_DST_SEED=5 BZN_DST_BUG=NONE BZN_P1_RTP=1 ./gradlew build --max-workers=2
ss -ltnp
pnpm --filter @bzn/social-room test:sample
pnpm --dir client/packages/spy exec vitest run engine --no-file-parallelism --hookTimeout=300000 --testTimeout=130000
pnpm --dir client/packages/net exec vitest run -c vitest.integration.config.ts \
  ./test-integration/{directory,directory-measure,hosted-rooms,round-slice,competition,table,wallet-journal}.it.ts
ss -ltnp
pnpm --dir client/packages/spy build:trial
pnpm --dir client/packages/spy exec playwright test -g 'sảnh công khai, chọn phòng|phòng riêng, mã không đủ'
python3 -B tools/sdk/pack.py 0.1.0-dev.10
```

## Nghiệm thu và cải tiến

- **Sản phẩm** · Mẫu chứng minh trò thứ hai dùng được khung phòng chung. Nhà phát triển nhận gói luật ngoài, giao diện mẫu và chín thư viện ứng dụng. Cần tiếp tục kiểm môi trường thật trước khi cân nhắc mở cho người dùng.
- **Vận hành** · Dùng thứ tự nâng và hoàn tác ở 0079, 0080, 0081. V31 bổ sung cờ và số ghế phục vụ danh mục. V30 giữ biên nhận ngắn hạn. Không đổi định danh tiền, không chuyển tài khoản, không bật ví trên sảnh công khai. Khi cần quay về cách cũ, giữ lược đồ và gói luật đọc được dữ liệu hiện tại. Ngừng đăng ký mới và trở về đọc định kỳ.
- **Kiểm thử** · Chưa chứng minh đầy đủ mọi tổ hợp A–G trên hạ tầng đích, gồm dừng hẳn tiến trình đang ghi sát hạn, thử thoại trên thiết bị thật và tải bền. Trước SG-08, cần so toàn bộ tín hiệu, lịch sử, phát lại và quyền của hai thiết bị ở pha kín. Chưa cấp quyền cho trò có hành động đêm hoặc kênh phe riêng.
- **Cải tiến cho vòng sau** · Người phụ trách kiểm thử cần đo chi phí truy vấn tại nơi ghi và p99 từ ít nhất ba lượt tải ổn định trên máy tách biệt. Tăng số người xem đồng thời và thử mất thông báo kéo dài để đo thời gian đồng bộ lại. Đối chiếu với chi phí đọc của 16 phòng trước khi tăng tải.
