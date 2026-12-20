# Nhánh và kiểm tra

Áp dụng [quyết định 0082](../architecture/decisions/0082-single-development-branch.md),
[kiểm thử trên Dot](../architecture/decisions/0083-public-repo-dot.md) và [hướng dẫn của kho](../../../AGENTS.md).

## Phát triển hằng ngày

1. Dùng `git status --short --branch` để kiểm tra đang ở `integration/p0.2` và giữ nguyên công việc đang có. Dùng lại thư mục làm việc của nhánh này để phát triển và viết tài liệu. Dot dựng, triển khai thử và kiểm thử từ bản sao trên máy đám mây.
2. Kiểm và lưu riêng từng thay đổi độc lập. Ghi mã việc, phạm vi, bằng chứng và cách quay lui theo [quy trình dự án](../README.md). Các tên nhánh trong [sổ cũ](../changes/branch-register.md) chỉ dùng để tra cứu lịch sử.
3. Chạy `pnpm proto:breaking` trước khi lưu thay đổi giao thức để so với mốc hiện tại của nhánh. Nếu đã lưu, dùng `pnpm exec buf breaking protocol --against ".git#ref=<mốc-trước-thay-đổi>,subdir=protocol"` với mã mốc gốc.

## Khi chủ dự án xác nhận đưa mã vào `main`

Tách nhánh phát hành từ đúng mốc được duyệt. Kiểm tra và gộp phiên bản đó vào `main` trong phạm vi xác nhận. Công việc tiếp theo vẫn diễn ra trên `integration/p0.2`. Mã phát triển sau mốc đã duyệt không tự đi vào bản phát hành.

Giữ lịch sử, không sửa trực tiếp `main`, không tạo thẻ Git hay đưa dữ liệu máy thử lên GitHub. Nếu mất tương thích, dừng mở rộng, khôi phục ứng dụng tương thích và kiểm lại dữ liệu đã ghi. Đổi quyết định kiến trúc phải có bản ghi mới.
