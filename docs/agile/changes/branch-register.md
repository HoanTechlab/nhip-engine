# Sổ nhánh Nhip Engine

Từ [quyết định 0082](../architecture/decisions/0082-single-development-branch.md), mọi việc phát triển dùng chung `integration/p0.2`. Các tên dưới đây ghi lại lịch sử. Bản sửa và kết quả thử máy hai CPU ảo ở mốc `78be39e` đã có trên nhánh phát triển.

| Nhánh | Việc và giới hạn | Kiểm tra và quay lui |
|---|---|---|
| `docs/nhip-engine-roadmap` | NH-01, NH-04. Phạm vi kiến trúc, kế hoạch và cách ghi nhận kết quả. Giữ nguyên mã chạy | Kiểm liên kết và cấu trúc kỹ năng, giữ nguyên quyết định cũ. Nếu lộ trình đổi, cập nhật trạng thái và thêm quyết định mới khi cần |
| `chore/nh-01-brand` | NH-01. Cập nhật tên gốc, sảnh thử, gói Dot, mô tả vận hành và hướng dẫn. Giữ tên kỹ thuật ảnh hưởng tương thích theo 0077 | Kiểm tên bản dựng, trang thử, tệp gói và đường dẫn hiện có. Có thể dùng lại gói trước mà không đổi dữ liệu |
| `feat/nh-02-currency-display` | NH-02. Danh mục từ trang đầu, thư viện, giao diện và Dot. Không đổi sổ | Thử cấu hình lỗi, ngôn ngữ, tải lại khi còn khoản giữ, tra cả hai mã. Bỏ biến và khởi động lại để quay lui |
| `feat/nh-03-public-rooms` | NH-03. Lọc theo mã trò trước phân trang và tách lượt đọc đồng thời. Không tạo thêm không gian ứng dụng | Danh mục 155 phòng, thử quyền, đổi phiên và ứng dụng cũ. Bỏ trường lọc để đọc danh mục chung |
| `feat/sg-01-turn-sample` | Một phần SG-01. Mẫu Nối Từ trong bộ công cụ độc lập, giữ nguyên lõi và danh mục công khai | Kiểm 2 và 4 người, gói cài riêng, lời mời, chat, ghế, lệnh lặp và chuyển lượt. Bỏ gói khỏi danh mục thử khi phòng trống |
| `fix/nh-02-dot-display` | NH-02. Giữ nhãn khi Dot chuyển sang tài khoản hạn chế, kiểm cả hai ví theo cấu hình | Kiểm biến được phép chuyển, chạy trình duyệt hai lần với bản giải nén. Bỏ biến để trả nhãn mặc định |
| `fix/sg-01-sdk-pnpm` | SG-01. Ghi phiên bản pnpm vào gói và kiểm bản nén trước khi giao | Giải nén ngoài kho, cài ngoại tuyến theo tệp khóa, nạp ba gói luật và chạy ví dụ ứng dụng. Giữ bản cài cũ tới khi bản mới vượt đủ bước |
| `docs/nh-04-validation` | NH-04. [Kết quả đo, kiểm tra và công việc còn lại](../sprints/NHIP-ENGINE-2026-12-19.md) | Kiểm liên kết, đối chiếu kết quả nhiều phòng với mốc ban đầu. Sửa bằng biên bản mới nếu có bằng chứng thay đổi |
| `test/sg-01-reference` | Đóng dấu hành vi v5 và tạo tình huống đêm giả lập | Giữ dấu gốc trước mọi thay đổi luật. Bộ thử không mở trò mới |
| `feat/sg-02-social-room` | Tách phiên phòng, ghế, danh mục và phòng chờ | Kiểm thẻ, phòng cũ và chuyển nhóm. Có thể đưa lại giao diện cũ |
| `feat/sg-03-room-communication` | Chat, thoại, quyền, nhắc lượt | Kiểm thao tác từ chat, bàn phím, nối lại không bật mic. Khi lỗi tắt thoại và dùng giao diện đã kiểm |
| `feat/sg-04-room-profile` | Hồ sơ phòng và kiểm phiên bản luật | Chặn sai mã băm, giữ giao thức đọc cũ. Khôi phục bộ cấu hình và gói tương thích |
| `feat/sg-05-room-entry` | V30, cấp phòng và ghế, biên nhận | Thử hai cổng và ghế cuối. Hoàn tác theo 0079, giữ biên nhận cũ |
| `feat/sg-06-social-turns` | Xếp lượt và kiểm phiếu, Gián Điệp luật 6 | Giữ dấu đối chứng và đọc lại dữ liệu v5. Dừng cấp phòng mới nếu gói lỗi, không hạ luật trong ván |
| `feat/sg-07-word-chain` | Bàn Nối Từ cho bộ công cụ và bộ thử gói ngoài | Hai và bốn người, đổi cổng, so sổ. Gỡ khỏi cấu hình thử sau khi phòng trống |
| `test/sg-07-entry-recovery` | Diễn tập nâng dữ liệu và đứt kết nối đúng lúc ghi | Kiểm lặp qua hai bộ xử lý và dọn biên nhận. Cơ sở dữ liệu chỉ tồn tại trong bài thử |
| `feat/nh-05-room-events` | NH-05, NH-06, V31 và theo dõi nhóm | Đối chứng 30 giây, kiểm ba trình duyệt và quay về đọc định kỳ theo 0080 |
| `test/sg-07-paired-entry` | Xen kẽ 12 cặp trên cùng cụm | Đếm riêng số lệnh và thời gian, không bỏ lượt khởi động |
| `chore/nh-05-directory-load` | Thử 16 phòng, ba cách đọc cùng theo dõi 128 thay đổi | Kiểm đủ từng thay đổi, số yêu cầu và bộ đếm máy chủ trong 72 giây. Chỉ chạy trong cụm thử |
| `feat/nh-05-grouped-directory` | Gom thay đổi trong ứng dụng và bộ công cụ | Kiểm hẹn giờ, hủy, đổi nhóm, đo lại và thử ba trình duyệt. Trở về chu kỳ theo 0080 khi cần |
| `docs/nhip-social-results` | [Nghiệm thu cục bộ đợt 2 và 3](../sprints/NHIP-ENGINE-SOCIAL-2026-12-19.md) | Đối chiếu số liệu, liên kết và giới hạn phát hành |
| `chore/sg-07-process-recovery` | SG-07, nhóm D và E. Dừng máy ảo Java con trước và sau khi ghi mô tả hoặc hết giờ | Kiểm vai, biên nhận, hai khung công khai, hạn kế và thử lại. Phụ thuộc Gián Điệp chỉ thuộc bộ thử. Không thay bản triển khai |
| `chore/nh-04-paired-loop` | NH-04. Đảo thứ tự hai bản, loại cặp hạ xung và đo lại | Kiểm mẫu, thứ tự, mức tải và lỗi nghiệp vụ. Có thể tiếp tục dùng vòng đo từng bản |
| `chore/sg-07-word-soak` | SG-07, nhóm F và G. Cùng tài khoản và phòng Nối Từ tái sử dụng trong bài bền | Đối chiếu đủ lệnh, ghế, khung, số dư, hàng chờ và dọn cụm. Bỏ tùy chọn `--word-chain` để chạy bài gốc |
| `chore/nh-05-directory-silence` | NH-05. Mất hai thông báo trên trình duyệt đang xem sảnh | Kiểm hai lần tự cập nhật và hoạt động trở lại theo tín hiệu. Giữ một kết nối, không sửa mã ứng dụng |
| `docs/sg-07-recovery-review` | [Kết quả SG-07, NH-04 và NH-05](../sprints/NHIP-ENGINE-RECOVERY-2026-12-20.md) | Giữ bản trước để đối chiếu. Phân biệt kiểm tại máy thử và trên thiết bị thật |
| `ops/nhip-internal-dev` | [Thử nội bộ trên máy hai CPU ảo](../sprints/NHIP-ENGINE-INTERNAL-2026-12-20.md). Giữ tên khách đã gõ trong lúc chờ xác thực | Thử phản hồi chậm, mời khách, bỏ phiếu, thoại và đối soát ví thử. Có thể phục hồi trang Gián Điệp trước đó mà không thay đổi dữ liệu |
