# Nhip Engine · Kết quả đợt 1 ngày 19/12/2026

[Phạm vi và tiêu chí](../tasks/NHIP-ENGINE.md) · [Kiến trúc đích](../architecture/overview.md) · [Các nhánh](../changes/branch-register.md) · [Việc còn mở](../tasks/current.md)

**Kết luận trên máy thử.** Người vận hành có thể đổi tên hai loại tiền mà vẫn giữ nguyên mã giao dịch. Người chơi Gián Điệp chỉ cần tải các phòng công khai có chủ của trò. Nhà phát triển có thể nạp mẫu Nối Từ từ gói độc lập. Chưa đưa bản này vào sảnh đang vận hành hay hệ thống tiền thật.

Mốc bàn giao là `5abf4bb`. Bản tích hợp `5f361ba` gồm mã chạy, bộ công cụ và mẫu theo lượt. Bản `13abd91` bổ sung cách truyền nhãn trong trình chạy Dot và phép kiểm cho bản giải nén. Bản `4a1a6c4` bổ sung kiểm cài bộ công cụ độc lập. Ba bản tích hợp dùng cùng mã dịch vụ cho vòng đo.

## Kết quả theo mục tiêu

| Việc | Bằng chứng | Giới hạn và cách quay lui |
|---|---|---|
| NH-01 · Nhận diện | [Quyết định 0077](../architecture/decisions/0077-nhip-engine.md), tên dự án, sảnh thử và Dot đều dùng Nhip Engine. Đã xác nhận quyền quản trị kho riêng và danh tính tạo, ghi thay đổi khi bỏ cấu hình Git toàn máy | Giữ tên kỹ thuật, đường dẫn dữ liệu và lịch sử. Có thể dùng lại bản thử trước. Mật Hội vẫn là tên sảnh riêng |
| NH-02 · [Danh mục tiền](../../CURRENCIES.md) | Thử nhãn mặc định và Vàng, Ngọc, đảo thứ tự mã, tiếng Việt và Anh. Bộ kiểm từ chối mã lạ, thiếu mã và nhãn trùng. Kiểm số tiền ở thẻ ví, bàn, hũ và lịch sử | Hai mã 1 và 2, cùng đơn vị sổ. Bỏ biến cấu hình và khởi động lại đồng bộ các nút phục vụ sảnh. Không chuyển đổi dữ liệu |
| NH-03 · Phòng công khai | So danh mục chung và lọc theo trò với PostgreSQL và NATS. Tách hai nhóm dùng cùng con trỏ trang. Kiểm mã sai, đổi tài khoản, phòng riêng và chuyển phòng sang riêng | Bản cũ vẫn đọc danh mục chung. Bản mới kiểm lại trò và quyền hiển thị cả khi máy chủ bỏ qua bộ lọc. Có thể bỏ trường lọc và dùng lại đường đọc cũ |
| NH-04 · Vòng đo | Đối chiếu lệnh, gửi lặp, giao tin, sổ và độ trễ theo lịch ở hai nút. Xem bảng đo bên dưới | Dữ liệu thử mới mỗi lượt. Không đổi cấu hình vận hành. K7 vẫn mở |
| SG-01 · Một phần [mẫu theo lượt](../../ENGINE-SDK.md#mẫu-nối-từ-dùng-lại-phòng-có-chủ) | Kiểm luật với 2 và 4 người, sai lượt, sai dấu, từ lặp, hết giờ và nạp lại. Gói ngoài chạy phòng riêng hai người, mời, xác nhận ghế, gửi tin, bắt đầu và chuyển lượt. Gửi lại cùng mã lệnh chỉ chuyển một lần | Phòng thử không dùng ví. Chưa đưa Nối Từ vào danh mục công khai. Có thể gỡ gói khi phòng thử trống |

Kho GitHub riêng đã liên kết qua `origin`. Lịch sử trước đợt này gồm 269 bản ghi dùng địa chỉ tác giả chưa ẩn. Đã rà soát sơ bộ tên tệp và một số mẫu dữ liệu nhạy cảm. Trước lần đưa mã lên GitHub cần xác nhận phạm vi lịch sử và nhánh mặc định theo quy trình bàn giao. Giữ nguyên lịch sử, nhánh chính và các thẻ phiên bản hiện có.

## Trình diễn và đối chiếu

- **Sảnh có ví thử.** Chơi 10 đơn vị mã 1 rồi tải lại khi còn khoản giữ. Màn hình vẫn hiện 990 khả dụng, giữ 10. Chuyển sang tiếng Anh và chơi trò thứ hai. Mã 1 còn 982 khả dụng. Mã 2 vẫn có 80 và lịch sử chỉ có khoản mở ví `+80 N`. Sổ còn đúng một khoản giữ 10, không có lỗi.
- **Gói Dot cho Linux x86-64.** [Hướng dẫn dựng và kiểm](../../../tools/dot/README.md). Bản r2 khớp mã SHA-256 của 887 tệp. Bốn phòng, hai người chơi, hai lần gửi cùng lệnh ký quỹ. Kết thúc một ván với 1.009 và 990, phí 1, không chênh lệch, tồn đọng hay tiền treo. Thử trình duyệt với cả hai cấu hình nhãn, kiểm nguồn truy cập, kiểm duyệt tin và màn hình hẹp. Kiểm môi trường khi hạ quyền bằng tiến trình mô phỏng.
- **Bộ công cụ phát triển.** Khi giải nén bên ngoài kho, bản thử đầu chọn nhầm pnpm 9 và không cài được theo tệp khóa. Gói `0.1.0-dev.7` ghi rõ pnpm 12.26.0, đã kiểm mã băm, cài ngoại tuyến theo tệp khóa và chạy ví dụ Java, TypeScript từ tệp bàn giao. Đã sửa thiếu tệp thu âm khi cài thư viện thoại rời. Kiểm gọi hai chiều qua WebSocket trên Chromium với nguồn âm giả lập. Còn cần thiết bị thật trước khi phát hành tính năng thoại.

## Sảnh trộn nhiều trò

[Phép thử máy chủ](../../../server/services/cell/src/test/java/bzn/cell/LobbyRoutesTest.java) tạo 155 phòng xen kẽ hai trò. Phòng 2 có chủ và chỉ nhận khách mời. Phòng 4 chưa có chủ. Mỗi trang tối đa 50 phòng. Đọc tuần tự và xen kẽ năm lần mỗi cách trên cùng dữ liệu sau lượt khởi động.

| Cách lấy phòng | Phòng trả về | Yêu cầu | Truy vấn trang | Byte nội dung Protobuf | Trung vị một lượt đọc |
|---|---:|---:|---:|---:|---:|
| Danh mục chung | 154 | 4 | 4 | 7.124 | 67,88 ms |
| Chỉ phòng công khai có chủ của Gián Điệp | 75 | 2 | 2 | 3.166 | 32,29 ms |

Cùng mục tiêu tìm 75 phòng, bộ lọc máy chủ bớt hai lần đọc trang và 3.958 byte dữ liệu phản hồi trước khi đóng khung truyền. Thời gian gồm cả kiểm tra từng trang ở bài thử riêng trên nhánh NH-03. Thời gian trong bộ dựng đầy đủ lần lượt là 81,30 và 42,95 ms. Hai đường đọc trả về tập dữ liệu khác nhau. Cần đo ở lưu lượng thực trước khi ước tính mức tiết kiệm cho toàn sảnh. Ứng dụng vẫn làm mới định kỳ.

## Vòng đo hai nút

Mỗi lượt có 8 phòng, 32 người, 8 hành động mỗi người và một làn ghi ví. Dùng hai cổng WebSocket, dữ liệu tạm và cùng giới hạn CPU cho hai bản. Mỗi bản chạy hai lần mỗi chế độ trong vòng đầu, sau đó ba cặp đo bổ sung theo thứ tự mới–cũ, cũ–mới, mới–cũ. Không chạy phép dựng hoặc bài thử tải khác cùng lúc. Hai cấu hình thăm dò ban đầu bị loại toàn bộ vì máy hạ xung do nhiệt.

Từ gốc kho tại mỗi mốc, theo [cách chuẩn bị](../../../tools/bench/engine-local/README.md), chạy trên máy có bộ xử lý logic số 2. Dùng `--repeat 1` cho từng lần trong cặp bổ sung.

```bash
ss -ltnp
export JAVA_TOOL_OPTIONS="-XX:ActiveProcessorCount=2 -XX:TieredStopAtLevel=1 -Dorg.gradle.workers.max=2"
taskset --cpu-list 2 python3 -B tools/bench/engine-local/loop.py \
  --rooms 8 --players 32 --turns 8 --nodes 2 --lanes 1 --repeat 2 --rates 60
```

Tính p99 từ thời điểm dự kiến phát lệnh, tức độ trễ mà 99% mẫu không vượt. Mức 60 lệnh mỗi giây yêu cầu ít nhất 98% hành động hoàn tất trong cửa sổ và p99 tối đa 250 ms trong từng lượt. Chế độ phát tối đa gửi lệnh tiếp sau khi nhận phản hồi.

| Mốc | Phát tối đa, mức thấp nhất (lệnh/giây) | Phát tối đa, p99 cao nhất (ms) | Theo lịch, trung vị của các p99 (ms) | Theo lịch, p99 cao nhất (ms) | Ít nhất trong cửa sổ |
|---|---:|---:|---:|---:|---:|
| Bàn giao | 367,26 | 184,77 | 52,33 | 69,42 | 255/256 |
| Tích hợp | 400,52 | 162,28 | 47,55 | 92,38 | 255/256 |

Cả 20 lượt hợp lệ đều có hai nút thực sự giữ phòng và chuyển lệnh giữa hai nút. Mỗi lượt chốt 256 hành động, thử gửi lại 8 lệnh, nhận đủ 64 tin và đối chiếu 896 bút toán. Không có lệnh bị từ chối, bút toán mất cân đối hay giao dịch tồn cuối bài. Ở mức 60 lệnh mỗi giây, mỗi bản hoàn tất ít nhất 255/256 hành động trong cửa sổ (99,61%) và 256/256 khi kết thúc.

Năm giá trị p99 theo lịch của bản bàn giao lần lượt là 61,67 · 52,33 · 69,42 · 46,37 · 46,25 ms. Bản tích hợp tương ứng là 92,38 · 47,55 · 50,58 · 44,21 · 45,44 ms. Trung vị thấp hơn nhưng lượt chậm nhất cao hơn ở bản tích hợp. Trung vị số truy vấn trang là 32 ở cả hai bản và số truy vấn quyền lần lượt là 461 và 481. Với năm lần đo ngắn trên máy phát triển, chưa đủ căn cứ kết luận tốc độ thay đổi ổn định hoặc ước tính sức tải khi triển khai. Phép đo nhiều phòng dùng danh mục chung. Hiệu quả của lọc theo trò được kiểm riêng ở bảng sảnh.

## Kiểm tra và quyết định sau đợt 1

| Phạm vi | Kết quả |
|---|---|
| Dựng máy chủ | `./gradlew build` đạt. Bộ mặc định có 348 ca đạt. Bật thêm mô phỏng bằng `BZN_P1_RTP=1 ./gradlew build` cho kết quả 349 ca đạt, không bỏ qua ca nào. Gradle dùng lại kết quả đã lưu cho một số tác vụ, gồm mô phỏng dài |
| Ứng dụng | `pnpm check`, `pnpm typecheck` và `pnpm test` đạt, 172 ca kiểm |
| Giao thức | `pnpm proto:lint`, `pnpm proto:breaking` đạt. So bổ sung trực tiếp với `5abf4bb` để kiểm thay đổi cộng thêm ở cả yêu cầu và phản hồi sảnh |
| Sảnh và trình duyệt | Ca tích hợp sảnh đạt. 9 ca ví và 6 ca sảnh Gián Điệp trên Chromium, Firefox và WebKit đạt. Một ca thoại hai chiều trên Chromium và hai phiên Dot trên Chromium đạt |
| Công cụ | 12 ca bộ đo, 7 ca kỹ năng Agile và 2 ca môi trường Dot đạt |

Để kiểm lại các ca tích hợp theo đợt, chuẩn bị công cụ theo [hướng dẫn dự án](../../../README.md), bật Docker cục bộ và cài ba trình duyệt Playwright. Chạy riêng bộ đo bên trên sau khi các tiến trình kiểm tra đã dừng.

```bash
ss -ltnp
pnpm generate
pnpm exec buf breaking protocol --against ".git#ref=$(git rev-parse 5abf4bb),subdir=protocol"
pnpm --dir client/packages/net exec vitest run -c vitest.integration.config.ts test-integration/lobby.it.ts
pnpm --dir client/packages/web-check exec playwright test room-wallet
pnpm --dir client/packages/spy build:trial
pnpm --dir client/packages/spy exec playwright test -g 'sảnh công khai|phòng riêng, mã'
BZN_VOICE_SOCKET=1 pnpm --dir client/packages/spy exec playwright test --project chromium -g 'gọi hai chiều'
python3 -B -m unittest discover -s tools/dot
python3 -B -m unittest discover -s tools/bench/engine-local
python3 -B tools/sdk/pack.py 0.1.0-dev.7
```

**Quyết định.** Giữ Java 25 và cơ chế xử lý tuần tự của phòng. Tiếp tục [SG-01](../tasks/SOCIAL-GAME-EXTRACTION.md) bằng bộ hành vi chuẩn Gián Điệp luật 5 và tình huống đêm kín. Tách việc đăng ký sự kiện theo nhóm và quyết định về không gian ứng dụng sang NH-05 và NH-06. Chỉ xét phát hành khi có đủ [bằng chứng trên hạ tầng đích](../../ENGINE-QUALIFICATION.md).

**Điều chỉnh cho chu kỳ tới.** Trình đóng gói đã tự giải nén và kiểm bản cài ngoài kho trước khi xuất tệp. Nhóm kiểm thử sẽ chạy bước này ở mỗi lần đổi bộ công cụ. Tiêu chí là mọi bản ứng viên đều nạp được ba gói luật, chạy ví dụ ứng dụng và giữ đủ tệp thu âm trong thư mục sạch.
