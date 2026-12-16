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
