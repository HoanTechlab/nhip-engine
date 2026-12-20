---
name: agile-software-delivery
description: Plan and deliver software changes with proportional Agile workflow, acceptance criteria, and focused validation. Use for software delivery, Agile planning, or adopting this workflow in a repository.
---

# Agile Software Delivery

Chọn quy trình theo phạm vi và rủi ro. PM, BA, Backend, Frontend, QC là các góc nhìn, không phải chuỗi bước hay yêu cầu tạo subagent.

Trong Nhip Engine, làm việc trên `integration/p0.2` trong thư mục hiện có. Chỉ tách nhánh phát hành khi chủ dự án xác nhận đưa mã vào `main`. Xem [quy trình nhánh](../../../docs/agile/workflow/branch-policy.md).

## Chọn cách làm

- **Việc nhỏ, đã rõ, ít rủi ro**: xác định kết quả, đọc code liên quan, sửa và kiểm tra phù hợp. Không tự tạo sprint, user story, retro hay tài liệu quản lý mới. Nếu repo đã quản lý task, cập nhật bản ghi liên quan theo quy ước của repo.
- **Feature lớn, nhiều phụ thuộc hoặc rủi ro cao**: làm rõ outcome, phạm vi, acceptance criteria và validation; chia thành các phần có thể kiểm chứng rồi triển khai. Auth, dữ liệu và migration cần kiểm tra theo rủi ro, dù diff ngắn.
- **Yêu cầu lập kế hoạch hoặc quản lý Agile**: tạo đúng backlog, sprint plan, review hoặc retro cần dùng. Làm rõ điều kiện bắt đầu và hoàn tất; chỉ dùng estimation khi có cơ sở.
- **Yêu cầu áp dụng hoặc cập nhật skill trong repo**: đọc [project-adoption.md](references/project-adoption.md), rồi dùng `scripts/apply_to_project.sh <repo-path>`. Giữ `.codex/skills/agile-software-delivery` và khung `docs/agile` theo quy ước của người dùng.

## Thực thi và kiểm chứng

- Tiếp tục với giả định hợp lý; chỉ hỏi thông tin còn thiếu có thể làm sai hướng đáng kể. Quyền đã cấp cho tác vụ vẫn có hiệu lực, không hỏi lại cho từng file thuộc phạm vi đó.
- Bảo toàn công việc có sẵn và kiến trúc của repo. Hoàn tất phạm vi đã được yêu cầu; đề xuất riêng việc phát sinh ngoài phạm vi.
- Chọn kiểm tra nhỏ nhất đủ chứng minh hành vi. Chỉnh nội dung hoặc style ít tác động có thể kiểm tra trực tiếp; thêm regression test cho lỗi có nguy cơ tái diễn. Mở rộng hoặc lặp kiểm tra khi có thay đổi, lỗi hay rủi ro chưa giải quyết.
- Đối chiếu tiêu chí chấp nhận trước khi báo xong. Nêu rõ validation chưa thực hiện được và ảnh hưởng của giới hạn đó.

## Đọc reference theo nhu cầu

Việc nhỏ thường chỉ cần file này. Đọc thêm khi reference giúp giải quyết một quyết định hiện tại; không nạp toàn bộ workflow hay mọi vai trò. Dừng đọc khi đủ thông tin để làm bước tiếp theo.

| Nhu cầu | Reference |
| --- | --- |
| Yêu cầu chưa rõ, story, acceptance criteria, Definition of Ready | [intake-and-backlog.md](references/intake-and-backlog.md) |
| Sprint, WIP, phụ thuộc giữa nhiều đầu việc | [sprint-execution.md](references/sprint-execution.md) |
| Chiến lược test, review, Definition of Done, release | [quality-release.md](references/quality-release.md) |
| Demo, stakeholder update, retro, metrics được yêu cầu | [review-retro.md](references/review-retro.md) |
| Ưu tiên sản phẩm, MVP, tradeoff | [pm.md](references/pm.md) |
| Luồng nghiệp vụ, business rule, dữ liệu chưa rõ | [ba.md](references/ba.md) |
| API, service, database, migration, tích hợp | [backend.md](references/backend.md) |
| UI, trạng thái, accessibility, tương tác | [frontend.md](references/frontend.md) |
| Test case, exploratory testing, bug report | [qc.md](references/qc.md) |

## Kết quả trả về

Khi lập kế hoạch, nêu outcome, phạm vi, phần việc, acceptance criteria và validation; thêm phụ thuộc hoặc rủi ro khi có ý nghĩa. Khi triển khai, báo kết quả, file liên quan và bằng chứng kiểm tra. Tạo tài liệu, release note hoặc ADR khi thay đổi hay quy ước của repo cần chúng.
