# Nhip Engine

- Trả lời bằng tiếng Việt; lần đầu dùng thuật ngữ tiếng Anh thì kèm giải thích ngắn.
- Thiết kế gốc: kế hoạch bản 2.1 (`docs/project/GAME_ENGINE_PLAN_V2_2026-11-29.md` trong repo `game-vin-full`) và các ADR
  trong `docs/agile/architecture/decisions/`. Đổi quyết định thì viết ADR mới, không sửa lặng lẽ.
- Chỉ phát triển trên `integration/p0.2` trong thư mục làm việc hiện có. Ghi từng thay đổi độc lập bằng commit
  (mốc lưu mã) riêng, không tạo nhánh hoặc thư mục làm việc Git mới cho từng việc.
- Chỉ khi chủ dự án xác nhận đưa một phiên bản vào `main` mới tách nhánh phát hành từ đúng mốc đã duyệt.
  Tiếp tục phát triển trên `integration/p0.2`. Không sửa trực tiếp `main`, không tạo thẻ Git.
  Xem [quy trình nhánh](docs/agile/workflow/branch-policy.md).
- Danh tính Git riêng của kho là `nguyenduchoan <9379746+nguyenduchoan@users.noreply.github.com>`. Chỉ đặt trong cấu hình cục bộ của kho.
- Không commit `local/`, `.runtime/`, `.secrets/`, `.env`, dump DB, log, backup, `results/` của bộ đo.
- Không mở port ra mọi giao diện mạng. Mặc định không mở port; khi cần thì chỉ bind `127.0.0.1` và kiểm port trống trước.
  Test dùng `BznContainers` (loopback, tự dừng container).
- Tiền: số nguyên theo đơn vị nhỏ nhất; mọi lệnh tiền có mã UUIDv7 ổn định; ghi journal trước khi gọi ví (ADR-0006);
  quyền ghi kiểm bằng `owner_epoch` tại nơi commit (ADR-0004).
- Chỉ dùng phiên bản trong ma trận hỗ trợ chính thức (ADR-0012). Gói npm phải phát hành đủ 7 ngày (`minimumReleaseAge`).
- Tài liệu dùng đường dẫn tương đối; không đưa đường dẫn tuyệt đối, `~`, tên máy hay tên tài khoản hệ điều hành.
- Chủ dự án giao Dot dựng, triển khai thử và kiểm thử trên máy đám mây của Dot. Trên máy phát triển
  chỉ đọc, sửa, rà soát và đồng bộ mã, không chạy thử. Xem [quyết định 0083](docs/agile/architecture/decisions/0083-public-repo-dot.md).
- Trên Dot, đối chiếu mốc Git rồi chạy `./gradlew build`, `pnpm check`, `pnpm typecheck`, `pnpm test`,
  `pnpm proto:lint` và các ca liên quan. Báo riêng từng kết quả, bước bị chặn và tài nguyên đã dọn.
