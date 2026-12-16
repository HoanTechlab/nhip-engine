# Nhiều phòng, nhiều người chơi trên một máy

Ngày 16/12/2026. Bắt đầu từ `88e59bb` trên nhánh `integration/p0.2`. Tiếp nối [đợt kiểm tra ví và chat](WALLET-MIXED-2026-12-16.md). Phạm vi gồm máy chủ, bộ tạo tải và kiểm thử. Giữ nguyên luật chơi và giao thức máy khách. Không triển khai lên cụm đang chạy.

## Mục tiêu và cách kiểm

Một lượt đạt phần nghiệp vụ khi mọi người đều đã kết nối và được đếm đúng một lần, đủ số người ở mỗi phòng, mọi lệnh hoàn tất và không ghi tiền trùng. Dùng hai cổng WebSocket, một hoặc hai nút phòng trong cùng tiến trình, một dịch vụ ví, PostgreSQL 18.7 ghi bền và NATS. Các cơ sở dữ liệu phòng và ví tách tên trên cùng một máy chủ thử. Chỉ dùng tài khoản và tiền thử.

1. Đăng nhập theo đợt 16 người rồi giữ đồng thời tất cả kết nối. Chia đều người theo phòng và qua hai cổng. Đợi danh mục sảnh phản ánh đúng từng phòng.
2. Mỗi người có 1.000 VIN và 80 XU. Mỗi lượt tức thời chi 10 VIN, nhận 2 VIN. Bên nhà đóng thêm 1 VIN vào hũ. Người đầu của mỗi phòng gửi lại một mã cũ và phải nhận đúng biên nhận. Đếm lượt duy nhất, báo số lần gửi lại riêng.
3. Gửi một tin mỗi phòng cùng một tin sảnh khi bắt đầu chơi. Đo tới người thứ hai trong phòng. Mỗi người phải thấy đúng hai tin thuộc hai kênh của mình. Kiểm lịch sử, thử đọc phòng người khác và đọc đủ trang sảnh mỗi sáu lượt ở từng phòng.
4. Đối chiếu số dư từng người, số lệnh qua ví, cặp ý định và kết quả theo phòng, dãy số thứ tự liên tục, tổng hũ và cân đối sổ. Đợi hết lệnh nền, kiểm bản sao cập nhật trực tuyến rồi dựng lại từ ảnh trước tải. Sai ở bước nào thì loại cả lượt.
5. Tách thời gian khởi động, chơi, xả phần việc nền và dựng lại. Lượt phát đều có lịch riêng cho từng thao tác. Nếu lệnh trước chậm, thời gian chờ gửi lệnh sau cũng tính vào độ trễ từ lịch. Xem [cách chạy lại](../../../tools/bench/engine-local/README.md).

## Đã thử gì và quyết định ra sao

Ở một phòng 64 người, mỗi thao tác từng phải chờ hai lần ghi riêng trước và sau khi gọi ví. Cho phép gom các bản ghi cùng loại đang chờ của một phòng, tối đa 64 mục, giảm số lần đi tới cơ sở dữ liệu. Thử tăng số phòng cho thấy hiệu quả phụ thuộc mật độ lệnh từng phòng.

| Mốc thăm dò | Phòng | Người | Lượt duy nhất | Lượt/s | Chơi p99 (ms) | Sảnh p99 (ms) | Chat p99 (ms) |
|---|---:|---:|---:|---:|---:|---:|---:|
| Ban đầu | 1 | 64 | 768 | 101,26 | 700,15 | 1,48 | 35,71 |
| Gom ghi lượt | 1 | 64 | 768 | 564,82 | 166,99 | 9,03 | 56,09 |
| Ban đầu | 8 | 64 | 768 | 437,03 | 307,16 | 21,87 | 218,75 |
| Ban đầu | 32 | 128 | 1.536 | 730,96 | 319,81 | 179,10 | 388,20 |
| Gom ghi lượt | 32 | 128 | 1.536 | 695,46 | 283,15 | 307,53 | 465,01 |
| Gom ghi lượt | 64 | 256 | 3.072 | 670,19 | 486,21 | 1.275,48 | 1.012,18 |
| Thêm ghép trang và gửi tin trong một lần gọi | 64 | 256 | 3.072 | 651,77 | 739,82 | 461,88 | 665,64 |
| Thêm bộ nhận chung và ghép kiểm quyền | 64 | 256 | 3.072 | 746,48 | 484,69 | 163,08 | 620,37 |

Mỗi dòng là một lần phát tối đa trên một nút phòng và hai làn ví. Tiến trình ứng dụng, công cụ tạo tải và dựng mã dùng hai bộ xử lý lô-gic với trần tổng cộng 160% một lõi, tự hạ hạn mức khi nóng. PostgreSQL và NATS ở ngoài hạn mức này. Các lần đo ngắn có biến động. Mức tăng 5,58 lần ở một phòng không áp dụng cho mọi cấu hình. Ở 32 phòng, riêng thay đổi gom ghi còn làm giảm thông lượng trong mẫu này. Với ít mẫu tin hoặc ít lần đọc, p99 có thể bằng lần chậm nhất.

- Sau khi ghép trang, hai lần chạy 64 phòng đều ghi xong 3.072 lượt nhưng có hai yêu cầu chat trả lỗi mỗi lần. Lần có đánh dấu chi tiết ghi nhận cả hai ở 1.079 ms. Đưa các bước gửi tin vào một giao dịch gọi một lần giúp giữ hạn chờ một giây, quyền kênh và chống spam.
- Ở 64 phòng, bộ nhận chung xử lý 3.648 lượt tra quyền bằng 652 truy vấn. Danh mục nhận 804 yêu cầu trang, thực hiện 306 truy vấn. Các bộ đếm gồm cả pha vào phòng. Người đến sau lúc bắt đầu đọc trang được đọc lại.
- Tăng lên 128 phòng, đợt gửi 129 tin vượt hàng 128 việc và có tin hết thời gian chờ. Tăng lên bốn luồng xử lý độc lập giữa kênh và 320 việc tối đa. Cùng kênh vẫn có hạn mức 64 và phục vụ đúng thứ tự. Phần thử lại với 512 người qua đủ 6.144 lượt và 1.024 lượt nhận tin. Loại số tốc độ của mẫu này do bộ đếm hạ xung tăng.
- Bổ sung đường chuyển giữa hai nút. Mẫu 32 phòng, 128 người có 927 lần chuyển và 1.536 lượt duy nhất. Mỗi nút tự kiểm quyền. Thử chặn đường kiểm quyền một phòng cho thấy phòng ở hàng còn lại vẫn nhận người. Lệnh thứ 129 của phòng bị chặn được trả lỗi quá tải rõ ràng.
- Một lần kiểm tra bàn giao thấy thế hệ phòng không di chuyển tăng ngoài dự kiến. Thay việc mở kết nối mới cho từng truy vấn trong bài thử bằng nhóm kết nối như dịch vụ. Dành riêng một kết nối gia hạn trên mỗi tiến trình phòng. Kiểm khi giữ bận cả 12 kết nối còn lại, giữ nguyên điều kiện về thế hệ và thời hạn.

Xem [ADR-0061](../architecture/decisions/0061-multi-room-ingress.md) về thứ tự áp dụng V21 và V22 của nhật ký phòng, rào ghi, khóa chat và ngân sách kết nối.

## Kiểm tra 1.024 người đồng thời

Hai cổng, hai nút, 128 phòng, mỗi phòng tám người và sáu lượt mỗi người. Cấu hình chạy bằng các biến sau khi đã [chuẩn bị môi trường](../../../tools/bench/engine-local/README.md).

```bash
ss -ltnp
cd client/packages/net
BZN_ENGINE_ROOMS=128 BZN_ENGINE_PLAYERS=1024 BZN_ENGINE_NODES=2 \
BZN_ENGINE_TURNS=6 BZN_ENGINE_LANES=2 BZN_ENGINE_RATE=300 \
pnpm exec vitest run -c vitest.integration.config.ts test-integration/multi-room.it.ts
```

- Đủ 6.144 lượt phát trong 20,48 giây theo lịch, 6.132 lượt trả lời trong cửa sổ, 12 lượt hoàn tất muộn. Thử lại 128 mã giao dịch, không phát sinh lần trừ thứ hai. Không có lần từ chối ở đường nhận hoặc ví. Mỗi phòng có 48 ý định và 48 kết quả. Có 4.199 yêu cầu chuyển giữa hai nút.
- Đủ 2.048 lần nhận tin. Số dư sau tải 952 VIN và 80 XU mỗi người. Tổng 974.848 VIN của người chơi và hũ 6.144 VIN. Đối chiếu 22.528 bút toán và phát lại đủ 2.195 lô. Không còn khoản giữ, lệnh treo hoặc lô tồn.
- Giới hạn ứng dụng và bộ tạo tải ở hai bộ xử lý lô-gic, tối đa 115% một lõi và giảm khi máy nóng. PostgreSQL giới hạn riêng hai bộ xử lý lô-gic và 256 MiB bộ đệm dùng chung. NATS ngoài hạn mức. Bộ đếm hạ xung tăng trong lượt này. Chỉ dùng làm bằng chứng tính đúng. p99 từ lịch quan sát được là 387,46 ms, vượt 250 ms của phép thử thăm dò.

## Giới hạn

Đây là bài tích hợp ngắn trên một máy. Hai nút phòng cùng tiến trình và dùng chung hạ tầng, không mô phỏng lỗi mạng giữa các máy vật lý. Chat chỉ phát một đợt, đăng nhập theo nhóm và mỗi người có một lệnh chơi chờ phản hồi. Mốc 1.024 người không phải sức chứa tối đa. K7 vẫn mở theo [kế hoạch gốc](../architecture/ENGINE-1.0-PLAN.md). Đặc biệt còn cần thử nhiều giờ, tải trộn giữ rồi chốt, một phòng rất đông và nhiều máy độc lập có bản sao xác nhận đồng bộ.

## Kiểm tra mã

Lần dựng sau sửa qua 285 ca Java, 136 ca phía máy khách và 20 ca Python. Kiểm tra định dạng, kiểu dữ liệu, giao thức và tương thích ngược đều qua.
