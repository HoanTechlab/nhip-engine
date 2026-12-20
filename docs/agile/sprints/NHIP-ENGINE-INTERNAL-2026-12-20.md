# Nhip Engine trên máy hai CPU ảo

Ngày 20/12/2026 · [Lộ trình](../tasks/NHIP-ENGINE.md) · [Điều kiện của SG-07](../tasks/SOCIAL-GAME-EXTRACTION.md) · [Đợt đo cục bộ](NHIP-ENGINE-RECOVERY-2026-12-20.md)

## Cụm kiểm thử

Máy có hai CPU ảo, 3,8 GiB RAM, không dùng bộ nhớ hoán đổi và đang phục vụ một ứng dụng khác. Cụm dựa trên `9431367` và bản sửa biệt danh ở nhánh `ops/nhip-internal-dev`. Máy chủ dùng Java 25, PostgreSQL 18.7 và NATS 2.15.3. Sảnh Mật Hội và Gián Điệp chỉ nhận kết nối nội bộ qua đường hầm SSH. Có 16 phòng, mỗi phòng 12 ghế. Đây là số ghế được cấu hình. Chưa có phép thử 192 người chơi Gián Điệp đồng thời.

Bản triển khai dùng [mẫu sảnh](../../../deploy/game-hub/README.md) với cổng riêng, chứng chỉ thử tự ký và khóa mới. Dịch vụ định danh và cổng kết nối có giới hạn vùng nhớ Java 192 MiB mỗi tiến trình, dịch vụ phòng 288 MiB. Đây là giới hạn vùng nhớ cấp phát cho đối tượng Java. Tiến trình còn dùng bộ nhớ ngoài vùng này. Kho định danh áp dụng 6 bản cập nhật, kho phòng áp dụng 31 bản. Cả 16 phòng dùng luật Gián Điệp phiên bản 6.

Khi các trình duyệt đã ngắt kết nối và không còn ván đang chơi, nhóm bảy dịch vụ Nhip dùng khoảng 512 MiB theo bộ đếm bộ nhớ của hệ điều hành, bao gồm phần bộ nhớ đệm được tính cho nhóm. Trong 45 giây, tổng thời gian xử lý tương đương 14,3% của một CPU ảo. Máy còn khoảng 2,27 GiB RAM khả dụng. Lúc đo vẫn có ghế đang chờ hết hạn.

## Kiểm tra qua trình duyệt

Khi phản hồi tạo khách đến chậm, giao diện từng ghi đè tên đã nhập bằng tên mặc định. Đã tái hiện bằng cách nhập tên trong lúc giữ yêu cầu tạo khách. [Bản sửa](../../../client/packages/spy/src/main.ts) chỉ điền giá trị khởi tạo khi ô vẫn chứa tên mặc định. Có [bài kiểm tra hồi quy](../../../client/packages/spy/browser/public.spec.ts) cho tình huống này.

Sau khi các tác vụ tạo mạng thử trên máy chạy trình duyệt kết thúc, Chromium vượt cả sáu kịch bản qua SSH. Các bài gồm giữ biệt danh, phòng công khai và chat, vé mời phòng riêng, ván sáu người có Mr. White, ván ba người chuyển chủ phòng và thoại ba máy giả lập. Cổng web trả 200 cho phiên đúng nguồn và 403 cho nguồn khác.

## Phép đo tải

Mỗi lượt chạy [bài kiểm tra tích hợp](../../../client/packages/net/test-integration/engine-soak.it.ts) với [mẫu Nối Từ](../../../client/packages/net/test-integration/support/word-chain-soak.ts) và [bộ đối soát](../../../tools/bench/engine-local/soak.py). Bộ tạo tải và cụm thử chạy cùng máy với bản triển khai, sử dụng cơ sở dữ liệu cùng hệ thống truyền tin riêng cho từng lượt. Cụm thử nạp sẵn các gói được dựng từ cùng mã nguồn. Nhóm tiến trình Java và trình tạo tải bị giới hạn ở 135% của một CPU và 1.090 MiB RAM. Hai dịch vụ lưu trữ và truyền tin tạm chạy riêng ngoài giới hạn này.

Mỗi lượt có 128 phiên, hai cổng kết nối, hai nút xử lý, 16 phòng ví thử và 8 lệnh ví mỗi giây trong 256 giây. Mỗi chu kỳ 16 giây chạy thêm một ván Nối Từ hai hoặc bốn người. Đây là phép kiểm tải hỗn hợp của lõi. Các phiên đi trực tiếp qua cổng thử nội bộ, tách khỏi đường truy cập Gián Điệp bằng trình duyệt.

| Chỉ số trong mỗi lượt | Lượt 1 | Lượt 2 |
|---|---:|---:|
| Lệnh ví hoàn thành | 2.048 | 2.048 |
| Lệnh gửi lại có biên nhận khớp | 16 | 16 |
| Bút toán đã đối soát | 6.656 | 6.656 |
| Lỗi sổ, lệnh tồn cuối lượt, mất phiên | 0, 0, 0 | 0, 0, 0 |
| Ván Nối Từ hoàn thành | 16 | 16 |
| Chu kỳ trễ trong 16 chu kỳ | 1 | 6 |
| Trung vị từ lịch phát đến kết quả | 22,78 ms | 153,56 ms |
| Mốc 99% lệnh có kết quả tính từ lịch phát | 1.160,19 ms | 2.127,94 ms |
| Chậm nhất tính từ lịch phát | 3.733,84 ms | 7.428,18 ms |
| RAM khả dụng thấp nhất khi lấy mẫu | 1.735 MiB | 1.732 MiB |
| Số mẫu cả hai ứng dụng cùng trả mã 200 | 29/29 | 29/29 |

Lượt đầu dùng chế độ biên dịch mặc định của Java. Lượt sau chỉ giới hạn trình biên dịch của cụm thử ở mức 1 bằng `-XX:TieredStopAtLevel=1`. Tải trình duyệt cũng khác nhau giữa hai lượt. Lượt sau trùng với bài thoại 12 người trong một phần thời gian. Chưa thể quy chênh lệch cho riêng cách biên dịch. Bản triển khai vẫn dùng chế độ mặc định. Mẫu sức khỏe lấy cách nhau khoảng 10 giây.

## Giới hạn và việc tiếp theo

Bài thoại dùng 12 phiên Chromium, micrô mô phỏng và một đường hầm SSH chung. Mỗi người cần nghe 11 người còn lại. Tiêu chí là đủ 132 chiều có tiếng trong 30 giây. Khi chạy cùng lượt tải thứ hai, cả 12 phiên đã kết nối nhưng chỉ ghi nhận 131 chiều có tiếng đúng hạn.

Sau khi dừng cụm tải, cùng kịch bản đạt 132/132 chiều trong thời hạn và mỗi phiên vẫn nhận đủ 11 luồng sau khi bắt đầu ván. Thử theo [kịch bản đủ ghế](../../../client/packages/spy/browser/spy.spec.ts) với đích HTTPS nội bộ, chờ kết nối trước khi nhập tên, biểu quyết dừng và rời phòng sau khi đo. Phép đo dùng micrô giả lập, chưa đánh giá chất lượng trên điện thoại và mạng di động.

Máy đủ chạy bản thử nội bộ. Hai lượt ngắn chưa chứng minh sức tải liên tục. Nên tách bộ tạo tải ra khỏi máy chạy dịch vụ, lặp lại với cùng mức thoại và cùng thời gian làm nóng trước khi chốt cấu hình. SG-07 vẫn cần kiểm nhiều giờ trên hạ tầng thử riêng và thử thoại bằng thiết bị thật. Cổng đánh giá tải K7 vẫn mở.

## Kiểm tra mã nguồn

Đã chạy `./gradlew build`, `pnpm check`, `pnpm typecheck`, `pnpm test`, `pnpm proto:lint` và `pnpm proto:breaking`. Các báo cáo ghi nhận 357 kiểm tra Java, 181 kiểm tra TypeScript và 3 kiểm tra dịch vụ thông báo. Gradle dùng lại một phần kết quả đã lưu.
