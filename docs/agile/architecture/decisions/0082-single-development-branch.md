# 0082 · Một nhánh phát triển chung

Áp dụng từ ngày 20/12/2026. Thay phần yêu cầu một nhánh cho mỗi việc trong [quyết định 0078](0078-project-agile-workflow.md).

## Bối cảnh

Chủ dự án muốn phát triển liên tục trên một nhánh và chỉ tách phiên bản khi đã xác nhận đưa mã vào `main`. Việc tạo nhánh cho từng thay đổi khiến bản triển khai thử và mã đang phát triển có thể nằm ở hai nơi khác nhau.

## Quyết định

Làm việc trực tiếp trên `integration/p0.2` trong thư mục hiện có. Mỗi thay đổi độc lập có mốc Git, tiêu chí nghiệm thu và cách quay lui. Giữ nguyên lịch sử và bằng chứng kiểm thử của các nhánh trước đây.

Khi chủ dự án xác nhận đưa một phiên bản vào `main`, tách nhánh phát hành từ mốc đã duyệt để các thay đổi tiếp theo trên `integration/p0.2` không ảnh hưởng đến bản phát hành.

## Cách kiểm

Đối chiếu nhánh hiện tại và mốc của `main` trước và sau công việc. Khi phát triển thường ngày, chỉ `integration/p0.2` tiến lên. Kiểm tra tương thích với mốc trước thay đổi theo [quy trình nhánh](../../workflow/branch-policy.md).
