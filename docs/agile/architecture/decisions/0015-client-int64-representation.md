# ADR-0015: int64 ở client là `bigint`, chuẩn hoá ở biên, không có literal BigInt trong mã app

- Trạng thái: Đề xuất – chốt cùng D-V2-3 (ADR-0013), sau khi thử trên thiết bị
- Ngày: 2026-12-05
- Liên quan: mục 7.1, 7.2 kế hoạch bản 2.1 (`docs/project/GAME_ENGINE_PLAN_V2_2026-11-29.md` trong repo `game-vin-full`); ADR-0003, ADR-0010, ADR-0013; sprint S4 (`docs/agile/sprints/P0.3-S4.md`)

## Bối cảnh
- Giao thức có nhiều trường 64 bit: `Balance.amount` (int64, đơn vị nhỏ nhất, ADR-0006), `epoch`/`version` (uint64),
  `Envelope.rid/seq/room`, `server_time_ms`, `user_id`.
- `Number` của JavaScript chỉ biểu diễn đúng số nguyên tới 2^53 − 1 (9.007.199.254.740.991). Số dư tính theo đơn vị
  nhỏ nhất, hũ jackpot và tổng cược có thể tới gần hoặc vượt ngưỡng đó; sai một đơn vị về tiền là lỗi nghiêm trọng.
  Ví dụ: `Number("9007199254740993")` trả `9007199254740992`.
- protobuf-es 2.17 (mã sinh ở `client/packages/protocol`) mặc định dùng `bigint` cho int64/uint64. Đọc runtime
  (`proto-int64.js`) thấy một bẫy: khi môi trường **thiếu `BigInt` hoặc `DataView.getBigInt64/getBigUint64`** (Safari 14
  có `BigInt` nhưng thiếu các hàm `DataView` này), thư viện âm thầm chuyển sang **chuỗi thập phân**, trong khi kiểu
  TypeScript vẫn khai báo `bigint`. So sánh `a > b` trên hai chuỗi sẽ cho kết quả sai mà trình biên dịch không báo.
- Cocos Creator 3.8 chạy mã trên ba môi trường: trình duyệt (web), V8 (Android native), JavaScriptCore (iOS native).

## Quyết định
- **Chọn `bigint` cho mọi giá trị 64 bit trong `@bzn/net`, `@bzn/state` và API cho game.** Không dùng `Number` cho tiền,
  `version`, `epoch`, `seq`, `room`. Không đổi sang chuỗi: so sánh `(epoch, version)` và cộng trừ tiền cần số thật; chuỗi
  buộc phải phân tích lại ở mỗi lần so sánh và dễ sai thứ tự từ điển (`"9" > "10"`).
- **Chuẩn hoá ở biên.** Mọi giá trị 64 bit lấy từ mã sinh protobuf đi qua `BigInt(x)` (`toBigInt` trong `@bzn/state`,
  `big` trong `@bzn/net`) trước khi dùng. Nhờ đó mã chạy đúng cả khi protobuf-es ở chế độ chuỗi. Test chạy cả hai chế độ
  (`BUF_BIGINT_DISABLE=1` ép chế độ chuỗi của protobuf-es).
- **Không dùng literal BigInt (`0n`, `1n`) trong mã chạy trong app** (`@bzn/net`, `@bzn/state`, mã sinh, runtime
  protobuf-es). Dùng `BigInt(0)`. Lý do: literal là cú pháp mới của ES2020, không hạ cấp (down-level) được; TypeScript báo
  lỗi TS2737 khi đích thấp hơn ES2020 và bộ chuyển mã của engine có thể từ chối cú pháp. `BigInt(0)` chỉ cần có
  `BigInt` ở runtime. Một test quét mã nguồn giữ quy tắc này (test cũng kiểm runtime protobuf-es 2.17.0 và mã sinh: không có
  literal BigInt). Test của repo được dùng literal.
- **Lưu và hiển thị:** `JSON.stringify` ném lỗi với `bigint`, nên kho lệnh đang chờ lưu `room` dưới dạng chuỗi thập phân.
  Hiển thị tiền bằng `toString()` hoặc chia số nguyên theo đơn vị; chỉ đổi sang `Number` cho hiệu ứng số chạy khi
  `|x| <= Number.MAX_SAFE_INTEGER`.

## Hệ quả
- Tích cực: không mất chính xác ở bất kỳ số dư nào; chống được lỗi so sánh chuỗi ngầm; mã lõi không phụ thuộc cú pháp mới.
- Tiêu cực: toán tử `bigint` không polyfill được (phải có `BigInt` thật); chậm hơn `Number` (không đáng kể ở tần suất
  một vài sự kiện mỗi giây); không trộn `bigint` với `number` trong một phép toán (TypeScript chặn); UI phải đổi sang chuỗi/số để vẽ.
- Giới hạn nền tảng (xem mục dưới): thiết bị iOS cũ có thể không chạy được.

## Cocos 3.8, JS engine native và hạ cấp mã (đã kiểm / chưa kiểm)
Đã kiểm trong sprint S4 (có thể chạy lại):
- Mã chạy trên V8 của Node 24 ở cả hai chế độ protobuf-es (bigint thật và chuỗi).
- Bundle mẫu đích ES2020 build được và không cần polyfill nào của chúng ta; `@bufbuild/protobuf` 2.17.0 và mã sinh không chứa
  literal BigInt (test).

**Chưa kiểm được ở đây, phải thử trên thiết bị (phần Cocos của S4, chặn bởi D-V2-3):** các điểm dưới đây dựa vào hiểu biết
chung về engine, chưa được xác nhận trên project Cocos thật.
- V8 hỗ trợ `BigInt` từ bản 6.7 (Chrome 67). Android: bản V8 thật nằm trong engine native Cocos 3.8 (đóng gói cùng engine) và
  WebView của máy; cần đọc phiên bản V8 của Cocos 3.8.8 và thử `DataView.prototype.getBigInt64` trên máy Android đời thấp.
- JavaScriptCore: `BigInt` từ Safari 14 / iOS 14; `DataView.getBigInt64/getBigUint64` từ Safari 15 / iOS 15. Cocos 3.8 dùng
  JavaScriptCore của hệ điều hành trên iOS (cần xác nhận). Nếu đúng: iOS ≥ 15 chạy đường bigint nhanh; iOS 14 chạy qua đường chuỗi
  của protobuf-es và được `toBigInt` chuẩn hoá (đã thử giả lập); **iOS ≤ 13 không có `BigInt`: mã lõi không chạy được**. Cần
  chốt phiên bản iOS thấp nhất được hỗ trợ (ma trận ở ADR-0012 chưa có client) và kiểm `minimumVersion` của Cocos 3.8.8.
- Web: mọi trình duyệt còn được hỗ trợ (Safari ≥ 15, Chrome ≥ 67) đủ. Webview nhúng cũ cần kiểm.
- Hạ cấp mã: Cocos có thể biên dịch TypeScript của project với đích ES5/ES2015 (tuỳ cấu hình build và nền tảng). Với quy tắc
  "không literal BigInt", việc hạ cấp không làm gãy cú pháp, nhưng engine đích vẫn phải có `BigInt` ở runtime; cần xác nhận
  cấu hình `target` và chuỗi công cụ của project Cocos không loại `BigInt`/`bigint` hay thay `typeof x === "bigint"`.
- Nếu thiết bị đích thiếu `BigInt`: phương án dự phòng là lớp số 64 bit riêng (cặp `hi/lo` hoặc chuỗi + so sánh có đệm) trong
  `@bzn/state`, cùng giao diện; chưa làm vì chưa có bằng chứng cần.

## Cách kiểm
- `@bzn/net` `test/int64-modes.test.ts` chạy ở hai chế độ: `pnpm --filter @bzn/net test` và
  `pnpm --filter @bzn/net test:int64-string`.
- `@bzn/net` `test/no-bigint-literals.test.ts`: không literal BigInt trong mã app, mã sinh, runtime protobuf-es.
- `@bzn/state` `test/balance-store.test.ts`: giá trị dạng chuỗi và số dư lớn hơn 2^53.
- Thiết bị (chưa làm): chạy bộ smoke test (mã hoá/giải mã `Balance` 2^53 + 1, so sánh version) trên Android thấp nhất, iOS 14, iOS 15
  và Chrome/Safari di động.
