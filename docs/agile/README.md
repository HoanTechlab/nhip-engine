# Cách làm việc

[Lộ trình Nhip Engine](tasks/NHIP-ENGINE.md) · [Năm nhóm kiến trúc](architecture/overview.md) · [Quy trình nhánh](workflow/branch-policy.md)

- **Sprint 2 tuần.** P0 gồm ba sprint P0.1–P0.3 (kế hoạch bản 2.1 mục 13.1). Mỗi sprint có một file trong
  [`sprints/`](sprints/) ghi mục tiêu, việc, kết quả và bằng chứng kiểm.
- **Backlog** ở [`tasks/backlog.md`](tasks/backlog.md). Mỗi việc có mã (P0-xx, S1–S5), người làm, phụ thuộc, tiêu chí
  chấp nhận và trạng thái.
- **Quyết định kiến trúc** ở [`architecture/decisions/`](architecture/decisions/README.md). Đổi một quyết định thì
  viết ADR mới thay thế, ghi rõ ADR bị thay.

## Nhánh

- **Nhánh phát triển duy nhất là `integration/p0.2`.** Dùng thư mục làm việc hiện có và lưu mỗi thay đổi độc lập bằng một mốc Git riêng.
- Chỉ tách nhánh phát hành khi chủ dự án xác nhận đưa phiên bản đã chọn vào `main`. Xem [quyết định 0082](architecture/decisions/0082-single-development-branch.md).
- Kiểm tra tương thích giao thức trước khi lưu thay đổi theo [quy trình nhánh](workflow/branch-policy.md).

## Definition of Ready (đủ điều kiện bắt đầu)

Một việc chỉ vào sprint khi có: kết quả mong muốn, phạm vi, tiêu chí chấp nhận kiểm được, phụ thuộc đã rõ, cách kiểm.

## Definition of Done (xong)

- Mã đã được rà soát trên `integration/p0.2` và vượt qua `./gradlew build`, `pnpm check`, `pnpm typecheck`,
  `pnpm test`, `pnpm proto:lint` và kiểm tra tương thích giao thức.
- Tiêu chí chấp nhận có bằng chứng (test tự động, hoặc lệnh và kết quả ghi trong báo cáo sprint).
- Chạy được từ clone sạch; script trả mã khác 0 khi hỏng.
- Tài liệu và ADR cập nhật nếu thiết kế đổi.
