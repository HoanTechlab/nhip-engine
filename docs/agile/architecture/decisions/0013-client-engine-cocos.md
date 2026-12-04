# ADR-0013: Engine client Cocos Creator 3.8.8 LTS + lõi TypeScript không phụ thuộc engine

- Trạng thái: Đề xuất – chốt trước sprint P0.3 (D-V2-3)
- Ngày: 2026-12-04
- Liên quan: mục 7.1, 7.2, 9 kế hoạch bản 2.1 (`docs/project/GAME_ENGINE_PLAN_V2_2026-11-29.md` trong repo `game-vin-full`); D-V2-3; rủi ro V2-R5; T-S4-1, T-S4-2

## Bối cảnh
- Cần một app, một kết nối, nhiều game cùng lúc, trên web, Android và iOS.
- Đội đã quen Cocos 2.4; phải viết lại vì API khác.
- Cocos 4 còn alpha (4.0.0-alpha). Các engine khác (PixiJS 8, Phaser 4, LayaAir 3, Godot 4, Unity 6) bị loại hoặc để
  dự phòng theo bảng đánh giá mục 7.1.
- D-V2-3 đề xuất Cocos 3.8 LTS và hạn là trước sprint P0.3; S4 kiểm trên thiết bị.

## Quyết định
- Dùng **Cocos Creator 3.8.8 LTS** cho P1–P3. Theo dõi Cocos 4; chuyển khi có bản ổn định. PixiJS 8 là dự phòng cho
  bản web thuần.
- **Nguyên tắc chống lệ thuộc:** các gói lõi không phụ thuộc engine; chỉ khung app và bộ UI dùng Cocos.
  - `@bzn/protocol`: mã sinh từ `.proto`;
  - `@bzn/net`: một kết nối, Promise theo `rid`, heartbeat, backoff + jitter, resume, tự đồng bộ lại, kho `actionId`
    lưu bền;
  - `@bzn/state`: signal store (kho trạng thái phản ứng), số dư theo loại tiền;
  - `@bzn/platform`: lớp mỏng (lưu trữ an toàn, thiết bị, đẩy thông báo).
- Phụ thuộc Cocos: `@bzn/app-shell`, `@bzn/ui-kit`; `@bzn/game-sdk` gồm hai phần.
- Công cụ: TypeScript 7.0 (kiểm kiểu gói lõi), Node.js 26 LTS, pnpm 11, Vite 8.1, Vitest 5, Playwright 1.65, Biome 2.6
  (lint thay typescript-eslint vì TS 7 chưa có API ổn định).
- Mã trong project Cocos giữ cú pháp mà trình biên dịch của Cocos hỗ trợ.

## Hệ quả
- Tích cực: đổi engine chỉ phải làm lại lớp hiển thị; lõi test được bằng Vitest không cần engine.
- Tiêu cực: Cocos 3.8 không phải bản mới nhất; viết lại từ 2.4 tốn công.
- Việc phải làm: workspace pnpm cho `client/packages`; project Cocos ở `client/cocos`.

## Cách kiểm
- Quy tắc CI: `client/packages/*` không import `cc` (Cocos) — bước kiểm phụ thuộc riêng.
- T-S4-1: số dư đúng sau khi nối lại khi ở sảnh, tài khoản không có giao dịch mới.
- T-S4-2: VIN và XU xen kẽ trên cùng tài khoản, hai kho không lẫn nhau.
- S4: bundle mẫu đạt ngân sách (sảnh < 2 MB nén; mỗi game < 5 MB); thử trên thiết bị thật.
