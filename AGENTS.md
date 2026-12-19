# Nhip Engine

- Trả lời bằng tiếng Việt; lần đầu dùng thuật ngữ tiếng Anh thì kèm giải thích ngắn.
- Thiết kế gốc: kế hoạch bản 2.1 (`docs/project/GAME_ENGINE_PLAN_V2_2026-11-29.md` trong repo `game-vin-full`) và các ADR
  trong `docs/agile/architecture/decisions/`. Đổi quyết định thì viết ADR mới, không sửa lặng lẽ.
- Mỗi thay đổi làm trên một nhánh mới trong worktree riêng, không sửa trực tiếp checkout chính. Không tạo git tag.
- Danh tính Git riêng của kho là `nguyenduchoan <9379746+nguyenduchoan@users.noreply.github.com>`. Chỉ đặt trong cấu hình cục bộ của kho.
- Không commit `local/`, `.runtime/`, `.secrets/`, `.env`, dump DB, log, backup, `results/` của bộ đo.
- Không mở port ra mọi giao diện mạng. Mặc định không mở port; khi cần thì chỉ bind `127.0.0.1` và kiểm port trống trước.
  Test dùng `BznContainers` (loopback, tự dừng container).
- Tiền: số nguyên theo đơn vị nhỏ nhất; mọi lệnh tiền có mã UUIDv7 ổn định; ghi journal trước khi gọi ví (ADR-0006);
  quyền ghi kiểm bằng `owner_epoch` tại nơi commit (ADR-0004).
- Chỉ dùng phiên bản trong ma trận hỗ trợ chính thức (ADR-0012). Gói npm phải phát hành đủ 7 ngày (`minimumReleaseAge`).
- Tài liệu dùng đường dẫn tương đối; không đưa đường dẫn tuyệt đối, `~`, tên máy hay tên tài khoản hệ điều hành.
- Trước khi báo xong: `./gradlew build`, `pnpm check`, `pnpm typecheck`, `pnpm test`, `pnpm proto:lint`.
