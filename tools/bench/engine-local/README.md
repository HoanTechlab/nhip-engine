# Đo nhiều phòng trên một máy

Vòng thử dùng hai cổng WebSocket, một hoặc hai nút phòng, một ví và dữ liệu tạm. Mỗi lần tạo mới PostgreSQL và NATS qua Docker, bật ghi bền và nhật ký đối chiếu ví. Dùng luật thử có sẵn. Không cần triển khai cụm hay cung cấp khóa thật.

## Chuẩn bị

Dùng Linux có lệnh `ss`, Docker cục bộ, Python 3, JDK 25 và bộ công cụ JavaScript của dự án. Tại gốc kho mã, kiểm tra tài nguyên máy, cổng đang dùng và tạo thư viện giao thức trước khi đo.

```bash
ss -ltnp
pnpm install --frozen-lockfile
pnpm generate
python3 -B -m unittest discover -s tools/bench/engine-local
python3 -B tools/bench/engine-local/loop.py --rooms 32 --players 128 --turns 12 --nodes 2 --lanes 1,2 --repeat 2 --rates 200,300
```

Mỗi lượt kiểm kê cổng TCP. Bộ thử tự chọn cổng trống, chỉ nghe trên máy cục bộ và kiểm tra dịch vụ bằng yêu cầu thật. Kết quả nằm trong thư mục mới dưới `local/`. Chỉ dùng `summary.json` khi có đủ mẫu. Không công bố nhật ký thô của máy thử.

## Cách đọc

- Mỗi người vào sảnh và phòng, giữ kết nối, gửi từng lượt có tiền rồi chờ phản hồi. Khi phát tối đa, lượt tiếp theo bắt đầu sau lượt trước. Phần đăng nhập theo đợt 16 người và kiểm cuối tách khỏi thời gian chơi.
- Mỗi phòng có một người gửi lại mã thao tác đầu tiên và đọc đủ danh mục mỗi sáu lượt. Một tin được gửi ở mỗi phòng và một tin ở sảnh vào đầu pha chơi. Kiểm đủ hai tin đúng kênh ở từng người, đối chiếu lịch sử và thử đọc chéo phòng. Độ trễ chat đo tại người thứ hai của mỗi phòng.
- `--lanes` là danh sách số làn xử lý ví. Đảo thứ tự ở lần lặp kế tiếp. Lấy thông lượng của lần chậm nhất ở mỗi cấu hình rồi chọn giá trị lớn nhất. Nếu hòa, ưu tiên p99 xấu nhất thấp hơn rồi đến số làn ít hơn. Không ghi cấu hình vào dịch vụ. Một lần lặp chỉ cho kết quả thăm dò.
- `--rates` là các mức lượt chơi mỗi giây theo thứ tự tăng. Nếu bỏ qua tham số này thì chỉ thực hiện phần so sánh. Từng lượt có thời điểm dự kiến cố định. Khi người chơi còn đợi lượt trước, gửi bù và tính cả thời gian chậm. `sentInWindow` đếm lượt đã phát trong cửa sổ. `doneInWindow` đếm lượt hoàn tất trong cửa sổ. `perSecond` chia số lượt cho toàn thời gian chơi, gồm phần hoàn tất muộn. `fromSchedule` tính từ lúc dự kiến, `spin` tính từ lúc gửi thực tế, `dispatchLag` là phần chậm trước khi gửi.
- Nếu có một lần dưới 98% hoàn tất trong cửa sổ hoặc p99 từ lịch vượt `--p99-ms` (mặc định 250 ms), thử các cấu hình còn lại theo thứ hạng. Ưu tiên cấu hình đã qua ở mức kế tiếp. Dừng tăng tải khi không cấu hình nào qua. Mã thoát 2 báo chưa qua mức cuối. Đây là tiêu chí thăm dò cục bộ. Các [điều kiện nghiệm thu](../../../docs/agile/architecture/ENGINE-1.0-PLAN.md) giữ nguyên.
- Nếu mất lệnh, lệch tiền, sai kênh, thiếu bằng chứng hoặc phát hiện bộ đếm hạ xung vì nhiệt tăng, vòng thử dừng với lỗi. Máy không cung cấp bộ đếm cần giám sát nhiệt riêng. Mã thoát thành công không đồng nghĩa máy còn dư tài nguyên.
- Tối đa 256 phòng, 1.024 người, 100 lượt mỗi người, 8 làn ví. Mỗi lịch phát tối đa 150 giây. Đây là giới hạn của bộ thử. Không dùng số người của một lần thử ngắn để ước lượng sức tải cụm.

Xem [quyết định kiến trúc](../../../docs/agile/architecture/decisions/0061-multi-room-ingress.md) và [số liệu thí nghiệm](../../../docs/agile/sprints/ENGINE-MULTIROOM-2026-12-16.md).

## So hai bản mã theo cặp

Dùng [paired.py](paired.py) để kiểm lại mốc NH-04 trên cùng máy. Tạo hai thư mục làm việc sạch, tách khỏi nhánh đang phát triển. Mỗi thư mục cần cài thư viện và tạo mã giao thức trước khi đo. Thay mã phiên bản khi kiểm lần sau. Hai bản cần có cùng nội dung tệp kịch bản `multi-room.it.ts`.

```bash
ss -ltnp
git worktree add --detach ../nhip-before f4a12bd
git worktree add --detach ../nhip-after 2319ec0
for tree in ../nhip-before ../nhip-after; do
  (cd "$tree" && pnpm install --frozen-lockfile && pnpm generate)
done
python3 -B tools/bench/engine-local/paired.py ../nhip-before ../nhip-after \
  --pairs 4 --rate 60 --pause 12 --retry-hot 2
```

Bộ đo chạy 8 phòng, 32 người, 8 lượt mỗi người, hai nút thực sự giữ phòng và một làn ví. Chạy bốn cặp phát tối đa, sau đó bốn cặp phát theo lịch. Trong mỗi chế độ, luân phiên thứ tự bản trước và bản sau. Mỗi lượt khởi tạo cụm thử mới. Giữ nguyên các kiểm tra của [vòng đo](loop.py). Chỉ chạy trên máy có bộ đếm hạ xung theo nhiệt.

- `--pause` là số giây nghỉ giữa hai lượt. Nếu có hạ xung, bỏ cả cặp, nghỉ thêm 30 giây và đo lại đúng thứ tự, tối đa `--retry-hot` lần. Lỗi nghiệp vụ hoặc thiếu bằng chứng dừng ngay. Các cặp bị loại do nhiệt nằm trong `discarded`.
- `summary.json` trong thư mục kết quả chứa hai mã Git, từng mẫu và hai bảng tổng hợp. `medianPairedSpeedChangePct` và `medianPairedP99ChangePct` lấy trung vị phần trăm thay đổi từng cặp, tính theo 100 × (bản sau / bản trước − 1). Ghi riêng trung vị mỗi bản và số cặp bản sau tốt hơn. Với thông lượng, cao hơn là tốt hơn. Với độ trễ, thấp hơn là tốt hơn.
- Tỷ lệ đúng hạn và p99 tối đa 250 mili giây áp dụng riêng cho mức phát theo lịch. Mã thoát 2 nếu ít nhất một bản không đạt. Một cặp nhanh hơn hay một mức thấp nhất giữa các ngày chưa đủ để kết luận hồi quy. Kiểm tải nền, mức dao động và từng cặp trước khi thay đổi cấu hình chạy thật.

## Chạy bền nhiều giờ

Sau bước chuẩn bị, chạy từ gốc kho. Bài đo tạo các dịch vụ thử riêng. Không dùng ví thật, tên miền hoặc cụm đang phục vụ người chơi. Cần quyền chạy Docker và các ảnh theo ma trận hỗ trợ. Giữ máy hoạt động suốt phiên.

```bash
python3 -B tools/bench/engine-local/soak.py --seconds 32 --summary local/kiem-tra-nhanh.json
python3 -B tools/bench/engine-local/soak.py --seconds 7200 --summary local/doi-soat-hai-gio.json
```

Tệp tóm tắt phải là tệp mới trong `local/`. Mỗi lần chạy in đường dẫn tương đối tới tệp cửa sổ riêng. Dùng đường dẫn đó thay cho `local/soak-MA/windows.jsonl` trong hai lệnh sau. Lệnh đầu dùng để theo dõi, lệnh sau dùng để kiểm tra khi kết thúc.

```bash
python3 -B tools/bench/engine-local/soak.py --seconds 7200 --check local/soak-MA/windows.jsonl --progress
python3 -B tools/bench/engine-local/soak.py --seconds 7200 --check local/soak-MA/windows.jsonl
```

### Kịch bản

- 128 kết nối thật, hai cổng WebSocket, hai nút phòng, 16 phòng tải và một phòng có chủ hoạt động xen kẽ. Kho PostgreSQL ghi bền, bộ chuyển tin NATS và một luồng ghi ví. Mỗi cửa sổ 16 giây phát 128 lượt cách nhau 125 mili giây, gửi lại nguyên một lệnh và kiểm tra cùng biên nhận.
- Mỗi cửa sổ có 16 lần xem sảnh, 16 tin phòng và một tin sảnh. Kiểm số bản tin đến máy khách. Sau mỗi 15 cửa sổ, 128 kết nối xác thực lại. Luân phiên một trận đội và một trận ghép theo mùa, kết thúc và đọc phát lại. Trận đội kiểm tin chỉ đến đúng người. Trận ghép thử gửi lại lệnh chốt trận.
- Ví thử mở 100.000 VIN và 80 XU mỗi người. Mỗi lượt chi 10, nhận lại 2. Kết thúc hai giờ phải có 450 cửa sổ, 57.600 lượt duy nhất, 450 lần thử lại, mỗi người còn 96.400 VIN và 80 XU. Chờ ghi hết, dựng lại sổ ví và so sánh. Tổng bút toán mong đợi là 173.312.
- Dùng thời lượng 32–86.400 giây. Thời lượng lẻ làm tròn lên đủ cửa sổ. Chỉ `multiHour=true` khi yêu cầu từ 7.200 giây, đủ lịch và kiểm tra cuối phiên thành công. Thời gian chuẩn bị và dựng lại sổ tính riêng.

### Đọc kết quả

Chỉ công nhận khi lệnh chạy trả mã 0, `status` bằng `passed` và đã dọn tài nguyên phiên thử. `running` và `draining` là trạng thái trung gian. Không dùng `--progress` làm điều kiện nghiệm thu. Thiếu một cửa sổ, tin nhắn, lượt gửi lại hoặc có số dư sai đều làm kiểm tra thất bại.

`spin` đo từ lúc gọi. `scheduled` đo từ lịch dự kiến, bao gồm chậm phát và xác thực lại. `p99` là mức mà 99% mẫu không vượt quá, tính trên toàn phiên. `worstWindowP99Ms` lấy giá trị cao nhất của từng cửa sổ. `lateWindows` đếm số cửa sổ hoàn thành sau mốc 16 giây của chính nó. `intervals` gom tối đa 30 cửa sổ, tương đương tám phút, để theo dõi biến động. `clientRssMiB` chỉ là bộ nhớ của tiến trình tạo tải. Thời gian `ledger.replayMs` là thời gian dựng lại sổ ví, độc lập với thao tác xem lại trận.

Mức 8 lượt mỗi giây kiểm tra tính liên tục, quyền và đối soát ở một nhịp cố định. Dùng `loop.py` để dò giới hạn công suất riêng. Giữ kết quả thô ngoài Git, không đưa đường dẫn máy, thông tin tài khoản hay biến môi trường vào báo cáo.

### Thêm Nối Từ vào bài bền

Tùy chọn `--word-chain` biên dịch gói luật mẫu bên ngoài rồi chạy một ván Nối Từ trong mỗi cửa sổ 16 giây, cùng lúc với trận đội hoặc trận ghép mùa. Giữ nguyên 128 kết nối, 16 phòng tải, hai cổng, hai nút, số lệnh ví và điều kiện đối soát. Từ gốc kho, sau khi chuẩn bị thư viện và tạo mã giao thức, có thể kiểm nhanh bằng lệnh dưới đây.

```bash
ss -ltnp
python3 -B tools/bench/engine-local/soak.py --seconds 32 --word-chain --summary local/noi-tu-32.json
```

- Dùng lại một mã phòng. Ván lẻ có hai người, ván chẵn có bốn. Thử lại mã mở phòng, gửi lại từ đầu ván, so biên nhận, kiểm cả chín khung phát lại, rời hết và thử dùng lại mã mở cũ. Đọc danh sách sau khi dọn. Không để mã phòng cũ mang sang nhóm sau.
- Chính người mở phòng gửi lượt ví đã có trong lịch sau từ đầu tiên. Kiểm ván và hạn trước và sau lượt ví. Nếu mở phòng chậm, phần chờ vẫn tính vào độ trễ từ lịch. Không sử dụng số liệu có thêm Nối Từ làm mốc tương đương bài không có trò này.
- Sau mỗi cửa sổ, đọc kho phòng để xác nhận không còn chủ, ván hoạt động, thành viên đang chơi hoặc xem, ghế chưa trả. Đếm đúng bảy lệnh đã ghi trong ván cuối. Bộ đếm `maxCleanupMs` bắt đầu trước khi người đầu rời phòng, kết thúc sau khi thử lại mã cũ và đọc danh mục. Thiết bị không cần chờ xóa lịch sử ván hay biên nhận còn hạn.
- `heapBytes` đo bộ nhớ cấp cho đối tượng đang sử dụng trong máy ảo Java của cụm thử, gồm cả dữ liệu chờ dọn. `clientRssMiB` đo bộ nhớ thường trú của tiến trình tạo tải. Hai đại lượng khác nhau. Theo dõi `maxWalletBacklog` cùng số còn chờ tại đối soát cuối. Không kết luận rò bộ nhớ từ hai lần đọc đầu và cuối.
- Dùng thêm `--word-chain` khi đọc lại bằng `--check` nếu cần bắt buộc có bằng chứng trò mẫu. Giữ tên tệp đầu ra mới cho từng lần. Đặt `--seconds 256` để đi qua mốc xác thực lại đầu tiên. Đặt `--seconds 7200` trên máy thử tách biệt để kiểm đủ hai giờ. Phiên ngắn không đạt điều kiện nhiều giờ.

## Phòng thời gian thực

Từ gốc kho mã, sau khi tạo mã giao thức, chạy với Docker, JDK 25 và pnpm của dự án.

```bash
ss -ltnH
pnpm --dir client/packages/net exec vitest run -c vitest.integration.config.ts test-integration/live-clock.it.ts
python3 -B tools/bench/engine-local/live.py --rooms 2,4,8 --seconds 30 --hz 20 --repeat 2
```

Mỗi phòng có hai kết nối qua hai cổng, hai nút chia các phòng. Một bộ đếm thử 60 nhịp/giây xác nhận mẫu điều khiển qua WebSocket và so kết quả máy chủ với tổng mẫu được áp của hai người. `--hz` là nhịp gửi của mỗi người. Tăng theo mức phòng, mỗi lần dựng môi trường riêng. Ghi cả lần trượt xuống thư mục mới dưới `local/`. Nhịp mô phỏng và nhịp ảnh lấy từ kết nối thấp nhất. Độ trễ tính từ lịch gửi đến phản hồi sau ghi. `atEnd` tính những mẫu còn chờ khi dừng phát, cuối bài vẫn phải nhận đủ.

Điều kiện thăm dò gồm không sai kết quả, không lỡ nguyên một chu kỳ gửi, không mất phản hồi, không lỗi, ít nhất 99% mẫu được áp, tối thiểu 58 bước và 50 ảnh/giây, p99 dưới 50 ms. Thiếu bộ đếm hạ xung Linux hoặc có hạ xung thì dừng tăng mức. Mã thoát 2 báo trượt tiêu chí. Bài tích hợp riêng vẫn đo được trên máy thiếu cảm biến. Xem [phạm vi tải và phục hồi cần đo trên hạ tầng đích](../../../docs/ENGINE-QUALIFICATION.md).
