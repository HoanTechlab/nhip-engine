# Từ 10.674 lệnh bị từ chối đến 918.000 giao dịch ví game khớp sổ thử

*Nhật ký phát triển BitZero Next · 16/12/2026*

> Ví xử lý 11.646 lệnh, từ chối sớm 10.674 lệnh, xả hết hàng trong 131 ms. Số dư khớp với sổ. Thế thì sao lại từ chối nhiều đến vậy?

Đây là câu hỏi khiến chúng tôi đổi cách đo hiệu năng của engine game. Trong một ván chơi, nếu người chơi bấm đặt cược mà lệnh không đến được ví trước khi khóa ván, việc số dư còn nguyên chỉ giải đáp được một nửa vấn đề. Người chơi vẫn mất cơ hội tham gia.

Chúng tôi muốn biết một máy nhỏ thực sự làm được gì nếu vẫn phải ghi tiền bền vững, chống tính trùng và giải thích được từng đồng sau khi khởi động lại. Kết quả thú vị nhất đến từ một bản thử dùng chung **75% thời gian của một luồng CPU** cho PostgreSQL, ví và cả máy phát tải. Ba lượt đo riêng, mỗi lượt 30 giây, xử lý đủ 918.000 giao dịch. Còn nhiều việc từ đây đến một ví có thể vận hành thực tế. Bài này kể cả những lần thử hỏng.

## 131 mili giây đã che khuất điều gì?

Bài thử đầu tiên cố ý đẩy một tài khoản vào tình trạng quá tải. Trong một phút, máy phát gửi 372 lệnh mỗi giây, tổng cộng 22.320 mã khác nhau. Ví có một làn xử lý và hàng đợi 32 chỗ. Tám chỗ dành cho việc hoàn tất công việc đã nhận. Mỗi lần ghi chỉ mang được một lệnh.

Khi 24 chỗ thông thường đầy, ví trả quá tải ngay. Có 10.674 lần như vậy, tương đương **47,82% số lệnh gửi đến**. Con số 131 ms chỉ đo thời gian giải quyết phần còn trong hàng kể từ lúc dừng gửi. Nó chẳng cho biết có bao nhiêu người đã phải đứng ngoài.

Chúng tôi chạy lại, giữ nguyên một tài khoản, một làn và đúng hàng đợi ấy. Thay đổi duy nhất là cho phép gom những lệnh đã sẵn sàng thành một lô tối đa 64 lệnh. Làn ghi có thể bắt đầu ngay khi chỉ có một lệnh.

| Phép thử một tài khoản | Xử lý xong | Từ chối | Xả sau hạn |
|---|---:|---:|---:|
| Mỗi lần ghi một lệnh | 11.646 | 10.674 | 131 ms |
| Cho phép gom tối đa 64 lệnh | 22.320 | 0 | 6 ms |
| Lặp lại cùng cấu hình | 22.320 | 0 | 9 ms |

Ở lần gom đầu, 22.320 lệnh chỉ cần 11.626 lô ghi. Trung bình mỗi lô chưa tới hai lệnh đã đủ tạo ra khác biệt lớn. Chúng tôi quyết định luôn ghi riêng số lệnh theo lịch, số thực sự gửi, số ví từ chối và số hoàn tất trước hạn.

## Đặt một mục tiêu khó hơn

Một lượt quay tức thời cần một lệnh ví. Một vé cược phải giữ tiền rồi chốt, tức hai lệnh dùng chung mã giao dịch. Nếu lấy tổng số lệnh chia thời gian, chúng ta có thể tự làm đẹp con số bằng cách tăng tỷ lệ vé cược.

Chúng tôi cố định cơ cấu mỗi 50 giao dịch ở 28 lượt quay VIN, 7 lượt quay XU, 12 vé VIN và 3 vé XU. Cộng lại là 65 lệnh. Máy phát tạo lịch độc lập với phản hồi của ví, gọi là tải vòng mở. Nếu ví chậm, lịch vẫn tiếp tục.

- 5.000 người chơi dùng chung một nhà cái và một hũ cho mỗi loại tiền.
- Phát 10.200 giao dịch mỗi giây, tương đương 13.260 lệnh. Cho phép tối đa 384 giao dịch đang chờ.
- Cần ít nhất 10.000 giao dịch hoàn tất mỗi giây trong thời gian đo. Giao dịch xong muộn vẫn phải kiểm tiền và tính độ trễ.
- p99, tức mốc mà 99% mẫu không vượt quá, phải dưới 20 ms cho cả giao dịch và lệnh.
- Chỉ cần một lượt bị bỏ, lỡ lịch, từ chối, gửi lại hoặc lệch tiền là lượt đo không đạt.

Bộ phát tính trễ từ thời điểm **đáng lẽ phải gửi**. Nếu một lượt lên lịch ở giây 1,000, thực sự gửi ở giây 1,015 và nhận kết quả ở giây 1,021, độ trễ của nó là 21 ms. Đo từ khi thực sự gửi sẽ chỉ thấy 6 ms.

## Những lần chúng tôi nghi ngờ ổ đĩa

Máy thử dùng CPU i5-1135G7 với 4 lõi, 8 luồng, khoảng 23 GiB RAM và hai ổ SSD. Ví V15 đã biết gom lệnh. Mỗi giao dịch vẫn phải duy trì tài khoản, trạng thái giao dịch, dòng sổ kế toán và các khoản chờ cộng vào quỹ. Chúng tôi thử giảm chi phí đồng bộ nhật ký ghi trước của PostgreSQL, thường gọi là WAL.

| V15, mỗi lượt 18 giây | Giao dịch đúng hạn mỗi giây | Bộ phát bỏ vì đầy | p99 giao dịch |
|---|---:|---:|---:|
| Mặc định 8 làn | 9.044,4 | 20.436 | 104,447 ms |
| Ghi đồng bộ bằng open_datasync | 9.280,7 | 16.387 | 98,303 ms |
| Bỏ bước điền số 0 khi tạo WAL | 8.120,2 | 37.114 | 110,591 ms |
| Tăng phân đoạn WAL lên 256 MiB | 9.585,2 | 10.835 | 87,551 ms |
| Tách WAL sang ổ SATA | 9.432,2 | 13.696 | 93,695 ms |
| Chuẩn bị WAL, khởi động riêng và dùng 6 làn | 9.960,1 | 4.122 | 73,215 ms |

Dòng cuối thay nhiều yếu tố cùng lúc, nên chỉ dùng để tìm hướng. Trong 21.094 lần ghi của lượt đó, không có lần chờ xác nhận nào từ 32 ms trở lên. Vậy mà p99 cả giao dịch vẫn lên tới 73,215 ms. Một vé có thể phải qua hàng đợi hai lần, mỗi lần còn phải tính toán và cập nhật nhiều bảng.

Điểm đáng chú ý là 4.122 lượt bỏ ở dòng cuối chưa từng đến ví. Đó là bộ phát hết 384 chỗ chờ. Cơ chế này khác với 10.674 lần ví trực tiếp từ chối ở bài thử một tài khoản.

## Thử ghi ít việc hơn trước khi trả lời

Chúng tôi đặt ra một câu hỏi hẹp hơn. Nếu chỉ lưu đủ thông tin để khôi phục chính xác từng thay đổi, đường xác nhận lệnh có thể nhanh đến đâu?

Bản thử dùng Java 25, PostgreSQL 18.7 và một luồng duy nhất sở hữu trạng thái ghi. Số tiền lưu bằng số nguyên theo đơn vị nhỏ nhất. Các mảng giữ số khả dụng, tiền đang giữ và phiên bản tài khoản. Bảng băm lưu mã giao dịch và mã thao tác. Cấp trước dung lượng giúp tránh mở rộng bảng khi đang nhận tải.

```text
Yêu cầu từ người chơi
        ↓
Hàng chờ có giới hạn
        ↓
Một luồng kiểm tra mã và tính trạng thái tạm
        ↓
Đóng gói lệnh và kết quả thành một lô nhị phân
        ↓
PostgreSQL kiểm quyền ghi và số thứ tự rồi ghi bền
        ↓
Hoàn thành từng lời gọi đang chờ
```

Thử hình dung một người có 1.000 đơn vị, đặt 100 và trúng 180. Giữ cược đưa số khả dụng xuống 900 và khoản giữ lên 100. Chốt vé đưa khoản giữ về 0, số khả dụng lên 1.080. Quỹ nhà cái giảm ròng 80. Nếu phản hồi chốt bị mất và bên gọi gửi lại cùng mã, số dư vẫn phải là 1.080. Nếu cùng mã mà tiền thưởng đổi thành 280, ví phải báo xung đột.

Mỗi lô mang số thứ tự và đời chủ ghi, gọi là `owner_epoch`. Câu lệnh PostgreSQL kiểm cả hai ngay trong giao dịch ghi. Khi một tiến trình mới tiếp quản, tiến trình cũ không thể dùng bản RAM của nó để ghi tiếp. Nếu chưa rõ kết quả ghi, luồng dừng và bỏ trạng thái tạm. Sau khi khôi phục, bên gọi có thể hỏi lại bằng mã UUIDv7 cũ.

Chúng tôi giữ `fsync`, `synchronous_commit` và `full_page_writes` ở trạng thái bật. Chỉ sau khi PostgreSQL xác nhận ghi bền, ví mới báo thành công. Mã kiểm tra CRC32C giúp phát hiện hỏng dữ liệu ngẫu nhiên. Nó không bảo vệ trước người có chủ ý sửa cả dữ liệu lẫn mã kiểm tra.

Nhật ký của ví có nhiệm vụ khác với nhật ký của phòng. Phòng vẫn cần ghi quyết định của ván trước khi gọi ví. Nếu phòng chết giữa chừng, chủ mới phải biết quyết định nào cần gửi lại với mã cũ.

## Một cấu hình nhanh vẫn có thể trượt

Chúng tôi viết vòng lặp bằng Python để dựng kho thử trống, chạy lịch, đóng luồng ghi, đọc lại dữ liệu và đối chiếu. Khi thời gian chờ cao, vòng lặp thử giảm thời gian gom. Khi thiếu công suất, nó thử tăng số lệnh mỗi lô. Muốn công nhận kết quả phải có ba lượt liên tiếp cùng cấu hình. Đổi cấu hình thì đếm lại từ đầu.

Trong một lượt đầu 10 giây, bản thử xử lý đúng hạn 10.187,8 giao dịch mỗi giây và p99 là 9,015 ms. Có đến 101.896 biên nhận khớp. Dù vậy, bộ phát đã bỏ 104 lượt. **Lượt này trượt.**

Sau khi giới hạn PostgreSQL và Java chạy chung trên một luồng CPU với hạn mức 60%, lô 256 và chờ 0,8 ms, chúng tôi đạt ba lượt 10 giây. Kéo dài lên 30 giây lại xuất hiện những đợt dồn. Có lượt p99 chỉ 9,507 ms mà vẫn bỏ 4 giao dịch.

Khi ghi thêm số lượt đang chờ theo giây, chúng tôi thấy con số thường quanh 70, có lúc tăng lên 347–359 trùng với các đợt thu gom bộ nhớ của Java. Thử bộ thu gom G1 với mục tiêu tạm dừng 4 ms khiến một lượt 25 giây bỏ 3.322 giao dịch. Chúng tôi quay lại ZGC và cấp thêm thời gian CPU. Ở mức 75%, lượt chẩn đoán có đỉnh 270 giao dịch đang chờ.

Máy cũng từng chạm 100°C. Có lúc chưa chạy bài thử, cảm biến vẫn ghi 99°C. Vì vậy, vòng lặp kiểm tải nền trước khi khởi tạo, nghỉ giữa các lượt và ngắt nếu nhiệt độ hoặc bộ đếm hạ xung vượt ngưỡng. Một lần đã qua hai lượt, lượt thứ ba bị hủy ở 92°C. Chúng tôi không ghép hai lượt ấy với kết quả của đợt thử khác.

## Ba lượt đo cuối

Phương án lặp lại được dùng một luồng CPU, hạn mức chung 75% cho Java và PostgreSQL, giới hạn bộ nhớ 2 GiB, lô tối đa 128 lệnh và chờ gom thêm 1,4 ms. Mỗi lượt có một kho mới và ba giây khởi động với 4.500 giao dịch được kiểm riêng. Nghỉ 30 giây giữa hai lượt.

| Lượt 30 giây | Xong trong hạn | Xong sau hạn | p99 giao dịch | p99 lệnh | Lô đã ghi | Dựng lại số dư |
|---|---:|---:|---:|---:|---:|---:|
| 1 | 305.967 | 33 | 8,973 ms | 6,534 ms | 11.492 | 582 ms |
| 2 | 305.964 | 36 | 8,867 ms | 6,461 ms | 11.490 | 564 ms |
| 3 | 305.957 | 43 | 8,891 ms | 6,461 ms | 11.504 | 572 ms |

Có 917.888 giao dịch xong trong hạn. Chia cho 90 giây thực đo được **10.198,76 giao dịch mỗi giây**. Cả 112 giao dịch đến muộn vẫn nằm trong 918.000 biên nhận được đối chiếu. Không có giao dịch nào bị bỏ, lỡ lịch, từ chối, gửi lại hoặc sai số dư. Độ trễ cao nhất vẫn lên tới 35,571 ms. p99 dưới 9 ms không có nghĩa mọi người chơi đều nhận được phản hồi dưới 9 ms.

Tổng cộng 1.193.400 lệnh ví được đóng thành 34.486 lô, bình quân khoảng 34,6 lệnh mỗi lô. Đó là số lần ghi lô ở cấp ứng dụng. PostgreSQL và ổ đĩa còn có cơ chế ghi riêng bên dưới.

Bộ nhớ đỉnh của cả vùng thử khoảng 1,04 GiB, gồm cả bộ đệm tệp. Việc dựng lại số dư diễn ra trên cùng máy, có thể còn dữ liệu trong bộ đệm. Không thể suy từ đó ra thời gian khôi phục một cụm sau khi mất máy.

## Một lỗi nhỏ trong ví thật

Khi thử chuyển chủ bàn trên ít CPU, có một làn ví đã mất hết phân vùng nhưng vẫn chiếm thời gian chạy. Chu kỳ quét được đặt bằng 0. Hàng đợi trả về ngay khi trống, bước quét cũng trả về ngay vì không còn phân vùng nào. Vòng lặp cứ thế chạy tiếp.

Sửa cấu hình để số 0 dùng chu kỳ mặc định 100 ms khiến thời gian CPU của làn rảnh giảm từ 213,333 ms xuống 0,730 ms trong cùng khoảng quan sát 750 ms. Lệnh mới vẫn đánh thức hàng chờ ngay. Khoản giữ hết hạn vẫn được hoàn. Mặc định trước đó đã là 100 ms nên con số này chỉ đúng với trường hợp cấu hình bằng 0.

## Còn bao xa đến ví dùng thật?

Ở thời điểm đo, bản thử chỉ hỗ trợ quay thông thường, giữ và chốt cược cho hai loại tiền, một trò và một hũ. Nó chưa phải trả chi phí duy trì đầy đủ sổ kép, lịch sử, chuyển tiền, ký quỹ bàn, trả hũ và sự kiện cho ứng dụng như ví V15. **Không thể dùng kết quả này để tuyên bố ví hiện hành đạt 10.000 giao dịch mỗi giây.**

Cũng không thể nhân thông lượng với số lõi CPU. Khi chia người chơi thành nhiều phân vùng, ta phải giải quyết chuyển tiền giữa hai chủ, hũ dùng chung, việc đổi chủ và lượng dữ liệu dồn vào ổ đĩa. Một hệ thống có thể trả lời nhanh mà vẫn tích nợ cập nhật sổ ngày càng lớn. Lần thử tiếp theo phải đo cả khoản nợ đó và kiểm tra nó có về 0 hay không.

Đích kiểm chứng vẫn là 30 phút sàng lọc rồi hai giờ trên ba máy dữ liệu độc lập, có ít nhất một bản sao xác nhận ghi đồng bộ. Còn một phép thử gần người chơi hơn nữa. Trong lúc ví đang ghi tiền, người chơi có vào được sảnh, ngồi đúng ghế, gửi tin trong phòng và quay lại sau khi mất mạng mà vẫn thấy đúng số dư hay không?

## Khi đưa ví vào một phòng có người chơi

Chúng tôi bắt đầu bằng một câu hỏi nhỏ hơn. Nếu một người mở hai thiết bị, vừa quay vừa ngồi ở một bàn khác và gửi lại yêu cầu vào bàn, cuối cùng họ còn bao nhiêu tiền?

Họ có 1.000 VIN. Mỗi lượt cược 10 và nhận về 2. Sau 24 lượt, họ còn 808. Ở bàn thứ hai họ nộp 20 rồi nhận về 29. Kết quả cần thấy trên **cả hai thiết bị là 817 VIN**. Nếu xử lý lặp đúng một lượt quay thì sẽ thấy 809. Nếu thu tiền vào bàn hai lần thì chỉ còn 797. Một con số có thể giải thích cho người chơi như vậy là một phép thử rất hữu ích.

Để thử với đầy đủ quy tắc của dịch vụ, chúng tôi giữ sổ PostgreSQL và cho phép ghi thêm các thay đổi thành lô ngay khi xác nhận giao dịch. Một tiến trình khác dựng lại dữ liệu vào bảng riêng. Có thể xóa bản đối chiếu, đọc lại ảnh ban đầu và các lô đã ghi để xem có trở về đúng 817 hay không. Suốt quá trình ấy, người chơi không nhận thêm một khoản tiền hay thông báo nào do việc phát lại.

Có cả những lỗi nằm ngoài ví. Có lần chúng tôi đợi tin nhắn mãi trên thiết bị thứ hai. Thiết bị đó đã đăng nhập, nhưng chưa mở sảnh để đăng ký nhận tin. Một lần khác, phòng đầu tiên đã sẵn sàng trong khi bài thử còn cần ba phòng khác. Muốn đo từ phía người chơi, kịch bản phải đi qua những bước ấy.

Với ba người qua hai cổng, chúng tôi chạy ba lần bật nhật ký và ba lần tắt. Mỗi lần các số dư đều về đúng 817, 798 và 808. Phát lại 436 dòng mất 35–39 ms. Đổi lại, trung vị thời gian phản hồi một lượt chơi tăng từ 31,61 lên 36,29 ms. Lượt chậm nhất khi bật nhật ký lên tới 326,67 ms. Máy còn chạy tác vụ khác và từng phải hạ hạn mức CPU. Sáu lượt ngắn đủ để tìm thêm việc cần làm, chưa đủ để hứa với người chơi về tốc độ trong giờ cao điểm.

Rồi chúng tôi cho 24 người vào cùng phòng. Chỉ một người mở hai thiết bị, nên cổng đếm 25 kết nối còn sảnh phải hiện 24 người. Mỗi lần có 576 lượt chơi, 96 lần đọc sảnh, 23 tin nhắn và một ván có phí. Cả sáu lần đều khớp sổ. Nhưng ở lần chậm nhất, khoảng một phần trăm lượt chơi phải đợi tới hơn một giây. Điều này xảy ra cả khi tắt phần ghi nhật ký bổ sung. Từ lúc người chơi bấm nút đến khi thấy kết quả còn nhiều chặng cần đo ngoài thời gian ghi tiền.

Đó cũng là bài học chúng tôi giữ lại từ câu hỏi đầu tiên. Hãy bắt đầu bằng việc đếm đủ những người muốn chơi, kể cả người chưa kịp vào hàng đợi.

---

*Ghi chú để tái hiện trong kho mã BitZero Next. Vòng thử ví riêng ở mốc `7695685`, phép đo chung được bổ sung sau đó.*

- [Bài thử một tài khoản và nguyên nhân từ chối](../agile/sprints/E10-01.md)
- [Bảng đầy đủ các lượt thử và điều kiện đo](../agile/sprints/ENGINE-PERF-LOOP-2026-12-16.md)
- [Quyết định kiến trúc và giới hạn của bản thử](../agile/architecture/decisions/0059-wallet-journal-experiment.md)
- [Hướng dẫn chạy vòng lặp](../../tools/bench/wallet-local/README.md)
- [Các lượt đo chung với sảnh, phòng và chat](../agile/sprints/WALLET-MIXED-2026-12-16.md)
