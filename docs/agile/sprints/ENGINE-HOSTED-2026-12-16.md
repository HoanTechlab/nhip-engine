# Phòng có chủ, phiên khách và vòng đời trận

Ngày 16/12/2026. Nền tích hợp `ab77480`. Thực hiện theo [kế hoạch đã duyệt](../architecture/ENGINE-GENERAL-2026-12-16.md) và [ADR-0062](../architecture/decisions/0062-hosted-rooms.md). Chỉ thay đổi engine, thư viện kết nối, công cụ thử và tài liệu. Không thêm trò chơi hay triển khai lên cụm đang phục vụ.

## Tiêu chí và cách kiểm

| Tình huống | Kết quả cần giữ |
| --- | --- |
| Nhiều người hết hạn cùng lúc | Chỉ thành viên còn hạn mới có thể thành chủ. Mỗi người hết hạn có đúng một bản ghi rời. Nếu trống thì không có chủ. |
| Chủ rời khi còn người quan sát | Có thể chuyển quyền cho người quan sát. Quyền này không tự cấp ghế, phiếu hoặc trạng thái cá nhân. |
| Mất mạng hoặc hai thiết bị | Một tài khoản dùng chung một lần tham gia. Sự kiện cũ không gỡ người vừa vào lại. Không dùng nhịp mạng hoặc lệnh đọc để gia hạn. |
| Phòng riêng | Mời đúng tài khoản hoặc liên kết có khóa dùng một lần. Chặn sai người, khóa sai, mời đã thu hồi, đã sử dụng và người bị mời ra. Đổi nhóm không lộ chat cũ. |
| Trong trận | Từ chối mời ra ngay, lưu lịch đến khi kết thúc hẳn. Phiếu phản đối hoặc quá hạn giữ trận hiện tại. Đồng thuận chơi lại tạo mã mới. Không áp dụng lệnh cũ lên trận mới. |
| Rời giữa trận | Giữ danh sách và ghế đã chốt. Trận không tiền chờ người chơi quay lại khi cả nhóm vắng. Hết thời gian khôi phục mới đóng với trạng thái bỏ dở. |
| Phiên khách | Không tạo ví hoặc yêu cầu mã xác minh. Chặn đọc ví, thao tác bàn tiền và truy cập phòng thông thường ngoài phạm vi cho phép. |
| Xếp hạng | Chỉ bộ luật quyết định điểm của từng người. Trận hủy không cộng điểm. Lặp lệnh kết thúc trả biên nhận trước và không cộng lần hai. |
| Bàn có ký quỹ | Thử hai lần mua chỗ, mỗi lần 20 đơn vị. Sau một nước đi, hai người đồng thuận chơi lại rồi dừng. Ví ghi hai lượt, phí 0, trả mỗi người 20. Kiểm cả hai số dư về 1.000, tiền chờ, lệch chuyển, bút toán mất cân đối và ký quỹ còn lại đều bằng 0. |

## Phương pháp

- Bộ thử dùng PostgreSQL 18.7, NATS và hai cổng WebSocket cục bộ. Chỉ dùng dữ liệu giả. Đưa hạn của đúng thành viên về quá khứ trong kho thử rồi đợi bộ quét thật, không cần ngồi chờ năm phút cho mỗi kịch bản. Điểm điều khiển thời gian nằm trong mã kiểm thử.
- Hai giao dịch cùng quét một phòng, kiểm lại sau khi nhận khóa. Thử cả trường hợp người đã được đặt lịch mời ra trở thành chủ do người khác hết hạn. Lịch vẫn có hiệu lực khi kết thúc trận.
- Một bộ đếm thử lại cùng giao diện luật cho phòng bạn bè và phòng tính điểm. Kiểm tra dữ liệu cá nhân trên hai người chơi, khách quan sát, lịch sử và phiếu quản lý trận. Dịch vụ định danh được kiểm riêng. Kịch bản WebSocket dùng mã đã ký của máy chủ thử.
- Lệnh kiểm tra riêng từ gốc kho mã sau khi sinh giao thức và kiểm kê các cổng đang lắng nghe.

```sh
pnpm --dir client/packages/net exec vitest run -c vitest.integration.config.ts test-integration/hosted-rooms.it.ts
```

## Kết quả

- Bộ thử qua hai cổng hoàn thành sáu kịch bản. Ở kịch bản đông người, 32 tài khoản gồm chủ dùng hai thiết bị. Sau khi đẩy hạn 16 tài khoản về quá khứ, hai thiết bị của chủ đều mất quyền. Cả 16 người còn lại cùng thấy danh sách 16 thành viên và cùng một chủ thuộc danh sách đó. Khi tất cả rời, nhóm khác có thể mở phòng.
- 290 kiểm thử Java đạt, không có lỗi và không bỏ qua trường hợp nào. Bao gồm 14 bài lược đồ phòng, 43 bài dịch vụ phòng và các bài kiểm tra quyền trên cổng.
- 138 kiểm thử máy khách đạt. Ba kiểm tra bổ sung chạy lại với giao thức đọc số nguyên 64 bit ở dạng chuỗi cũng đạt. Kiểm định dạng, kiểu dữ liệu, quy tắc giao thức và tương thích với nhánh tích hợp đều đạt. Bài đổi cổng rồi hết hạn kiểm tra cả danh sách phòng, hủy đăng ký, nội dung chat và quyền gửi tin.
- Các bộ kiểm tra Python đạt 7 bài về môi trường thử, 9 bài công cụ ví và 4 bài kiểm tra cách tính kết quả tải.

## Vòng đo chung sảnh, lượt chơi, chat và ví

Phép đo lặp lại [kịch bản nhiều phòng](ENGINE-MULTIROOM-2026-12-16.md) trên đường lượt tức thời của engine. Đây là kiểm tra hồi quy độc lập với kịch bản 32 người của phòng có chủ. Đường lượt tức thời không thực hiện bỏ phiếu hoặc quét hết hạn trên mỗi lượt.

Ở nhóm thử nhỏ, 16 phòng chia đều 64 người, mỗi người 8 lượt, hai cổng, hai nút phòng. Bộ tạo tải và ứng dụng cùng chạy trên hai bộ xử lý lô-gic, tổng hạn mức 93% một lõi, tự giảm khi máy nóng. Cơ sở dữ liệu và NATS chạy bên ngoài hạn mức đó. Bộ đếm hạ xung không tăng trong năm mẫu này. Ngưỡng thăm dò ở nhịp cố định là phân vị 99 không quá 250 ms kể từ lịch gửi và ít nhất 98% số lượt hoàn tất trong cửa sổ.

| Làn xử lý ví | Nhịp đặt mỗi giây | Lượt mỗi giây đo được | Phân vị 99 từ lịch | Lượt về sau cửa sổ | Lô ghi ví |
| --- | --- | --- | --- | --- | --- |
| 2 | Tối đa | 321,28 | 435,14 ms | Không đặt cửa sổ | 46 |
| 2 | Tối đa | 326,22 | 390,26 ms | Không đặt cửa sổ | 40 |
| 2 | 160 | 158,11 | 288,97 ms | 4 | 337 |
| 1 | Tối đa | 323,86 | 411,74 ms | Không đặt cửa sổ | 21 |
| 1 | 160 | 159,05 | 159,53 ms | 5 | 264 |

Mỗi mẫu khớp 512 lượt, không từ chối, không lệch sổ và không tồn đọng khi kết thúc. Hai làn vượt ngưỡng độ trễ ở nhịp 160 nên vòng đo dừng trước mức 240. Thử lại với một làn ở cùng nhịp 160 đạt cả hai tiêu chí, dù số lượt qua cửa sổ tăng một. Mỗi cấu hình có một mẫu theo nhịp cố định, chưa đủ căn cứ để đổi mặc định toàn hệ thống.

```sh
python3 -B tools/bench/engine-local/loop.py --rooms 16 --players 64 --turns 8 --nodes 2 --lanes 2 --repeat 1 --rates 160,240
python3 -B tools/bench/engine-local/loop.py --rooms 16 --players 64 --turns 8 --nodes 2 --lanes 1 --repeat 1 --rates 160
```

### Kiểm lại mốc 128 phòng và 1.024 người

Lặp lại cấu hình trong [bài đo trước](ENGINE-MULTIROOM-2026-12-16.md). Hai cổng, hai nút, hai làn ví, 8 người mỗi phòng, mỗi người 6 lượt, nhịp đặt 300 lượt mỗi giây. Ứng dụng và bộ tạo tải cùng hạn mức 115% một lõi, hạ hạn mức khi nóng. Máy hạ xung một lần trong bài này. Chỉ dùng kết quả để kiểm tra tính đúng.

| Chỉ số | Quan sát |
| --- | --- |
| Khởi tạo và kết nối | 16,554 giây |
| Trong cửa sổ 20,48 giây | Gửi 6.130 lượt và hoàn tất 6.064 lượt |
| Sau cửa sổ | 80 lượt hoàn tất muộn, trong đó có 14 lượt phát muộn |
| Tổng kết | 6.144 lượt thành công, 48 mỗi phòng. Không từ chối lệnh hoặc trừ tiền hai lần khi gửi lại 128 mã |
| Độ trễ tính từ lịch gửi | Trung vị 77,79 ms và phân vị 99 là 424,52 ms, vượt ngưỡng 250 ms |
| Trò chuyện | Đủ 2.048 lần nhận. Phân vị 99 của 128 lần gửi là 562,08 ms |
| Đối chiếu ví | 22.528 dòng sổ, 0 lỗi, 0 khoản giữ còn lại, 0 lô tồn. Thời gian xử lý nốt là 880 ms |

Mốc này có 98,70% lượt hoàn thành trong cửa sổ. Mục tiêu độ trễ còn mở. Cần đo riêng thao tác vào phòng có chủ, thời gian chuyển chủ sau khi hết hạn và tải biểu quyết đồng thời trước khi suy rộng sang biến thể phòng mới.

## Điều chỉnh sau thử

- Trận đã dừng từng còn xuất hiện trong trường trận hiện tại. Đã chuyển sang lọc theo trạng thái đang hoạt động, tách trang lịch sử theo người chơi.
- Bổ sung bảng điểm vào danh sách dọn dữ liệu của bài kiểm tra chuyển quyền giữa các nút. Không đổi điều kiện kiểm tra chuyển quyền.
- Bổ sung thuộc tính chế độ và trạng thái phòng cho dữ liệu thử của ứng dụng. Dùng hàm chuyển số nguyên 64 bit để giữ tương thích với công cụ đóng gói máy khách.
- Tách mốc lịch sử chat của từng nhóm dùng lại số phòng. Kiểm quyền nhận theo mã lần tham gia trước khi phát cho thiết bị.

## Giới hạn và vòng tiếp theo

- Phòng có chủ được bật riêng cho luật trạng thái và bàn hai ghế. Cấp từ danh mục đã chuẩn bị, tối đa 256 thành viên một phòng. Các phòng theo kỳ và lượt tức thời giữ đường lệnh cũ. Cần ứng dụng sử dụng [thư viện mới](../../LOBBY.md#phòng-có-chủ) để hiển thị điều khiển.
- Đã có bảng điểm theo mùa. Còn ghép dựa trên trình độ, xử lý bỏ cuộc theo từng môn, chat theo đội, trình phát lại và thời hạn xóa dữ liệu theo từng trò. Lịch sử hiện cung cấp tóm tắt các trận người đang ở trong phòng đã tham gia. Phiên khách hết hạn không tự chuyển lịch sử sang tài khoản khác.
- Cần thử mất máy khi đang biểu quyết, đường truyền gián đoạn dài, nhiều nhóm thay chủ cùng lúc và tải bền hai giờ trên cấu hình đích. Kết quả cục bộ không đủ xác nhận sức tải vận hành.
