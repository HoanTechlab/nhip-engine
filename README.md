# bitzero-next

Engine game nhiều cụm và thư viện client mới. Thiết kế: kế hoạch bản 2.1
(`docs/project/GAME_ENGINE_PLAN_V2_2026-11-29.md` trong repo `game-vin-full`) và
[ADR](docs/agile/architecture/decisions/README.md). Tiến độ: [backlog](docs/agile/tasks/backlog.md),
[sprint](docs/agile/sprints/), [kế hoạch nhiều tiến trình và nhiều cụm](docs/agile/architecture/MULTI-INSTANCE-MULTI-CLUSTER.md).

## Cấu trúc

| Thư mục | Nội dung |
| --- | --- |
| `protocol/` | `.proto` của giao thức client ↔ gateway và kiểu dùng chung; `testdata/` dùng cho test hai phía |
| `server/engine/bzn-core` | Tiền (`Money`, `Currency`), `Clock`, UUIDv7 và mã dẫn xuất |
| `server/engine/bzn-protocol` | Mã Java sinh từ `protocol/` |
| `server/engine/bzn-testkit` | Khung DST (mô phỏng tất định) và container test chỉ bind loopback |
| `server/engine/bzn-journal` | Schema `room_head`/`room_journal`, rào ghi, phân vùng theo ngày |
| `server/services/wallet` | Schema ví: sổ cái kép, sổ chống trùng phân vùng theo UUIDv7, `partition_head` |
| `server/services/identity` | Đăng ký, đăng nhập OTP thử, JWT và phiên web trên PostgreSQL |
| `server/services/cell` | Nối gateway và phòng cược mẫu. Tiến trình ví độc lập nhận RPC qua NATS, phát số dư qua JetStream |
| `server/architecture-tests` | Quy tắc ArchUnit |
| `client/packages/protocol` | `@bzn/protocol`: mã TypeScript sinh bằng protobuf-es |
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
