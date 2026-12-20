# Nhip Engine

[Lộ trình phát triển](docs/agile/tasks/NHIP-ENGINE.md) · [Kiến trúc đích](docs/agile/architecture/overview.md) · [Công việc hiện tại](docs/agile/tasks/current.md) · [Đổi tên hai loại tiền](docs/CURRENCIES.md)

Nhip Engine là nền tảng máy chủ cho trò chơi nhiều người, có thể chạy trên nhiều tiến trình và nhiều cụm. Mỗi trò nạp gói luật riêng và dùng chung phiên, phòng, đồng hồ và thư viện ứng dụng. Bầu cua và MiniPoker chỉ dùng trong bộ kiểm thử.

[Phục hồi sát hạn và đo theo cặp](docs/agile/sprints/NHIP-ENGINE-RECOVERY-2026-12-20.md) · [Phòng dùng chung và sự kiện sảnh](docs/agile/sprints/NHIP-ENGINE-SOCIAL-2026-12-19.md) · [Kết quả đợt 1 ngày 19/12](docs/agile/sprints/NHIP-ENGINE-2026-12-19.md) · [Viết luật Nối Từ bằng bộ công cụ độc lập](docs/ENGINE-SDK.md#mẫu-nối-từ-dùng-lại-phòng-có-chủ)

[Kế hoạch ưu tiên sảnh, phòng, người chơi, ví và sức tải](docs/agile/architecture/ENGINE-CORE-2026-12-15.md) · [Kết quả ngày 16/12](docs/agile/sprints/ENGINE-CORE-2026-12-16.md) · [Đối chiếu biên nhận ví](docs/WALLET-RECEIPTS.md)

[Phòng bạn bè, phiên khách và phòng xếp hạng](docs/LOBBY.md#phòng-có-chủ) · [Kế hoạch engine dùng chung](docs/agile/architecture/ENGINE-GENERAL-2026-12-16.md) · [Kiểm thử quản lý phòng](docs/agile/sprints/ENGINE-HOSTED-2026-12-16.md)

[Ghép theo trình độ, chat đội và phát lại](docs/LOBBY.md#ghép-đối-thủ-theo-trình-độ) · [Kết quả chạy bền](docs/agile/sprints/ENGINE-COMPETITION-2026-12-16.md) · [Cách đo và kiểm lại](tools/bench/engine-local/README.md)

[Đồng hồ lượt và mô phỏng thời gian thực](docs/MATCH-CLOCK.md) · [Nghiệm thu năng lực và phục hồi](docs/ENGINE-QUALIFICATION.md)

Đề xuất [khung dùng chung cho Gián Điệp, Ma Sói và Nối Từ](docs/agile/architecture/SOCIAL-GAME-ENGINE.md) · [Thứ tự tách và tiêu chí nghiệm thu](docs/agile/tasks/SOCIAL-GAME-EXTRACTION.md)

## Chơi thử Gián điệp

Trên máy có sẵn các công cụ xây dựng, Docker và lệnh `ss`, chạy `pnpm install --frozen-lockfile` rồi
`pnpm demo:spy`. Mở địa chỉ vừa in, chọn **Chơi với máy** hoặc **Tạo phòng** cho nhóm 3–12 người.
Xem [hướng dẫn chơi và bản phát hành](docs/SPY.md), [thoại trong phòng của engine](docs/VOICE.md) và [phân tích luật cùng kế hoạch giao diện, máy chủ](docs/agile/tasks/SPY.md).

## Thử sảnh, bốn phòng và ví

Nếu đã có ZIP cho Dot, làm theo [hướng dẫn chạy riêng](tools/dot/DOT.md). Gói gồm hai người chơi,
bốn phòng và ví thử, có thể kiểm tra ngoại tuyến trên Linux x86-64. Xem [cách tạo ZIP và đo nhiều phiên trên Dot](tools/dot/README.md)
cùng [kết quả sảnh và ví của gói r2](docs/agile/sprints/NHIP-ENGINE-DOT-2026-12-20.md).

Sau khi cài các công cụ xây dựng và Docker, chạy `pnpm install --frozen-lockfile` và
`pnpm --filter @bzn/web-check demo:lobby`. Mở hai địa chỉ cục bộ do lệnh in ra để thử
hai người đấu với nhau. Mở cùng địa chỉ trên hai thẻ để thử đồng bộ một tài khoản. Xem [hướng dẫn vận hành sảnh](docs/LOBBY.md) về số dư đang giữ,
cách thử lại khi nghẽn và quy trình bảo trì. Dùng Ctrl+C để dừng, dữ liệu thử sẽ được dọn.
Xem [bàn hai người](docs/agile/sprints/E10-10.md) để kiểm tra ký quỹ, tiền hoàn và phí,
[đo tải ví](docs/agile/sprints/E10-11.md) để phân biệt giao dịch và số lần gửi lại, hoặc
[thử luật ngoài](docs/agile/sprints/E10-12.md) để thay cách so hai lựa chọn.

## Dùng engine

```bash
./gradlew :server:engine:bzn-archetypes:jar :server:services:cell:installDist
```

Lệnh này tạo thư viện Java cho tác giả module và bản cài dịch vụ phòng độc lập với game mẫu.
Xem [hướng dẫn viết module](docs/ENGINE-MODULES.md) để chọn phòng lệnh tùy chỉnh, bàn hai ghế,
ván chung hoặc lượt tức thời. [Bộ công cụ phát triển](docs/ENGINE-SDK.md) hướng dẫn cài ở thư mục trống
và dùng thêm ghế cùng bàn hai người. [Biên bản kiểm thử](docs/agile/sprints/ENGINE-MODULES.md) có các bước kiểm tra
bản cài độc lập và chuyển chủ giữa hai cụm.

Thiết kế dựa trên kế hoạch bản 2.1 (`docs/project/GAME_ENGINE_PLAN_V2_2026-11-29.md` trong repo
`game-vin-full`) và [các quyết định kiến trúc](docs/agile/architecture/decisions/README.md).
Lộ trình đến bản 1.0 nằm trong [kế hoạch engine 1.0](docs/agile/architecture/ENGINE-1.0-PLAN.md).
Theo dõi tiến độ ở [backlog](docs/agile/tasks/backlog.md),
[sprint](docs/agile/sprints/), [kế hoạch nhiều tiến trình và nhiều cụm](docs/agile/architecture/MULTI-INSTANCE-MULTI-CLUSTER.md).

## Cấu trúc

| Thư mục | Nội dung |
| --- | --- |
| `protocol/` | `.proto` của giao thức client ↔ gateway và kiểu dùng chung; `testdata/` dùng cho test hai phía |
| `server/engine/bzn-core` | Tiền (`Money`, `Currency`), `Clock`, UUIDv7 và mã dẫn xuất |
| `server/engine/bzn-archetypes` | Giao diện Java cho module và các luật phòng, gồm `TableRules` |
| `server/engine/bzn-cluster` và `bzn-runtime` | Sở hữu và phục hồi phòng, tuần tự hóa lệnh, chuyển chủ |
| `server/engine/bzn-protocol` | Mã Java sinh từ `protocol/` |
| `server/engine/bzn-testkit` | Khung DST (mô phỏng tất định) và container test chỉ bind loopback |
| `server/engine/bzn-journal` | Schema `room_head`/`room_journal`, rào ghi, phân vùng theo ngày |
| `server/services/wallet` | Schema ví: sổ cái kép, sổ chống trùng phân vùng theo UUIDv7, `partition_head` |
| `server/services/identity` | Đăng ký, đăng nhập OTP thử, JWT và phiên web trên PostgreSQL |
| `server/services/cell` | Nạp module, nối gateway và phòng. Tiến trình ví độc lập nhận lệnh qua NATS, phát số dư qua JetStream |
| `server/examples/test-games` | Bộ luật mẫu và bộ đếm dùng cho kiểm thử, đóng gói thành JAR riêng |
| `server/architecture-tests` | Quy tắc ArchUnit |
| `client/packages/protocol` | `@bzn/protocol`: mã TypeScript sinh bằng protobuf-es |
| `client/packages/net` | Kết nối, đồng bộ phiên, `Lobby`, `StateRoom`, `RoundKit`, `InstantKit`, `SeatClient`, `TableKit` |
| `client/packages/app-shell` | Chung phiên, sảnh, vòng đời phòng và đối chiếu số dư |
| `client/packages/ui-kit` | Định dạng tiền và trạng thái phòng tiếng Việt, tiếng Anh |
| `client/packages/web-check` | Sảnh web dùng dữ liệu thử và kiểm thử trình duyệt |
| `deploy/dev` | Môi trường dev (PostgreSQL 18.7, NATS 2.15.3, Valkey 9.2.1), mặc định không mở port |
| `deploy/identity-local` | Identity thử nghiệm với PostgreSQL và hộp thư OTP riêng trên loopback |
| `deploy/multi-cell` | Hai cụm Kubernetes trên VM KVM để thử mở rộng ngang và chuyển quyền |
| `tools/bench/wallet-db` | Bộ đo giao dịch ví trên PostgreSQL/MySQL |
| `docs/agile` | ADR, backlog, báo cáo sprint |

## Yêu cầu

- JDK 17+ để chạy Gradle; Gradle tự tải JDK 25 (Temurin) cho toolchain.
- Node.js 24.11+ (CI dùng 26 LTS theo `.node-version`), Corepack để dùng pnpm 12.
- Docker cho test tích hợp (Testcontainers) và môi trường dev.

## Lệnh thường dùng

```bash
./gradlew build                          # Java: build, test, ArchUnit, DST 500 seed
./gradlew test -PdstSeeds=10000 --rerun  # DST dài
corepack pnpm install
corepack pnpm check                      # Biome
corepack pnpm typecheck                  # TypeScript 7
corepack pnpm test                       # Vitest
corepack pnpm proto:lint                 # buf lint
corepack pnpm proto:breaking             # buf breaking so với nhánh trunk (BZN_PROTO_BASE, mặc định integration/p0.2)
corepack pnpm --filter @bzn/net test:integration round-slice  # phòng và ví PostgreSQL thật, Docker cục bộ
deploy/dev/dev.sh up                     # môi trường dev, không mở port
deploy/dev/dev.sh up --loopback          # mở port trên 127.0.0.1 (15432, 14222, 16379)
deploy/identity-local/identity.sh up    # Identity thử trên loopback (18081, PostgreSQL 15436)
```

Luồng đăng nhập, đổi khoá, phục hồi phòng và phép đo cập nhật số dư có hướng dẫn chạy lại trong [biên bản P1.1–P1.2](docs/agile/sprints/P1.1-IDENTITY-ROOM.md).
Để chạy hai tiến trình ví và kiểm chuyển quyền cùng mã giao dịch, xem [biên bản P1.2](docs/agile/sprints/P1.2-WALLET-PROCESS.md).

Để dựng hai Kubernetes trên một máy và diễn tập mất ô đang giữ phòng, xem [biên bản hai ô](docs/agile/sprints/P1-MULTI-CELL.md).

Hướng dẫn cắt liên kết NATS, chuyển PostgreSQL chính, tái tạo stream, giới hạn nhận vé theo độ trễ dự phòng và đo tải thử nằm trong [biên bản phục hồi vùng](docs/agile/sprints/P2-REGIONAL-RECOVERY.md).

Để thử Bầu cua và MiniPoker trên hai cụm, xem [biên bản hai game P1](docs/agile/sprints/P1-GAMES.md).

Cách dựng Grafana, đọc chỉ số từng ô và kiểm cảnh báo có trong [biên bản giám sát P1](docs/agile/sprints/P1-MONITORING.md).
