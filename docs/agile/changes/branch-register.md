# Sổ nhánh Nhip Engine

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
