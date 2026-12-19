# Vận hành mục Game

Server Hub có mục **Game** tại `/game/` sau đăng nhập. Người chơi mở [danh mục công khai](https://game.hoanit.io.vn/) và [Gián Điệp](https://game.hoanit.io.vn/gian-diep/) trực tiếp. Hub không chuyển cookie tài khoản quản trị cho game. Người chơi có thể đăng ký, đăng nhập bằng mật khẩu, đăng xuất hoặc chơi ngay với tư cách khách. Cụm này chạy định danh độc lập và chưa kết nối sổ ví. Quy tắc sở hữu tài khoản và ví nằm trong [quyết định 0074](../../docs/agile/architecture/decisions/0074-player-account.md).

## Đường đi

Cấu hình một [ứng dụng HTTP của Cloudflare Tunnel](https://developers.cloudflare.com/cloudflare-one/networks/connectors/cloudflare-tunnel/routing-to-tunnel/protocols/) với hostname `game.hoanit.io.vn`, không đặt đường dẫn, đích `http://127.0.0.1:3087`. Giữ nguyên Host. Nginx chỉ lắng nghe tại địa chỉ nội bộ. Chuyển HTTP sang HTTPS và kiểm tra Origin cho API cùng [WebSocket](https://developers.cloudflare.com/network/websockets/).

| Thành phần | Cổng nội bộ | Phạm vi |
| --- | --- | --- |
| Web | 3087 | Phục vụ danh mục và tài nguyên web từ thư mục `www`. Chỉ cổng này nhận Tunnel |
| Định danh | 3088 | `/identity/account/{register,login,session}`, `/identity/{guest,refresh,logout}`. Kiểm tra ở `/health` |
| Gateway | 3089 | `/ws` qua WSS. Xác thực người chơi, truyền lệnh, sự kiện và báo hiệu |
| PostgreSQL | 3090 | Kho phòng và kho định danh tách quyền truy cập |
| NATS | 3091 | Truyền thông điệp trong cụm. Dịch vụ `region` trả lời kiểm tra kết nối |

Dùng `ss -ltunp` trước khi khởi động hoặc thay đổi cổng. Cụm dùng các dịch vụ systemd của người dùng `bzn-games@identity`, `bzn-games@gateway`, `bzn-games@rooms`, `bzn-games@web` và [Compose](compose.yaml) riêng. Biến `BZN_STATE` trỏ tới vùng riêng `bzn-games` trong XDG_STATE_HOME. Mật khẩu, khóa ký, cấu hình NATS và TURN nằm ngoài mã nguồn.

Thông báo dùng lại NATS nội bộ và kết nối sẵn có của mỗi người chơi. [Hướng dẫn triển khai hộp thư và thông báo nền](NOTIFICATIONS.md) bao gồm nâng cấp V5, V6, điều kiện bật Web Push và Firebase, kiểm thử và quay lui.

## Bản phát hành

1. Chạy các kiểm tra chuẩn của kho mã. Tạo bản cài Java bằng Gradle với các tác vụ `:server:services:identity:installDist`, `:server:services:gateway:installDist`, `:server:services:cell:installDist`, `:server:games:spy:jar`. Mỗi bản phát hành giữ thư mục `identity`, `gateway`, `cell` cùng `cell/lib/spy.jar`. Không ghi đè gói luật khác đang chạy trên một phòng.
2. Trong bản phát hành có [service.sh](service.sh), `java-home`, `hostname`, các thư mục `temp`, `www` và `games.conf` kết xuất từ [mẫu Nginx](games.conf.in) với `GAME_HOST` là tên miền thật. Dùng `nginx -t` với đúng thư mục gốc và cấu hình của bản này trước khi đổi.
3. Cơ sở dữ liệu `guests` và `rooms` thuộc hai tài khoản giới hạn riêng. Dịch vụ định danh dùng khóa ký EC riêng và cho phép khách. Gateway chỉ sử dụng bộ khóa công khai lấy từ `/identity/jwks` nội bộ. Với kho phòng mới, chạy `bash service.sh migrate` rồi [cấp ghế](provision.sql) khi chưa có người chơi. Mỗi phòng 6100–6115 có 12 ghế và thời hạn không hoạt động 300 giây.
4. Sau `pnpm generate`, chạy `pnpm --filter @bzn/lobby build` và `pnpm --filter @bzn/spy exec vite build --base=/gian-diep/`. Chép nội dung `client/packages/lobby/dist` vào `www` và `client/packages/spy/dist` vào `www/gian-diep`. Đưa tài nguyên có mã băm lên trước, sau đó đổi tệp HTML nguyên tử. Không phục vụ `dev/dist` trên Internet.
5. Với game tiếp theo, dành đường dẫn và dải phòng riêng, đăng ký luật, khai báo tệp tĩnh được phục vụ, thêm thẻ vào danh mục và cập nhật bản hiển thị tại Server Hub. Giữ bản phát hành trước để hoàn tác. Không xóa volume dữ liệu khi đổi phiên bản.

## Tài khoản sảnh chung

Đợt HUB-2 bổ sung [hướng dẫn bật Google và Facebook](ACCOUNT-SETUP.md), [luồng quản lý tài khoản](../../docs/agile/tasks/PLAYER-ACCESS.md) và [kế hoạch thông báo](../../docs/agile/tasks/FIREBASE-NOTIFICATIONS.md). Bản [V4](../../server/services/identity/src/main/resources/db/identity/V4__player_access.sql) thêm liên kết, mã khôi phục và phiếu xác minh có hạn. Không hạ dịch vụ định danh xuống V3 nếu đã có người dùng chỉ đăng nhập qua OAuth.

Nginx chỉ chuyển tiếp GET đến hai đường nhận kết quả của Google và Facebook. Các lệnh thay đổi hồ sơ, mật khẩu, mã khôi phục, phiên, thêm và gỡ liên kết dùng POST cùng nguồn. Cài [oauth.py](oauth.py) dưới tên `bzn-game-oauth` ở thư mục lệnh cá nhân của tài khoản vận hành, cấp quyền 0700. Chạy không tham số để xem trạng thái. Chỉ lưu khóa riêng trên máy chủ.

Sao lưu dữ liệu định danh trước khi cập nhật. Dịch vụ tự áp dụng các bản nâng cấp, gồm [bản nâng cấp V3](../../server/services/identity/src/main/resources/db/identity/V3__player_accounts.sql). Tài khoản cũ giữ phương thức yêu cầu mã xác minh một lần. Bản công khai dùng `BZN_ID_PASSWORD_LOGIN=true` trong [service.sh](service.sh), đăng nhập bằng mật khẩu cho tài khoản đăng ký từ sảnh. Giữ tuyến xác minh cũ và hộp thư thử nghiệm ngoài phạm vi công khai. Cả Nginx và dịch vụ đều kiểm tra nguồn yêu cầu.

Giữ nguyên bộ khóa ký, tên miền, kho định danh và kho phòng khi phát hành. Chờ các phòng trống nếu phải khởi động lại dịch vụ web. Kiểm tra cổng trước khi khởi động, sau đó kiểm tra tiến trình sở hữu cổng, `/health` và yêu cầu POST đến `/identity/account/session` từ cùng nguồn. Không cần khởi động lại phòng hoặc cổng kết nối nếu chỉ nâng cấp phần định danh và giao diện.

Khi cần quay lui, dùng bản giao diện, cấu hình Nginx và dịch vụ định danh trước đó. Giữ dữ liệu V3. Bản chỉ hỗ trợ khách sẽ ẩn đăng nhập. Không khôi phục bản sao cũ đè lên các tài khoản vừa tạo.

## Xác minh

```bash
ss -ltunp
systemctl --user is-active bzn-games@{web,identity,rooms,gateway}
curl -fsS --retry 3 https://game.hoanit.io.vn/health
BZN_GAMES_QA_ORIGIN=https://game.hoanit.io.vn pnpm --filter @bzn/spy exec playwright test browser/public.spec.ts --project=chromium
```

Dùng cụm thử HTTPS riêng với cơ sở dữ liệu tạm và cổng đã kiểm tra. Đặt `BZN_LOBBY_QA_ORIGIN` thành địa chỉ của cụm tại `127.0.0.1` rồi chạy `pnpm --filter @bzn/lobby test:browser`. Kịch bản tạo một tài khoản thử và không nhận tên miền công khai.

Trạng thái HTTP chỉ kiểm tra dịch vụ định danh. Hai kịch bản trình duyệt kiểm tra trọn tuyến bằng các phiên khách. Kịch bản đầu kiểm tra danh sách công khai, liên kết, tin nhắn trong phòng và quyền người xem. Kịch bản sau kiểm tra ẩn phòng riêng, từ chối mã và chấp nhận vé người chơi. Mỗi kịch bản tự rời phòng sau khi thử. Nếu máy chủ sẵn sàng mà trình duyệt báo không tìm thấy tên miền, so sánh bản ghi A và AAAA ở DNS mạng hiện tại và DNS công cộng, kiểm tra lại sau khi bộ nhớ đệm cập nhật.

Đặt thêm `BZN_GAMES_QA_WHITE=1` để mở một phòng riêng bằng sáu phiên khách. Bài kiểm tra dùng vé mời riêng, kiểm tra thông báo chia vai, chờ hết hạn bầu, cho Mr. White đoán đúng, đối chiếu điểm của cả sáu người và kiểm tra thông báo rời phòng. `BZN_GAMES_QA_ROUND=1` bật thêm ván ba người, `BZN_GAMES_QA_VOICE=1` bật kiểm tra thoại.

## Thoại

[Hướng dẫn thoại](../../docs/VOICE.md) mô tả hai lựa chọn TURN. Để dùng coturn, chuẩn bị `turn-urls` và `turn-secret` trong thư mục trạng thái. Nếu chọn Cloudflare Realtime TURN, chạy `bzn-game-turn` đã cài từ [turn.py](turn.py) ở terminal máy chủ. Hai giá trị nhập ẩn là mã khóa TURN và token TURN. Không dùng khóa Tunnel hoặc token quản trị toàn tài khoản. Lệnh kiểm tra cấp quyền tạm thời trước khi lưu, kiểm tra phòng trống và khởi động lại dịch vụ phòng. `bzn-game-turn --status` chỉ kiểm tra sự hiện diện của tệp. Dịch vụ này có thể phát sinh chi phí.

Khi chưa cấu hình TURN, dịch vụ phòng một nút đã bật `BZN_VOICE_SOCKET=1` để truyền tiếng qua kết nối WSS sẵn có. Không mở thêm cổng. Chỉ người đã vào thoại được nghe nhau. Máy chủ chuyển tiếng có thể xử lý âm thanh, không lưu bản ghi. Khi cấu hình TURN, WebRTC qua TURN được ưu tiên. Kiểm tra hai thiết bị khác mạng trước khi công bố thoại sẵn sàng.


Đặt cả `BZN_GAMES_QA_ROUND=1` và `BZN_GAMES_QA_HANDOVER=1` để thử hủy rồi sẵn sàng lại, chờ đủ 45 giây và bắt đầu bằng chủ mới ngay trong ván ba người.

## Nâng phòng từ luật 4 lên 5

1. Thử trên bản sao dữ liệu trước. Khi cụm trống, kiểm tra phiên bản 4 và mã băm của gói đang chạy, đóng nhận người bằng `DRAIN` trong giao dịch kiểm tra phòng trống. Dừng dịch vụ phòng, sao lưu dữ liệu và chờ quyền sở hữu cũ hết hạn.
2. Áp dụng V29 qua `JournalSchema.migrate`. [Nâng luật](../../docs/ENGINE-MODULES.md#nâng-luật-trong-bảo-trì) từng phòng bằng số thứ tự mới nhất sau khi dừng. Kiểm tra mã băm phiên bản 5 và sức chứa 12 ghế ở cả 16 phòng. Khi tiếp tục một lần nâng dở, chỉ nâng các phòng còn ở bản 4.
3. Cập nhật gói dịch vụ phòng, giao thức và web. Chờ máy chủ nhận đủ 16 phòng rồi mở bằng `OPEN`. Xác minh bằng phòng riêng ba người như trên. Các thẻ cũ cần tải lại để thấy hạn bắt đầu và nút dành cho chủ phòng.

## Nâng phòng từ luật 3 lên 4

1. Kiểm tra không còn thành viên, ván đang chơi hay ghế bận. Sao lưu dữ liệu và bản phát hành. Đóng nhận người cho 16 phòng bằng `DRAIN` rồi dừng dịch vụ phòng. Chờ quyền sở hữu cũ hết hạn.
2. Dùng `JournalSchema.migrate` trong gói mới để chạy V27 và V28 trên kho phòng. V27 bổ sung chỉ mục kiểm tra thao tác sửa phiếu. V28 lưu thông báo hệ thống theo nhóm. Giữ nguyên dung lượng 12 ghế của bản 3.
3. [Nâng luật](../../docs/ENGINE-MODULES.md#nâng-luật-trong-bảo-trì) cho từng phòng theo `room_head.last_seq` đọc **sau khi dừng**. Kiểm tra đúng mã băm gói mới, đủ 16 phòng phiên bản 4. Nếu bị gián đoạn, kiểm tra lịch sử gói và chỉ nâng tiếp phòng còn ở bản 3.
4. Cập nhật dịch vụ phòng, giao thức và web cùng đợt. Xác nhận máy chủ nhận lại đủ 16 phòng, mở bằng `OPEN` rồi kiểm tra trên web. Hướng dẫn người đang giữ thẻ trình duyệt cũ tải lại trang để thấy nút bầu và thẻ Mr. White.

## Nâng phòng từ luật 2 lên 3

Kiểm tra cụm trống và sao lưu cơ sở dữ liệu cùng gói cũ. Đóng nhận người cho đủ 16 phòng theo [quy trình nâng luật](../../docs/ENGINE-MODULES.md#nâng-luật-trong-bảo-trì). Nâng từng phòng với số thứ tự thực tế của chính phòng đó. Chạy [mở rộng số ghế](expand-spy-seats.sql) khi tất cả đã ở luật 3 và vẫn đóng. Kiểm tra đủ 16 dòng với 12 ghế trước khi mở lại. Cập nhật cùng đợt thư viện giao thức, dịch vụ phòng, tập lệnh khởi động và tệp web. Không dùng lại bước cấp phòng mới để thay đổi dung lượng phòng cũ.
