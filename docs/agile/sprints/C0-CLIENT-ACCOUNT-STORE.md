# C0. Lệnh chờ và số dư phía client tách theo tài khoản

Việc thứ tư của đợt I trong [kế hoạch engine 1.0](../architecture/ENGINE-1.0-PLAN.md), mục 3. Nhánh
`fix/client-pending-per-account-20261213`, tách từ `integration/p0.2` tại `ee49d83`.

## Vấn đề

- `Connection` (`client/packages/net`) giữ lệnh tiền và lệnh đổi trạng thái (`sendAction`) trong kho bền dưới **một
  khoá mặc định chung** `bzn.pending-actions` cho mọi tài khoản trên máy. Biên bản [P0.3-S4](P0.3-S4.md) đã ghi rủi ro:
  app phải tự đặt `storageKey` theo user. App quên thì: A mất phản hồi rồi tắt app; B đăng nhập cùng máy; kết nối
  của B nạp lệnh của A và gửi lại trên phiên của B. Tiền của B bị trừ cho lệnh A bấm, còn A quay lại thì không còn gì
  để nhận biên nhận.
- Kho nạp lệnh ngay khi tạo `Connection`, trước khi biết ai đăng nhập, và dữ liệu không ghi chủ. Không có cách kiểm
  dữ liệu thuộc tài khoản nào hay môi trường nào: trùng khoá thì lệnh tạo ở staging có thể đi sang prod.
- `sendAction` gọi trước lần xác thực đầu tiên vẫn lưu vào khoá chung rồi gửi trên phiên nào lên trước.
- `BalanceStore` (`client/packages/state`) so `(epoch, version)` theo từng loại tiền nhưng không biết tài khoản. Hai
  tài khoản có dãy version riêng nên không so với nhau được. B đăng nhập sau A trên cùng app: ảnh chụp số dư của B có
  version nhỏ hơn bị coi là cũ và bị bỏ, UI tiếp tục hiện số dư của A. `RoomStore` cũng giữ ảnh chụp phòng của A, mà
  ảnh chụp là của phiên nên có thể chứa phần riêng của người chơi.
- Không có cách đăng xuất trên một `Connection`. `stop()` giữ phiên; `start()` sau đó RESUME đúng phiên của A dù
  `getToken` đã trả token của B, nên người dùng B thao tác trên tài khoản A.
- Sau khi AUTH ra tài khoản khác, bước đồng bộ lại vào lại các phòng của người trước.
- Gateway giả trong test tính tiền qua `Number`, nên không kiểm được số dư lớn hơn 2^53.

## Thiết kế

1. **Chủ của kho là cặp môi trường + tài khoản đã xác thực.** `ConnectionOptions.environment` là tuỳ chọn bắt buộc
   (tên ổn định của môi trường server, lấy từ cấu hình đã ký); tên rỗng hoặc chuỗi UTF-16 hỏng thì không tạo được
   kết nối. Mã tài khoản lấy từ `AuthResponse.user_id` của gateway, không lấy từ app. Khoá lưu là
   `<tiền tố>.<môi trường>.<userId>` (`pendingActionsKey`); tiền tố mặc định `bzn.pending`, môi trường được mã hoá kể cả
   dấu chấm nên hai chủ khác nhau không trùng khoá.
2. **Dữ liệu ghi rõ chủ.** Định dạng 2 lưu `{v: 2, env, user, actions}`. Khi nạp, dữ liệu định dạng 1 hoặc ghi chủ khác
   với chủ của khoá bị cách ly nguyên khối; mục hỏng bị cách ly từng mục, các lệnh còn đọc được vẫn giữ. Cách ly là
   nối nguyên văn vào `<khoá>.corrupt` rồi mới viết lại khoá chính. Ghi `.corrupt` không thành thì khoá chính giữ
   nguyên để không mất gì, và lỗi được báo.
3. **Kho chỉ gắn sau khi xác thực.** Trước lần AUTH đầu tiên chưa có kho: `pendingActionCount` là 0, `sendAction` bị
   từ chối ngay bằng `NotConnectedError`, không lưu và không gửi. Kho được gắn trong hàm chạy đồng bộ khi nhận phản hồi
   AUTH, trước khi đồng bộ lại hay gửi lại bất kỳ lệnh nào. Ghi kho lỗi thì vẫn như trước: `PersistError`, lệnh không
   được gửi.
4. **Đổi tài khoản trên cùng kết nối** (RESUME hỏng rồi AUTH ra người khác). Lệnh của người trước ở lại kho của họ và
   chỉ được gửi lại khi họ đăng nhập lại. Người đang chờ nhận `AccountChangedError` (`outcomeUnknown`: lệnh có thể đã
   chạy). Hẹn gửi lại được huỷ và danh sách phòng đã vào bị bỏ, nên người sau không vào lại phòng của người trước.
5. **`signOut()`** dùng khi app đổi người dùng mà vẫn giữ đối tượng `Connection`. Hàm từ chối người đang chờ bằng
   `AccountChangedError`, dừng như `stop()`, rồi bỏ phiên, `lastSeq`, kho và danh sách phòng, và phát sự kiện
   `signedOut`. Lần `start()` sau luôn AUTH bằng token mới, không RESUME phiên của người trước.
6. **Dữ liệu không chứng minh được chủ không bao giờ được gửi lại.** Khoá cũ `bzn.pending-actions` (định dạng 1) bị
   cách ly mỗi lần tạo `Connection` (`PendingActionStore.quarantineUnowned`). Kết nối báo lỗi qua sự kiện `error`
   (`where: "pending-actions"`) sau một microtask, để app kịp đăng ký. Kết quả của các lệnh đó, nếu đã chạy, vẫn nằm
   ở server (chống trùng theo `actionId`); người chơi xem trong lịch sử. Chọn cách ly thay vì gán cho người đang đăng
   nhập vì không ai chứng minh được dữ liệu thuộc người đó.
7. **Kho hiển thị theo tài khoản.** `BalanceStore.useAccount(userId | undefined)` và `RoomStore.useAccount` bỏ mọi mục
   (và sự kiện phòng đang giữ) khi đổi tài khoản, khi đăng xuất, hoặc ở lần gắn đầu tiên mà kho đã có dữ liệu không
   rõ của ai. Sau đó kho số dư bật cờ cần đồng bộ cho tới ảnh chụp kế tiếp. `bindConnection` gọi `useAccount` khi có
   `authenticated` (phát trước `resynced` của phiên mới), và khi có `signedOut` thì bỏ hết kèm `SessionStore.clear()`.
8. **Gateway giả theo đúng gateway thật.** AUTH lại bằng user khác bị từ chối `UNAUTHENTICATED` "user mismatch" rồi
   đóng, giống `ConnectionHandler.onAuth`. Tính tiền bằng `bigint`. Có thêm hành vi `executeThenSilent` (lệnh chạy, tiền
   đã đi, phản hồi mất trên đường về), và nhật ký lệnh ghi user của phiên đã gửi.

## Đổi API

Thay đổi phá tương thích. Hiện chỉ có app kiểm tra nội bộ trong repo dùng hai gói này và đã được sửa theo.

| Trước | Sau |
| --- | --- |
| Không có | `environment: string` bắt buộc trong `ConnectionOptions` |
| `storageKey?: string`, mặc định `bzn.pending-actions` | Bỏ. Thay bằng `storagePrefix?: string`, mặc định `bzn.pending`; khoá thật do thư viện dựng theo chủ |
| `sendAction` trước lần AUTH đầu tiên: lưu, gửi khi sẵn sàng | Từ chối `NotConnectedError`, không lưu |
| `pendingActionCount` trước AUTH: số lệnh trong khoá chung | 0; sau AUTH là số lệnh của chủ đó |
| `new PendingActionStore(storage, key, onPersistError)` | `new PendingActionStore(storage, key, owner, onPersistError)` |
| Không có | `signOut()`, sự kiện `signedOut`, `pendingOwner`, `AccountChangedError`, `pendingActionsKey`, `LEGACY_PENDING_KEY`, `PendingActionStore.quarantineUnowned` |
| `RoomSink`, `BindableConnection` | `RoomSink` cần thêm `useAccount`; `BindableConnection` có thêm sự kiện `signedOut` |

Việc app phải làm:

- Lấy `environment` từ cấu hình đã ký, không gõ tay theo bản dựng.
- Đổi người dùng mà vẫn giữ `Connection` thì gọi `signOut()` **trước khi** `getToken` bắt đầu trả token của người
  khác. Tạo `Connection` mới cũng an toàn vì kho chỉ gắn sau AUTH.
- App nào từng đặt `storageKey` riêng thì gọi `PendingActionStore.quarantineUnowned(storage, khoá cũ)` một lần khi
  khởi động.
- Nhận `AccountChangedError` thì không tạo lệnh mới cho cùng hành động. Lệnh có thể đã chạy, và kết quả sẽ về khi
  tài khoản đó đăng nhập lại.

## Phép kiểm

`T-ACCOUNT` nằm ở `client/packages/net/test/account.test.ts`. Các phép thử chạy với gateway giả và đồng hồ giả. Số dư
của A chọn sao cho đi qua `Number` là lệch: VIN `3·2^53 + 3`, cược `2^53 + 1`, còn lại `2^54 + 2`; XU `2^53 + 3`.

| Ca | Kết quả |
| --- | --- |
| A đặt cược `2^53 + 1` VIN. Server đã trừ tiền, sự kiện số dư đã tới nhưng phản hồi mất; A tắt app. B đăng nhập cùng máy, dùng cùng kho lưu và cùng kho hiển thị: B có 0 lệnh chờ, không gửi lệnh nào của A, thấy VIN 500 và XU 7 của mình (ảnh chụp version 1 của B không bị coi là cũ so với version 2 của A). Lệnh của B vào kho của B và chạy trên phiên của B; kho của A không bị đụng. A quay lại: `bet-a` được gửi lại trên phiên của A, server chạy đúng một lần, A nhận đúng biên nhận gốc. VIN còn `2^54 + 2` và XU `2^53 + 3`, đúng từng đơn vị. Nhật ký server: `bet-a@42`, `bet-b@43`, `bet-a@42` | Đạt |
| Cùng `Connection`, mỗi khung đi mất 200 ms. Cược của A đã chạy ở server, phản hồi còn trên đường thì A `signOut()`. Người chờ của A nhận `AccountChangedError`; có sự kiện `signedOut`; kho hiển thị số dư và phòng trống. `sendAction` bị từ chối (`ClosedError` khi đã dừng, `NotConnectedError` sau `start()` mà chưa AUTH). B vào bằng AUTH (không RESUME). Phản hồi muộn của phiên A bị bỏ, không chốt gì ở kho B. Lệnh của A vẫn ở khoá của A, B không vào lại phòng của A và thấy VIN 500. A đăng nhập lại trên cùng `Connection`: lệnh được gửi lại, server chống trùng, A nhận biên nhận gốc, VIN 900 | Đạt |
| App đổi token sang B mà không gọi `signOut()`, rồi gateway khởi động lại làm mất phiên A. AUTH ra B: người chờ của A nhận `AccountChangedError`, lệnh của A ở lại khoá của A, B không gửi lệnh nào, không vào lại phòng của A, thấy số dư của B | Đạt |
| Kho của B hết dung lượng: lệnh của B bị từ chối `PersistError`, không có khung lệnh nào tới server, dữ liệu của A giữ nguyên từng byte | Đạt |
| Cùng userId, khác môi trường: lệnh chờ ở `staging` không được gửi khi đăng nhập `prod`, và vẫn nằm ở khoá `staging` | Đạt |
| `sendAction` trước lần xác thực đầu tiên: `NotConnectedError`, không lưu, sau khi sẵn sàng cũng không gửi gì | Đạt |
| Khoá cũ `bzn.pending-actions` (định dạng 1): bị cách ly ngay khi tạo `Connection` và được báo qua sự kiện `error` sau khi app kịp đăng ký. Lệnh trong đó không bao giờ được gửi | Đạt |
| Khoá của A chứa dữ liệu ghi chủ khác (sao chép hoặc sửa tay): bị cách ly khi gắn tài khoản, có báo lỗi, không gửi | Đạt |
| `environment` rỗng, thiếu hoặc là chuỗi UTF-16 hỏng: không tạo được `Connection` | Đạt |

Kho lệnh chờ (`actions.test.ts`): dữ liệu định dạng 1 bị cách ly nguyên khối, không nạp lệnh nào. Dữ liệu ghi chủ
khác (môi trường hoặc tài khoản) bị cách ly. Ghi phần cách ly lỗi thì khoá chính giữ nguyên và có báo lỗi. Mỗi chủ
có một khoá riêng, kể cả khi tên môi trường chứa dấu chấm hay ký tự lạ. `quarantineUnowned` gọi lại nhiều lần không
cách ly hai lần. Các phép thử cũ "khởi động lại app" và "gửi lại theo thứ tự" giờ xác thực trước rồi mới mất mạng.

Kho hiển thị (`client/packages/state`):

- Đổi tài khoản thì bỏ số dư của người trước, và ảnh chụp version nhỏ hơn của người sau vẫn được nhận.
- Đăng xuất bỏ hết. Lần gắn đầu tiên mà kho đã có số dư không rõ của ai cũng bỏ.
- Kho phòng bỏ cả sự kiện đang giữ của người trước.
- `bindConnection` bỏ dữ liệu cũ khi `authenticated` đổi tài khoản, trước ảnh chụp của người sau.

Kiểm đột biến: cố ý làm hỏng 10 chỗ, lần lượt từng chỗ, và cả 10 lần đều có phép thử báo lỗi.

| Đột biến | Bị bắt |
| --- | --- |
| Kho số dư không bỏ dữ liệu khi đổi tài khoản | Có |
| Một khoá chung cho mọi tài khoản | Có |
| Đổi tài khoản mà giữ kho cũ | Có |
| `signOut()` giữ phiên (RESUME phiên của người trước) | Có |
| Gateway giả tính tiền qua `Number` | Có |
| Không cách ly khoá cũ | Có |
| Không kiểm chủ khi nạp | Có |
| Đổi tài khoản mà không bỏ phòng đã vào | Có |
| `sendAction` trước AUTH vẫn được nhận | Có |
| Đổi tài khoản mà không từ chối người đang chờ | Có |

Phép thử tích hợp với gateway Java thật (`pnpm --dir client/packages/net exec vitest run -c
vitest.integration.config.ts`): 5 tệp, 8 phép thử đạt; 14 phép thử cần biến môi trường của lab hai cell được bỏ qua.
`t-s4-2-and-more.it.ts` kiểm khoá mới: trước AUTH có 0 lệnh chờ, sau AUTH là 1.
`account-restart.it.ts` dùng phòng và ví thật: A mất phản hồi khi ví đã giữ 100 VIN, ứng dụng dừng, phòng đổi chủ,
B không vào phòng và không thấy lệnh của A. A đăng nhập lại nhận đúng `transferId` ban đầu, chỉ một khoản giữ và
một xác nhận. Trước sửa cùng ca này nhận `ok: false`. Thử kết hợp mã máy chủ E1 với C0 trong bản sao tạm:
`account-restart.it.ts` và `round-slice.it.ts` đều đạt.

Trước khi báo xong:

- `./gradlew build` đạt: 154 phép thử Java, 0 lỗi, 2 bỏ qua như trên nhánh chính.
- `pnpm check`, `pnpm typecheck` và `pnpm proto:lint` đạt.
- `pnpm test` đạt: state 27, protocol 3, net 87.

## Kiểm tra bổ sung ngày 14/12

- Khi dựng lại kết nối, lấy thêm phòng từ kho lệnh của đúng tài khoản, vào phòng và lấy ảnh chụp trước khi gửi lại.
  Nếu chưa từng vào phòng trên đối tượng hiện tại, dùng nội dung JOIN rỗng như cổng hiện tại yêu cầu. Việc từ chối
  JOIN không phải là biên nhận của lệnh tiền. Nếu bị từ chối dứt khoát, lệnh chờ lần `joinRoom` thành công.
- Phòng trả `UNAVAILABLE` ở bước vào hoặc lấy ảnh chụp thì ứng dụng bỏ ảnh cũ qua `resynced.failedRooms`, hẹn thử
  lại **riêng phòng đó** có giãn cách. Khi phục hồi, `roomSnapshot` cập nhật kho và lệnh tiếp tục với mã cũ.
  `connection.test.ts` kiểm phòng lành vẫn đặt cược, không xác thực lại, không vào lại phòng lành lần nữa. Kiểm cả
  trường hợp JOIN bị từ chối rồi người dùng vào lại thành công. Tác vụ và phản hồi cũ bị ràng buộc theo thế hệ kết nối.
- Khi ghi bản cách ly thất bại, không báo đã cách ly và không ghi đè kho gốc trong lần thêm/xoá lệnh kế tiếp. Nếu đã
  sao lưu nhưng xoá khoá cũ thất bại thì lần khởi động tiếp không nhân đôi bản sao. Có ca thử trong `actions.test.ts`.

## Chưa làm

- Dọn kho của tài khoản không đăng nhập lại trên máy. Mỗi khoá chỉ chứa lệnh chưa xong nên nhỏ, nhưng số khoá tăng
  theo số tài khoản từng dùng máy. Khoá `.corrupt` cũng chưa có hạn giữ, và chưa có công cụ cho bộ phận hỗ trợ đọc.
- Hai tab hoặc hai tiến trình dùng chung một khoá cùng lúc vẫn có thể ghi đè lẫn nhau, như trước C0. Khoá theo chủ
  làm việc này hiếm hơn, nhưng chưa có khoá liên tiến trình.
- Mã hoá hoặc dùng kho an toàn của nền tảng cho lệnh chờ trên máy dùng chung: thuộc C1 (`@bzn/platform`).
- App đổi `getToken` sang người khác mà không gọi `signOut()`, trong lúc phiên cũ còn RESUME được, thì kết nối vẫn là
  của người cũ cho tới khi phiên mất. Gateway không cho đổi user trên một phiên, nên tiền không đi sai tài khoản phía
  server, nhưng UI sẽ sai người. Thư viện không tự phát hiện được vì RESUME không dùng token. C1 có thể kiểm thêm định
  danh trong token ở client.
- Lệnh trong khoá cũ lúc nâng cấp không được gửi lại, vì không chứng minh được chủ.
