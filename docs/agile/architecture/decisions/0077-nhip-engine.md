# 0077 · Nhip Engine và kho mã riêng

**Chốt ngày 19/12/2026.** Thay phần tên kho trong [0014](0014-monorepo-structure.md). Giữ cấu trúc một kho, quy trình kiểm tra và [phạm vi 1.0](0022-engine-release-boundary.md).

## Bối cảnh và quyết định

Cần một tên dùng được cả khi ứng dụng không có ví hoặc có nhiều trò. Tên hiển thị trong tài liệu hiện hành và giao diện là **Nhip Engine**, viết không dấu. Kho GitHub riêng tư là [nguyenduchoan/nhip-engine](https://github.com/nguyenduchoan/nhip-engine). Mật Hội, Gián Điệp và tên tiền có vòng đời riêng. Giữ nguyên tên trong các biên bản lịch sử.

| Phạm vi | Đợt đầu | Điều kiện chuyển tiếp và hoàn tác |
|---|---|---|
| Tên kho, trang thử, tài liệu, gói thử mới | Dùng Nhip Engine và tên tệp dạng Nhip-Engine | Mở trang, đóng gói và kiểm đường dẫn. Bản đã phát hành giữ tên cũ |
| Dự án Gradle và pnpm | Đổi tên gốc sang `nhip-engine` | Dựng và kiểm lại bộ công cụ, có thể trả tên gốc mà không đổi mã phòng |
| Java `bzn.*` và thư viện `@bzn/*` | Giữ tên hiện hành | Thử gói chuyển tiếp với tác giả luật ngoài, cài song song bản cũ và mới trước khi bỏ tên cũ |
| `BZN_*`, tệp dữ liệu, dịch vụ và bảng giám sát | Giữ định danh vận hành | Chỉ chuyển khi đọc được cả hai cấu hình, kiểm dữ liệu cũ, dấu hiệu sống và đường quay lại |
| Giao thức, mã tiền, kênh truyền, phiên bản luật | Giữ hợp đồng và mã số | So bản cũ và mới, nối lại, phát lại và đối soát trước khi thay hợp đồng |

## Hệ quả và kiểm tra

Kiểm quyền quản trị, chế độ riêng tư và địa chỉ `origin`. Danh tính cho thay đổi mới dùng địa chỉ ẩn email của GitHub theo quy ước dự án. Đổi cấu hình không sửa tác giả cũ. Trước lần đưa lịch sử lên GitHub cần rà soát dữ liệu nhạy cảm, thông tin tác giả, nhánh mặc định và phạm vi công bố. Không sửa lịch sử đang dùng. Việc có kho riêng chưa xác lập quyền nhãn hiệu, tên miền hay quyền phát hành gói.
