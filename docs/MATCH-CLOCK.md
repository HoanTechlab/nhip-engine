# Đồng hồ và điều khiển trong phòng có chủ

Bản này dùng [phòng có chủ](LOBBY.md#phòng-có-chủ), hai người chơi trở lên, luật do máy chủ nạp và thư viện `HostedRoom`. Phòng chơi vui và phòng xếp hạng có thể dùng hai cơ chế dưới đây. Xếp hạng cần thêm `StateRules.Scored`. Bàn có ký quỹ vẫn dùng hạn riêng của bàn và giao dịch quyết toán hiện hành.

| Nhu cầu | Giao diện luật | Dữ liệu ứng dụng cần giữ |
| --- | --- | --- |
| Lần lượt thao tác | `StateRules.Timed`, người chơi dương | Mã trận, số lượt, phiên bản, mã hành động |
| Cùng trả lời trong một khoảng | `StateRules.Timed`, người chơi bằng 0 | Cùng bộ thông tin như trên. Mỗi người chỉ có một câu trả lời |
| Di chuyển, điều khiển liên tục | `StateRules.Realtime` | Mã trận, nhịp đã hiển thị, thứ tự điều khiển của bản thân |
| Không giới hạn giờ | `StateRules.Match` | Hợp đồng cũ của `play` |

## Lượt và thời hạn

- `begin(players)` tạo trạng thái riêng, `turn(state)` trả `new Turn(number, player, millis)`. Bắt đầu ở 1 và sang lượt kế tăng đúng 1. Thời lượng từ 100 đến 86.400.000 mili giây. Mã người chơi phải nằm trong danh sách đầu trận.
- Lượt riêng nhận một lệnh hợp lệ rồi kết thúc trận hoặc sang lượt kế. Lượt chung cho phép giữ nguyên số lượt trong khi đợi người khác. Hạn cũ vẫn giữ nguyên. Có thể kết thúc sớm sau khi nhận đủ câu trả lời. Luật nên giữ câu trả lời trong trạng thái riêng tới lúc công bố.
- Với cùng lượt chung, phiên bản do ứng dụng gửi phải thuộc khoảng từ đầu lượt đến bản mới nhất. Hai người cùng quan sát một phiên bản đều có thể trả lời. Cùng người gửi lại cùng mã và dữ liệu thì nhận lại biên nhận. Mặc định đổi mã để trả lời lần thứ hai bị từ chối.
- Với luật cho sửa theo [ADR 0071](agile/architecture/decisions/0071-room-ballots-notices.md), mỗi lần sửa dùng mã mới và phiên bản đã bao gồm lần gửi gần nhất của chính mình. Máy chủ từ chối bản cũ, giữ nguyên hạn, vẫn cho phép nhiều người gửi đồng thời.
- Khi đã đến hạn theo thời gian của kho phòng, máy chủ từ chối lệnh và phiếu đồng ý có thể hủy kết quả. `timeout(state)` do luật định nghĩa, chẳng hạn bỏ qua lượt, chấm phần trả lời đã có hoặc kết thúc trận. Hàm này bắt buộc chuyển lượt hoặc kết thúc. Hạn mới được đặt khi xử lý lượt tiếp theo, kể cả sau gián đoạn.
- `finished`, `view`, `scores`, `forPlayer` giữ nguyên ý nghĩa. Hàm luật chỉ tính toán, không tự đặt đồng hồ, gọi mạng, ghi ví hay gửi sự kiện. Khi thử lại giao dịch, cùng đầu vào phải cho cùng kết quả. Xem [hợp đồng module](ENGINE-MODULES.md).

Ví dụ phía ứng dụng, với `room` là một `HostedRoom` đã tham gia và `actionId` là mã UUIDv7 được tạo một lần cho thao tác.

```ts
const current = (await room.view()).current;
if (current?.stage === "PLAYING" && current.turn > BigInt(0)) {
  const left = room.remainingMs(current);
  if (left !== undefined && left > 0) {
    const updated = await room.playTurn(current, actionId, command, payload);
    render(updated);
  }
}
```

Đồng hồ hiển thị dùng độ lệch ước tính của kết nối. Tại mốc 0, ngừng nhập và chờ ảnh mới. Khi nhận `STALE_STATE`, lấy lại `view()`. Đừng tự gắn câu trả lời cũ vào lượt mới. `onChange` là tín hiệu có thay đổi, có thể trễ vài trăm mili giây và gộp nhiều thay đổi. Với lượt ngắn, chủ động lấy ảnh khi qua hạn. Việc chỉ đọc trạng thái không kéo dài thời gian ngồi trong phòng.

## Mô phỏng liên tục

Máy chủ chạy bước thời gian cố định. Luật trả 20, 30 hoặc 60 từ `ticksPerSecond()`. Trong `step(state, tick, inputs)`, số bước đầu là 1. Mỗi giây mô phỏng có đúng số bước đã chọn. Bộ luật xác nhận định dạng từng mẫu bằng `acceptsInput(payload)`. Với bước thiếu đầu vào, luật chủ động quyết định giữ hướng bao lâu hoặc trở về trung tính. Luật cần giới hạn vận tốc, phạm vi và tần suất thao tác theo trạng thái máy chủ.

Mỗi người gửi một mẫu trạng thái điều khiển thay thế được, tối đa 256 byte. Trong một lần cập nhật chỉ mẫu mới nhất của từng người được dùng, theo thứ tự danh sách đầu trận. Trả `applied=false` cho mẫu hợp lệ được mẫu mới hơn trong cùng lần cập nhật thay thế. Mẫu đã cũ so với mốc bền trả `STALE_STATE`. Số thứ tự tăng dần từ 1, khoảng nhảy tối đa 4.096. Đừng dùng mẫu thay thế cho giao dịch, mua vật phẩm hoặc thao tác bắt buộc thực hiện đúng một lần.

```ts
const current = (await room.view()).current;
if (!current || current.stage !== "PLAYING" || !current.tickHz) throw new Error("Chưa có trận");
let sequence = BigInt(current.inputSequence);
const stop = room.watchLive(BigInt(current.match), frame => {
  draw(frame.publicState, frame.tick);
  if (frame.finished) stop();
}, BigInt(current.tick));

async function sendSample(bytes: Uint8Array) {
  sequence += BigInt(1);
  return room.input(BigInt(current.match), sequence, bytes);
}
```

- Chỉ gửi khi người chơi thực sự điều khiển. Cổng có hạn riêng 65 mẫu/giây, cho phép cụm ngắn 12 mẫu. Mỗi người tối đa 8 mẫu đang chờ trong phòng. Hàng chờ giới hạn 512 mỗi phòng và 4.096 mỗi nút. Quá 250 ms trong hàng chờ thì loại mẫu. Khi mạng trễ, ưu tiên gửi trạng thái mới.
- Ảnh phát là ảnh đầy đủ phần công khai, tối đa 16 KiB. Người xem không có quyền điều khiển. Máy khách bỏ ảnh lặp, sai phòng, sai trận hoặc đảo thứ tự. Ảnh có thể bị bỏ qua khi đường ra nghẽn. Dùng `onChange` và `view()` để xác nhận kết thúc kể cả khi lỡ ảnh cuối.
- Sau kết nối lại, dừng hàm theo dõi cũ, đọc lại ảnh, đặt mốc nhịp và số thứ tự riêng rồi tạo theo dõi mới. Khi rời phòng hoặc đổi trận, gọi `stop()`. Khi chơi lại theo phiếu, mã trận mới có mốc điều khiển mới. Tránh hai thiết bị cùng điều khiển một tài khoản.
- Phát lại lấy tối đa bốn ảnh mỗi giây mô phỏng cùng ảnh đầu và cuối. Giới hạn 4.096 của [chính sách phát lại](agile/architecture/decisions/0063-ranked-team-replay.md) vẫn áp dụng. Trận dài khoảng 17 phút trở lên có thể mất toàn bộ bản phát lại. Lịch sử và điểm vẫn giữ.
- Phạm vi đã có là mô phỏng máy chủ, truyền mẫu và ảnh qua WebSocket. Nội suy hiển thị, dự đoán chuyển động, bù độ trễ theo loại tương tác và vật lý riêng do lớp trò chơi quyết định.

## Đưa vào sử dụng

Chạy di chuyển kho nhật ký V25 trước, nâng đồng bộ dịch vụ phòng và cổng, cập nhật thư viện ứng dụng rồi mới bật luật mới trên phòng trống đã cấp ghế và bật quản lý phòng. Tăng phiên bản luật khi đổi kiểu đồng hồ hoặc tần số. Không trộn các phiên bản xử lý lệnh cũ và mới trong khi có trận dùng đồng hồ. Trước khi quay lui, ngừng mở trận mới và để trận hiện có chốt trên bản đang chạy. Giữ nguyên các trường dữ liệu đã bổ sung.

Xem [quyết định kiến trúc](agile/architecture/decisions/0064-match-clock.md), [đo thực tế](agile/sprints/ENGINE-CLOCK-2026-12-16.md) và [kiểm tra vận hành](ENGINE-QUALIFICATION.md).
