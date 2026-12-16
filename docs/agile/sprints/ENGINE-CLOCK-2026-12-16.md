# Đồng hồ lượt, mô phỏng liên tục và vận hành

Ngày 16/12/2026. Phạm vi K2–K7 của [kế hoạch engine](../architecture/ENGINE-GENERAL-2026-12-16.md).
[ADR-0064](../architecture/decisions/0064-match-clock.md) · [Hợp đồng luật và ứng dụng](../../MATCH-CLOCK.md) · [Hồ sơ vận hành](../../ENGINE-QUALIFICATION.md)

## Phạm vi và điều kiện đạt

| Nhu cầu | Điều kiện kiểm tra |
| --- | --- |
| Lượt riêng | Đúng người, đúng lượt và phiên bản, bắt buộc mã thao tác. Quá hạn bị chặn ngay cả khi lịch xử lý tạm dừng. |
| Cùng trả lời | Hai người quan sát cùng phiên bản được gửi độc lập, mỗi người một lần, không gia hạn do người khác gửi. Gửi lại cùng mã nhận lại biên nhận. |
| Hết giờ | Tự chuyển lượt hoặc chốt điểm và lịch mời ra. Khóa đề xuất hủy khi đã quá hạn. Biểu quyết chơi lại dùng mã trận mới. Hạn cũ không thay đổi được trận mới. |
| Mô phỏng | Một giờ mô phỏng không tích lũy sai số làm tròn. Với 10.000 giá trị khởi tạo mỗi tần số, chạy bù tối đa bốn nhịp, đặt lần đánh thức tiếp trong đúng khoảng. |
| Mất nút | Dừng nút sở hữu giữa trận, giữ nguyên hạn thuê trong kho. Nút khác phải lấy thế hệ mới và xử lý mẫu kế tiếp trong 10 giây. Mẫu cũ không thể áp hai lần. |
| Quyền xem và điều khiển | Người quan sát chỉ xem. Phiên cũ, bị khóa hoặc bị thu hồi không được áp lệnh. Ảnh không chứa trạng thái riêng và không chiếm chỗ trong vòng đệm khôi phục. |
| Vận hành | Cảnh báo khi đồng hồ kẹt và tự hết khi phục hồi. Kiểm mã bản dựng, đợt đo, từng cửa sổ và bất biến. Thiếu bằng chứng phải giữ trạng thái chưa đo. |

## Nhật ký tối ưu

Đây là các phép thăm dò trong khi phát triển. Hai cổng, hai nút phòng trong cùng tiến trình kiểm thử, PostgreSQL và NATS thật trên máy cục bộ. Hai kết nối WebSocket mỗi phòng, mỗi người phát 20 mẫu/giây. Bộ đếm kiểm thử chạy ở 60 Hz. Mỗi ảnh công khai có 8 byte dữ liệu trạng thái. Ghi cả số mẫu được thay thế trong cùng nhịp. Độ trễ p99 đo từ lịch gửi tới phản hồi sau khi ghi. Các lượt có lỗi chỉ tính phân vị trên phản hồi thành công và luôn bị loại. Không đổi số mẫu điều khiển thành số giao dịch ví.

| Lượt thăm dò | Phòng | Giây | Phát | Áp dụng | Gộp | Lỗi | p99 ms |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| Đo ban đầu | 4 | 12 | 1.920 | 1.920 | 0 | 0 | 27,47 |
| Tăng phòng | 8 | 15 | 4.800 | 4.448 | 333 | 19 | 202,33 |
| Phòng tự đặt nhịp tiếp, gộp kiểm quyền ghi và gia hạn | 8 | 15 | 4.800 | 4.481 | 309 | 10 | 209,51 |
| Đổi hạn mức tài nguyên | 8 | 18 | 5.760 | 5.680 | 76 | 4 | 93,70 |
| Sắp mẫu cùng nhịp, hạn mức thay đổi theo nhiệt | 8 | 20 | 6.400 | 6.062 | 334 | 4 | 233,28 |
| Giảm hạn mức khởi đầu | 8 | 15 | 4.800 | 4.506 | 293 | 1 | 193,74 |
| Ghim tiến trình đo và Java vào một bộ xử lý logic | 8 | 18 | 5.760 | 5.754 | 6 | 0 | 47,19 |
| Giữ bố trí đó, đo lâu hơn | 8 | 30 | 9.600 | 9.545 | 55 | 0 | 59,66 |
| Dùng lại đường tới nút giữ phòng | 8 | 30 | 9.600 | 9.581 | 19 | 0 | 51,03 |

Các lần trên đều khớp trạng thái bộ đếm cuối với số mẫu được báo đã áp dụng. Trong điều kiện nghẽn có mẫu đến sau mốc đã áp và bị chặn, một lượt có lỗi tạm không sẵn sàng. Giữ kiểm tra quyền trong giao dịch và xếp mẫu cùng nhịp theo thứ tự trước khi chọn. Sửa phép đo số ảnh để chỉ tính trong cửa sổ phát. Lần kiểm tạm dừng đầu tiên so ảnh trước yêu cầu dừng và bị lệch một nhịp. Lấy lại mốc sau khi ngắt và đã lấy được khóa phòng.

Không suy ra cải thiện chắc chắn từ hai lượt có hạn mức và nhiệt độ khác nhau. Bộ giám sát cục bộ hạ hạn mức tính toán khi nóng. Có lần máy hạ xung. PostgreSQL và NATS nằm ngoài giới hạn CPU của tiến trình tạo tải. Số đo chỉ đại diện cho bộ đếm thử với ảnh nhỏ. Chưa kiểm chứng độ trễ mạng diện rộng, vật lý nặng, ảnh lớn hoặc hàng nghìn phòng hành động.

## Kiểm tra trên bản tích hợp

Mã nguồn và bộ thử `b20b621`. Kiểm tra trên môi trường tạm, JDK 25, Java nhận hai bộ xử lý logic, bộ phát và tiến trình Java được ghim vào một bộ xử lý khi đo lại. Dùng PostgreSQL 18.7 với ghi bền và NATS 2.15.3, các cổng WebSocket chỉ lắng nghe cục bộ.

| Kiểm tra | Kết quả |
| --- | --- |
| Máy chủ | 303 bài đạt, không bỏ qua, gồm 9 quy tắc kiến trúc. Lần đầu có lỗi gọi đồng hồ hệ thống trực tiếp và lệch chữ ký hàm khởi tạo khi biên dịch giữa thay đổi. Đã đưa thời gian qua `Clock` và dựng lại toàn dự án thành công. |
| Ứng dụng | 144 bài đạt. Kiểm định dạng, kiểu và tương thích giao thức với nhánh tích hợp đều đạt. |
| Công cụ | 32 bài Python đạt. Kiểm truy vấn độ trễ thật trên 8 phòng. Kiểm bằng `promtool` qua lúc phát và tự hết cảnh báo. |
| Kết nối thật | 15 bài đạt trên sáu nhóm về đồng hồ, sảnh, phòng, bàn, chat và thi đấu. Dừng nút giữa trận và xử lý tiếp sau 8.078 ms. Người chơi bị khóa giữa trận không thể áp mẫu mới. |
| Hồ sơ thương mại | Chạy `qualify.py` với thư mục chưa có báo cáo đích trả mã 2. Cấu hình, L1–L4 và F1–F3 đều chưa đo. Các ví dụ giả không được dùng để duyệt năng lực. |

Phép thử mất nút dừng một trong hai nút logic cùng tiến trình. Cả hai vẫn dùng chung cơ sở dữ liệu, mạng và máy. Chưa có số đo mất cả tiến trình máy chủ, một ô hoặc một vùng trên hạ tầng đích. Lần chạy bền hai giờ thuộc phiên bản trước khi thêm đồng hồ.

### Vòng đo có kiểm tra hạ xung

Mỗi lần lặp là môi trường tạm mới. Chỉ tăng số phòng khi cả hai lần đều đạt. Điều kiện gồm p99 dưới 50 ms, ít nhất 58 nhịp mô phỏng và 50 ảnh thực nhận mỗi giây, ít nhất 99% mẫu được áp. Không được lỡ nguyên một chu kỳ gửi, có lỗi, sai trạng thái hoặc hạ xung do nhiệt. Số chờ ở cuối được tính ngay khi ngừng phát. Chờ hết toàn bộ trước khi kiểm kết quả.

| Hạn mức CPU khởi đầu | Phòng | Lần | Phát | Áp dụng | Gộp | Lỗi | Chờ cuối | Nhịp thấp nhất | Ảnh/giây thấp nhất | p99 ms | Đánh giá |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | --- |
| 100% | 4 | 1 | 4.800 | 4.800 | 0 | 0 | 3 | 60 | 59,90 | 23,93 | Đạt |
| 100% | 4 | 2 | 4.800 | 4.798 | 2 | 0 | 2 | 60 | 59,53 | 29,17 | Hạ xung, dừng tăng mức |
| 58% | 4 | 1 | 4.800 | 4.751 | 48 | 1 | 2 | 59,70 | 58,00 | 150,91 | 33 lần phát trễ, một mẫu cũ, dừng tăng mức |
| 82% | 4 | 1 | 4.800 | 4.791 | 9 | 0 | 1 | 60 | 59,40 | 31,65 | Hạ xung, dừng tăng mức |

### Mẫu kiểm tra riêng 8 phòng trên bản cuối

Hai lần chạy độc lập, mỗi lần 30 giây, 16 kết nối phát 20 mẫu mỗi giây mỗi người. Giới hạn ban đầu 100% của một bộ xử lý logic cho ứng dụng Java và bộ phát. Bộ bảo vệ nhiệt có thể chủ động giảm hạn mức khi nhiệt độ tăng. Hạ xung trong bảng trên được xác định riêng bằng bộ đếm của hệ điều hành.

| Lần | Phát | Áp dụng | Gộp | Lỗi | Chờ cuối | Nhịp thấp nhất | Ảnh/giây thấp nhất | p50 ms | p95 ms | p99 ms | Cao nhất ms | Hạ xung |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | --- |
| 1 | 9.600 | 9.594 | 6 | 0 | 4 | 59,93 | 57,27 | 14,17 | 24,59 | 39,15 | 66,64 | Không |
| 2 | 9.600 | 9.565 | 35 | 0 | 6 | 59,80 | 56,07 | 13,90 | 30,70 | 58,30 | 140,50 | Không |

Cả 19.200 mẫu có phản hồi, 19.159 được áp và 41 được mẫu mới hơn thay thế. Không lỡ chu kỳ gửi hoặc lệch trạng thái. Từng lượt đều dọn hết phần chờ. Lần hai vượt ngưỡng p99 nên **chưa đạt ổn định 8 phòng**. Việc hạ hạn mức theo nhiệt vẫn hoạt động trong cả hai lượt, dù bộ đếm hạ xung phần cứng không tăng.

Bước tiếp để chốt năng lực là tách máy phát khỏi dịch vụ và máy dữ liệu, đo đồng thời thời gian đợi CPU, độ trễ ghi kho phòng và thời gian phát ảnh. Chỉ nâng mức khi các lần lặp đều đạt. Không dùng mức thăm dò này để ước số người chơi thương mại.

## Cách chạy lại

```bash
ss -ltnH
pnpm install --frozen-lockfile
pnpm generate
./gradlew build
pnpm check
pnpm typecheck
pnpm test
pnpm proto:lint
pnpm proto:breaking
python3 -B -m unittest discover -s deploy/cell-local
python3 -B -m unittest discover -s tools/bench/wallet-local
python3 -B -m unittest discover -s tools/bench/engine-local
pnpm --dir client/packages/net exec vitest run -c vitest.integration.config.ts test-integration/live-clock.it.ts
```

Tái hiện phép đo riêng bằng cách chạy hai lần cùng cấu hình sau.

```bash
python3 -B tools/bench/engine-local/live.py --rooms 8 --seconds 30 --hz 20 --repeat 1
```

Dùng [bộ đo tăng tải](../../../tools/bench/engine-local/README.md#phòng-thời-gian-thực) trên máy riêng khi cần chốt sức tải. Khi có chênh lệch, giữ đầu vào và số đo từng lần. Khi chuyển về phiên bản cũ, dừng cấp trận có đồng hồ, để trận đang chạy kết thúc trên bản mới rồi đổi dịch vụ. Không xóa dữ liệu hoặc chỉnh tay hạn và điểm.
