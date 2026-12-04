# ADR-0014: Monorepo `bitzero-next` (Gradle 9.9 + pnpm workspace + Buf)

- Trạng thái: Chấp nhận
- Ngày: 2026-12-04
- Liên quan: mục 10, 13.1 (P0-01, P0-02) kế hoạch bản 2.1 (`docs/project/GAME_ENGINE_PLAN_V2_2026-11-29.md` trong repo `game-vin-full`); D-V2-8

## Bối cảnh
- Server, client và giao thức phải đổi cùng nhau; đổi `.proto` thì cả hai phía phải build lại.
- Bộ đo và script nghiệm thu từng hỏng ở checkout sạch vì file bị `.gitignore` chặn và JAR chỉ là con trỏ LFS.
- D-V2-8 đề xuất tên và vị trí: repo riêng `bitzero-next`.

## Quyết định
- Một monorepo (một repo chứa nhiều dự án) `bitzero-next`, build bằng Gradle 9.9 (toolchain Java 25), pnpm 11
  workspace và Buf.
- Cấu trúc thư mục (mục 10):
  - `protocol/`: `.proto` (kể cả các enum `*Op` có `op_block`), `buf.yaml`, `testdata/`;
  - `server/engine/`: `bzn-core`, `bzn-journal`, `bzn-cluster`, `bzn-net`, `bzn-archetypes`, `bzn-wallet-api`,
    `bzn-runtime`, `bzn-testkit`, `bzn-sim`;
  - `server/services/`: gateway, game-node, wallet, jackpot, identity, lobby, presence, chat, notify, history,
    config, admin-api, bot-farm;
  - `client/packages/`: `@bzn/protocol`, `net`, `state`, `platform`;
  - `client/cocos/`: app-shell, ui-kit, game-sdk, sảnh;
  - `games/<game>/`: lát dọc (server + client + proto + toán + test);
  - `deploy/`: Helm/Kustomize, Argo CD, dashboard, cảnh báo, runbook;
  - `tools/`: bench ví (chuyển từ `tests/wallet-db-bench`), bot tải, DST, công cụ chuyển dữ liệu;
  - `docs/`: ADR, spec game, khung `docs/agile`.
- **CI chặn merge** khi một bước không đạt: build và test; `buf breaking`; ArchUnit (game không khoá, không luồng
  tự tạo, không float cho tiền, phòng chỉ gọi ví bằng kiểu "ý định đã ghi"); DST theo seed; quét phụ thuộc; ngân sách
  bundle.
- Mọi bộ đo và script nghiệm thu chạy được **từ checkout sạch** và trả mã lỗi khi hỏng.

## Hệ quả
- Tích cực: một PR sửa được giao thức, server và client; CI thống nhất.
- Tiêu cực: CI nặng hơn; cần quy tắc sở hữu thư mục.
- Việc phải làm: P0-01 tạo repo; P0-02 dựng CI; branch policy; khung `docs/agile`.

## Cách kiểm
- P0-01: clone sạch, `./gradlew build` và `pnpm -r test` xanh.
- P0-02: PR mẫu phá schema bị chặn; báo cáo phụ thuộc chạy.
- P0-07: bộ đo chạy từ clone sạch, mã thoát đúng, có phép thử âm.
- ArchUnit: các quy tắc nêu trên chạy trong CI.
