# Vận hành nhật ký ví trong môi trường thử riêng

Phạm vi được chấp nhận nằm tại [ADR-0060](agile/architecture/decisions/0060-wallet-effect-journal.md). V16 và V17 đi theo đường chuyển lược đồ bình thường. V16 mặc định chưa gắn bộ thu vào các bảng nghiệp vụ. Có thể kiểm tra luồng tích hợp mà không chạm vào cơ sở dữ liệu đang chạy.

Để đo nhiều phòng đồng thời qua hai cổng, xem [bộ thử nhiều phòng](../tools/bench/engine-local/README.md) và [kết quả tích hợp](agile/sprints/ENGINE-MULTIROOM-2026-12-16.md). Phần này dùng cùng cơ chế kiểm toàn sổ.

## Đo lại bằng dữ liệu tạm

Từ gốc kho mã, dùng bộ công cụ của dự án, Docker cục bộ và cổng tự cấp chỉ trên giao diện loopback. Kiểm kê cổng trước mỗi lần chạy. Chạy tuần tự để phép kiểm dọn tài nguyên tạm không nhầm với tiến trình khác. Mỗi lượt tạo cơ sở dữ liệu, hàng đợi NATS và hai cổng kết nối mới. Không cần cấu hình cụm hoặc tài khoản thật.

```bash
ss -ltnp
./gradlew :server:services:wallet:test --tests bzn.wallet.pg.WalletJournalTest
pnpm install --frozen-lockfile
pnpm generate
mkdir -p local
cd client/packages/net
ss -ltnp
BZN_MIXED_BASELINE=0 BZN_MIXED_REPORT=../../../local/journal.json \
  pnpm exec vitest run --config vitest.integration.config.ts test-integration/wallet-journal.it.ts
ss -ltnp
BZN_MIXED_BASELINE=1 BZN_MIXED_REPORT=../../../local/control.json \
  pnpm exec vitest run --config vitest.integration.config.ts test-integration/wallet-journal.it.ts
```

Mặc định có ba tài khoản và bốn kết nối. Để tăng số người, đặt `BZN_MIXED_PLAYERS=24` trước lệnh chạy thử. Phạm vi cấu hình từ 3 tới 64. Mỗi tài khoản bổ sung có 24 lượt chơi, một lần thử gửi lại, một truy vấn lịch sử, bốn lần đọc sảnh trong lúc chơi và một tin tới sảnh hoặc phòng. Có thêm một thiết bị cho người đầu tiên.

Tệp kết quả là tùy chọn, cần tên mới mỗi lượt. Hai chế độ dùng cùng mã và lược đồ. Chế độ đối chứng bỏ qua kích hoạt nhật ký và bộ phát lại. Mỗi người gửi lệnh kế tiếp khi nhận xong phản hồi. Độ trễ đo từ máy khách, gồm cả thời gian máy phát phải chờ CPU. Thời gian tổng bắt đầu sau kết nối và vào phòng, kết thúc khi các lượt chơi, thao tác bàn, truy vấn trong vòng lặp và nhận tin đều hoàn tất. Kiểm số dư cuối, xả các khoản chờ và phát lại nằm ngoài khoảng này.

- `spinsMs` ghi lượt quay mới. Gửi lại cùng mã được kiểm riêng về kết quả. Hai nhóm `firstTurnsMs` và `followingTurnsMs` tách lượt đầu của mỗi người và các lượt còn lại. `lobbyMs` ghi thời gian đọc danh mục khi đang chơi. `chatMs` đo tới khi máy khách khác nhìn thấy tin, có bước thăm dò 20 ms.
- `audit.online` là số lô đã theo kịp trước khi đặt lại bản đối chiếu. `audit.batches` là số lô sau khi dựng lại. Một lô có thể bao gồm nhiều lệnh hoặc chỉ thay đổi do xử lý nền. `audit.backlog` đếm số lô còn thiếu ở cuối.
- `audit.drainMs` bắt đầu khi gọi kiểm cuối, gồm đợi áp dụng bút toán, chuyển tiền, phát sự kiện và kiểm tra bản đối chiếu trực tuyến nếu bật. `audit.replayMs` gồm đọc ảnh, đặt lại và phát đến đuôi, chưa gồm lần rà soát cuối. `audit.bytes` chỉ cộng kích thước cột thay đổi PostgreSQL báo, không gồm chỉ mục, ảnh, bản đối chiếu hay nhật ký ghi trước.

## Dùng bộ lệnh quản trị

Chỉ dùng cơ sở dữ liệu thử riêng, chưa tách lịch sử. Khi có dữ liệu, cần bản sao lưu và quy trình phục hồi trước khi thay đổi. Chuyển lược đồ bằng tài khoản có quyền quản trị. Dùng ứng dụng `cell` của bản phân phối với `BZN_WALLET_DB_URL`, `BZN_WALLET_DB_USER`, `BZN_WALLET_DB_PASSWORD_FILE`. Tệp mật khẩu chỉ chủ sở hữu được đọc. Không ghi bí mật vào tham số dòng lệnh hay báo cáo.

| Lệnh của ứng dụng | Tác dụng |
|---|---|
| `cell migrate` | Cập nhật lược đồ. Kiểm tra có đủ phân vùng hiện hành. |
| `cell journal enable` | Bật đúng một lần khi đã dừng và xả toàn bộ tiến trình ghi. Khóa tạo bộ thu có giới hạn chờ ba giây. Lỗi thì giao dịch bị hủy. |
| `cell journal progress` | In số lô đã ghi, đã dựng, mốc ảnh và số còn chờ. |
| `cell journal follow` | Chạy liên tục trong tiến trình riêng, mỗi trang tối đa 128 lô, nghỉ 50 ms khi đã theo kịp. Lỗi làm dừng. Khởi động lại tiếp tục theo mốc đã ghi. |
| `cell journal project` | Áp dụng tối đa một trang. Có thể chạy lặp để bắt kịp khi không dùng tiến trình theo dõi. |
| `cell journal audit` | Rà toàn sổ, chuỗi mã kiểm tra và các dòng dữ liệu tại cùng một mốc. Nếu còn nợ thì chờ bắt kịp rồi kiểm lại. |
| `cell journal checkpoint` | Rà như trên rồi chụp lại bản đối chiếu cùng mốc và mã kiểm tra. Giữ nguyên lịch sử lô. |
| `cell journal rewind` | Kiểm mã ảnh và đặt lại duy nhất bản đối chiếu. Dừng bộ theo dõi trước để có mốc kiểm tra xác định. Sau đó phát lại và kiểm sổ. |

Khi lỗi chuỗi, ảnh, quyền ghi hoặc số tiền, giữ nguyên dữ liệu và mốc. Không bỏ qua lô lỗi, sửa tay mốc hay gửi lại các lệnh bằng mã mới. Dùng tiến trình theo dõi riêng với quyền đọc nhật ký, quyền cập nhật mốc đối chiếu và bảng đối chiếu. Giới hạn quyền quản trị ở người vận hành. Bảng ghép lô chỉ chứa dữ liệu trong giao dịch, không dùng làm nguồn phục hồi. Việc kiểm hoặc tạo ảnh cần quét toàn sổ, nên thực hiện lúc đã xả tải.

## Thu chi trên sổ

`WalletCashier` chỉ dành cho máy chủ nghiệp vụ đã xác thực. Lưu ý định và UUIDv7 trước khi gọi. Dùng cùng mã, người, loại tiền, cổng, số tiền khi thử lại. Chỉ coi một kết quả trùng là thanh toán thành công nếu trạng thái gốc là `COMMITTED`. Trạng thái `REJECTED` giữ nguyên kể cả sau khi tài khoản được nạp thêm. Nếu kết quả chưa rõ, tra cứu hoặc thử lại đúng mã. Không dùng số dư để suy đoán một lệnh đã thành công.

Nạp qua đường ghi có sẵn. Rút khóa quyền phân vùng và tài khoản người chơi, chỉ trừ số khả dụng, ghi hai bút toán đối ứng, khoản chờ cộng dồn phía cổng và sự kiện số dư trong cùng giao dịch. Chưa có kết nối nhà cung cấp, chuyển khoản ngân hàng hay giao diện cho thiết bị tự nạp rút.
