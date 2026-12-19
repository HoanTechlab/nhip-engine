# Cách làm việc

[Lộ trình Nhip Engine](tasks/NHIP-ENGINE.md) · [Năm nhóm kiến trúc](architecture/overview.md) · [Quy trình nhánh](workflow/branch-policy.md)

- **Sprint 2 tuần.** P0 gồm ba sprint P0.1–P0.3 (kế hoạch bản 2.1 mục 13.1). Mỗi sprint có một file trong
  [`sprints/`](sprints/) ghi mục tiêu, việc, kết quả và bằng chứng kiểm.
- **Backlog** ở [`tasks/backlog.md`](tasks/backlog.md). Mỗi việc có mã (P0-xx, S1–S5), người làm, phụ thuộc, tiêu chí
  chấp nhận và trạng thái.
- **Quyết định kiến trúc** ở [`architecture/decisions/`](architecture/decisions/README.md). Đổi một quyết định thì
  viết ADR mới thay thế, ghi rõ ADR bị thay.

## Nhánh

- **Trunk của P0 là `integration/p0.2`.** Nhánh `main` chỉ có commit khởi tạo; chưa gộp gì vào `main` cho tới khi
  chủ dự án quyết định.
- Mỗi việc làm trên nhánh riêng (`feat/...`, `fix/...`, `chore/...`) tách từ trunk, trong worktree riêng. Xong và kiểm
  đạt thì gộp vào trunk bằng merge commit.
- `pnpm proto:breaking` so giao thức với trunk; đổi nhánh so sánh bằng biến `BZN_PROTO_BASE`.

## Definition of Ready (đủ điều kiện bắt đầu)

Một việc chỉ vào sprint khi có: kết quả mong muốn, phạm vi, tiêu chí chấp nhận kiểm được, phụ thuộc đã rõ, cách kiểm.

## Definition of Done (xong)

- Mã trên nhánh riêng, đã review; CI xanh: `./gradlew build`, `pnpm check`, `pnpm typecheck`, `pnpm test`,
  `pnpm proto:lint`, `buf breaking`.
- Tiêu chí chấp nhận có bằng chứng (test tự động, hoặc lệnh và kết quả ghi trong báo cáo sprint).
- Chạy được từ clone sạch; script trả mã khác 0 khi hỏng.
- Tài liệu và ADR cập nhật nếu thiết kế đổi.
