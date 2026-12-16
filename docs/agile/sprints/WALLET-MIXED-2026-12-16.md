# Ví, sảnh, phòng, người chơi và chat · 16/12/2026

## Câu hỏi của đợt thử

Khi ghi thêm nhật ký và phát lại song song, người chơi có nhận đúng số dư, có vào phòng, gửi tin và rời bàn được không? Nếu mất phản hồi, lệnh trùng có tính tiền hai lần không? Ghi thêm làm thay đổi thời gian phản hồi bao nhiêu trên máy thử?

[Quyết định kiến trúc](../architecture/decisions/0060-wallet-effect-journal.md) và [hướng dẫn chạy lại](../../WALLET-JOURNAL.md). Đường thử giữ sổ PostgreSQL của dịch vụ và ghi thêm nhật ký theo lô. [Bản thử 0059](ENGINE-PERF-LOOP-2026-12-16.md) giới hạn loại lệnh và có cấu hình tài nguyên khác. Không dùng thông lượng của bản thử đó cho ví đầy đủ.

## Nghiệp vụ và tiêu chí chấp nhận

| Việc kiểm | Điều kiện đạt |
|---|---|
| Nạp và rút phía máy chủ | Đối ứng đúng tài khoản cổng. Từ chối rút phần đang giữ, không đổi quyết định cũ sau khi nạp. Cùng mã khác số tiền hoặc tài khoản bị chặn, kể cả khi tranh chấp. |
| Lượt chơi, giữ, chốt, hủy và hết hạn | Bản đối chiếu khớp số khả dụng và số giữ. Mất phản hồi khi trả hũ rồi đổi chủ vẫn chỉ trả hũ một lần. |
| Chuyển, hoàn, tiền bàn và phí | Kiểm từng chặng, hai vai trò duyệt riêng, số dư trung chuyển, khoản giữ tại ghế và phí. Đóng bàn không còn khoản treo. |
| Độ bền và lỗi | Từ chối cấu hình ghi không bền, hoàn tác cả lô lỗi, không bỏ qua lô thiếu hoặc hỏng, không thay ảnh khi sổ lệch. Dựng lại không sinh thêm sự kiện. |
| Luồng qua máy khách | Đếm theo tài khoản, đọc đúng hai loại tiền, tách chat sảnh và phòng, chặn đọc khi chưa vào hoặc đã rời, vào lại vẫn thấy lịch sử. |

Các ca nạp rút, hoàn có duyệt, thay chủ và hết hạn chạy ở lớp dịch vụ với PostgreSQL thật. Kịch bản qua cổng dùng lượt chơi tức thời và ký quỹ bàn. Tiền thử được tạo trước khi bắt đầu đo.

## Bố trí

Dùng Java 25, PostgreSQL 18.7 với đồng bộ ghi và ghi toàn trang, NATS, hai cổng WebSocket và máy khách TypeScript. Tất cả trên một máy. Cơ sở dữ liệu và hàng đợi mới cho mỗi lượt. Dùng lại kết nối qua HikariCP, tối đa 20 kết nối cho từng kho phòng và ví. Ví có một làn nhận lệnh trò chơi. Bộ theo dõi đọc tối đa 128 lô một trang và nghỉ 50 ms nếu đã bắt kịp.

Nhóm Java, Gradle và trình thử TypeScript dùng một luồng CPU được giới hạn tối đa 60% thời gian, tự giảm xuống 25% hoặc 8% khi nhiệt tăng. PostgreSQL và NATS trong container riêng ngoài hạn mức này. Tải khác trên máy có lúc làm CPU chạm 100°C. Không ngoại suy kết quả ra máy riêng hoặc cụm nhiều máy.

Ba tài khoản dùng bốn kết nối. Mỗi tài khoản khởi đầu với 1.000 VIN và 80 XU, chơi 24 lượt, cược 10, nhận 2 và đóng góp hũ 1 từ bên nhà cái. Gửi lại lượt đầu với cùng mã. Mỗi người đọc sảnh bốn lần trong vòng chơi và tra lịch sử một lượt. Hai người đồng thời vào bàn, mỗi người nộp 20, một lệnh vào bàn được gửi lại. Hai ghế nhận về 29 và 10, phí 1. Một người mở hai thiết bị. Hai tin đi qua hai cổng theo hai phạm vi khác nhau.

## Sáu lượt đảo thứ tự bật và tắt

Thời gian tính bằng ms. Các cột p50 và p99 lấy theo hạng làm tròn lên. Với 72 lượt chơi, 12 lượt đọc sảnh và hai tin mỗi lần thử, p99 của từng nhóm chính là số lớn nhất. Hai dòng cuối là trung vị của ba giá trị cùng cột, không gộp mẫu. Cột byte chỉ tính cột dữ liệu thay đổi của nhật ký. Cột xả đo sau khi đã lấy số dư và kiểm tra trạng thái bàn. Mỗi lần chạy gặp một thời điểm khác nhau trong chu kỳ quét tài khoản cộng dồn, do đó thời gian xả có thể dao động lớn.

| Lượt | Nhật ký | Tổng | Chơi p50 | Chơi p99 | Sảnh p50 | Sảnh p99 | Tin p50 | Tin p99 | Xả | Lô | Dựng lại | Byte |
|---|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| 1 | Bật | 2265 | 35,53 | 188,47 | 3,45 | 8,43 | 61,27 | 72,49 | 1129 | 146 | 39 | 137362 |
| 2 | Tắt | 2283 | 29,27 | 204,21 | 7,6 | 23,67 | 35,88 | 46,1 | 1072 | 0 | 0 | 0 |
| 3 | Tắt | 2054 | 32,68 | 204,06 | 7,86 | 19,4 | 60,61 | 73,26 | 1162 | 0 | 0 | 0 |
| 4 | Bật | 2291 | 36,3 | 182,79 | 8,57 | 20,66 | 68,98 | 79,07 | 62 | 143 | 35 | 132113 |
| 5 | Bật | 3081 | 36,29 | 326,67 | 7,42 | 20,05 | 32,31 | 49,22 | 425 | 150 | 35 | 138696 |
| 6 | Tắt | 2095 | 31,61 | 185,19 | 8,4 | 20,41 | 64,27 | 79,42 | 1383 | 0 | 0 | 0 |
| Trung vị | Bật | 2291 | 36,29 | 188,47 | 7,42 | 20,05 | 61,27 | 72,49 | 425 | 146 | 35 | 137362 |
| Trung vị | Tắt | 2095 | 31,61 | 204,06 | 7,86 | 20,41 | 60,61 | 73,26 | 1162 | 0 | 0 | 0 |

Mỗi lượt có đủ 72 mã thao tác duy nhất và 72 lượt đã ghi, 247 bút toán tính cả dữ liệu đầu, hũ tăng 72. Số dư VIN của ba người lần lượt là 817, 798 và 808, cộng thành 2.423. Thiết bị thứ hai của người đầu cũng thấy 817. Cả ba vẫn có 80 XU. Tiền giữ, tiền còn ở bàn, số chuyển dở, số giao dịch thiếu cân đối và số lô chưa phát lại đều bằng 0.

Ba lượt bật đã theo kịp 146, 143 và 150 lô. Mỗi lần đặt lại từ ảnh trước tải, dựng lại 436 dòng trong 35–39 ms rồi rà riêng từng dòng và sổ kép. Tổng số dòng không đổi, còn số lô phụ thuộc cách nhóm lệnh và xử lý nền.

Trung vị p50 lượt chơi tăng 4,68 ms, khoảng 14,8%. Thời gian phần chơi tăng 196 ms ở trung vị. Lượt bật chậm nhất có p99 326,67 ms. Ba mẫu mỗi cấu hình, tải nền và hạn mức CPU biến đổi chưa đủ chứng minh xu hướng ở phần chậm nhất. Bộ thử chạy theo phản hồi, không phát lệnh với tốc độ cố định. Không dùng kết quả này để kết luận đã qua L3.

## Điều chỉnh trong lúc thử

Bài đầu gặp lỗi chuyển chủ phòng. Đã đợi đủ cả bốn phòng ở trạng thái phục vụ trước khi báo sẵn sàng. Một lượt khác thiếu tin sảnh do thiết bị thứ hai chưa mở danh mục, đã sửa bước đăng ký riêng cho mỗi kết nối. Thêm phân vùng của tài khoản trung chuyển vào dịch vụ thử để buộc xả hết bút toán bàn. Các lần tìm lỗi và lần dùng kết nối cơ sở dữ liệu mới cho từng lời gọi được tách khỏi bảng trên.

## Thử 24 người cùng phòng

Giữ cấu hình tài nguyên và số lượt trên mỗi người. Đặt `BZN_MIXED_PLAYERS=24` cho cả hai chế độ. Mỗi lần qua hai cổng có 25 kết nối, 24 tài khoản, 576 lượt quay mới, 24 lệnh quay gửi lại cùng mã, 24 lượt tra lịch sử, 96 lần đọc sảnh trong lúc chơi, 12 tin sảnh và 11 tin phòng. Vẫn có một bàn hai người. Từng phía nhận tin phải khớp toàn bộ tập tin đúng phạm vi và lịch sử sau khi vào lại. Đơn vị và cách tính trung vị giống bảng trên.

| Lượt | Nhật ký | Tổng | Chơi p50 | Chơi p99 | Sảnh p50 | Sảnh p99 | Tin p50 | Tin p99 | Xả | Lô | Dựng lại | Byte |
|---|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| 1 | Bật | 8674 | 253,74 | 1259,25 | 5 | 135,42 | 292,47 | 448,79 | 179 | 908 | 206 | 894902 |
| 2 | Tắt | 6289 | 231,46 | 751,66 | 1,34 | 70,35 | 294,82 | 396,35 | 154 | 0 | 0 | 0 |
| 3 | Tắt | 8059 | 220,51 | 1259,05 | 3,45 | 104,15 | 257,79 | 420,54 | 52 | 0 | 0 | 0 |
| 4 | Bật | 7426 | 263,96 | 736,33 | 6,78 | 58,98 | 290,63 | 425,42 | 231 | 880 | 185 | 874583 |
| 5 | Bật | 7383 | 267,06 | 703,31 | 6,15 | 74,52 | 302,16 | 447,13 | 272 | 908 | 193 | 872516 |
| 6 | Tắt | 6452 | 231,38 | 670,05 | 3,46 | 72,43 | 269,21 | 460,01 | 2 | 0 | 0 | 0 |
| Trung vị | Bật | 7426 | 263,96 | 736,33 | 6,15 | 74,52 | 292,47 | 447,13 | 231 | 908 | 193 | 874583 |
| Trung vị | Tắt | 6452 | 231,38 | 751,66 | 3,45 | 72,43 | 269,21 | 420,54 | 52 | 0 | 0 | 0 |

Mỗi lần đều khớp 576 mã duy nhất, 1.843 dòng bút toán, 19.391 VIN còn ở người chơi và 576 VIN vào hũ. Phí bàn là 1. Không dư tiền ký quỹ hay tiền giữ. Mỗi lần bật nhật ký, bản phát lại đã bắt kịp toàn bộ 880–908 lô trước khi thử dựng lại. Đặt lại từ ảnh đầu và áp dụng lại 3.124 dòng mất 185–206 ms. Không còn lô tồn ở cuối. Không có trường hợp lệnh tiền bị từ chối trong các lượt đo đã hoàn thành.

Trung vị p50 tăng 32,58 ms, tương đương 14,1%. Trung vị thời gian chạy phần chơi tăng từ 6.452 lên 7.426 ms. Các lượt p99 cao nhất xấp xỉ 1,26 giây ở cả hai chế độ. Đây là thời gian từ thiết bị qua phòng, ví và trở về, chưa thể tách riêng chi phí của PostgreSQL, hàng đợi ở phòng, lịch chạy CPU và mạng nội bộ.

Đã tách thêm 24 mẫu lượt đầu và 552 mẫu còn lại cho bốn lần sau cùng. Không loại mẫu nào khỏi bảng chính.

| Lượt | Nhật ký | p50 đầu, ms | p99 đầu, ms | p50 sau, ms | p99 sau, ms |
|---|---|---:|---:|---:|---:|
| 3 | Tắt | 639,9 | 720,57 | 219,8 | 1259,05 |
| 4 | Bật | 661,07 | 800,63 | 262,87 | 511,23 |
| 5 | Bật | 627,65 | 742,62 | 265,76 | 543,33 |
| 6 | Tắt | 629,46 | 724,25 | 230,54 | 440,04 |

Các lượt đầu trùng với lúc cùng mở bàn, phát tin và bắt đầu chơi. p50 lượt đầu đều cao hơn những lượt sau. Lần thứ ba có p99 cao nhất ở nhóm sau. Trước khi tối ưu cần đo tại từng chặng nhận yêu cầu, chờ phòng, lưu ý định, chờ ví, ghi sổ, phát sự kiện và trả phản hồi. Không bỏ các mẫu đầu hay bỏ qua lượt vượt hạn.

## Tổng kết

- Mười hai lượt chính thức có 3.888 lượt chơi mới, 162 lần thử gửi lại lệnh chơi, 12 ván bàn, 648 lượt đọc sảnh và 150 tin nhắn. Trong đó 1.944 lượt chơi có bật nhật ký. Sáu lượt bật đã đối chiếu trực tuyến và phát lại tổng cộng 3.135 lô. Mỗi lượt dùng dữ liệu mới, không cộng số dư giữa các lần.
- Giữ nhật ký ở chế độ tùy chọn, chưa dùng để thay đường ghi của dịch vụ. Độ trễ khi tranh chấp cao và chi phí lưu thêm là hai việc còn mở. Chưa có đo tải liên tục nhiều máy, kiểm chứng phân vùng đã tách kho hoặc giao dịch với bên thanh toán thật.
- Mốc cần kiểm tiếp là thử lịch phát cố định, tính cả lệnh không phát được, xác nhận ghi đồng bộ qua máy khác, 30 phút sàng lọc rồi hai giờ trên ba máy dữ liệu. Cần tách số liệu máy khách và thời gian riêng của ví để xét ngưỡng tương ứng.

## Kiểm tra hồi quy

Bộ Java qua 276 ca, gồm tám ca mới về nhật ký và thu chi. Đã ép lỗi ghi khi xác nhận cuối bằng một ràng buộc từ chối lô ở cơ sở dữ liệu tạm. Không có tiền bị trừ, mã bị chiếm, dòng chờ còn sót hoặc sự kiện thừa. Khi gỡ ràng buộc và gửi lại cùng mã, chỉ trừ đúng một lần. Đây là mô phỏng lỗi giao dịch, chưa mô phỏng mất ổ vật lý.

Đã chạy riêng bốn bài tích hợp qua hai cổng gồm ví cùng sảnh, sảnh và ghế, bàn có phí, chuyển chủ và lấy lại số dư đã bỏ lỡ. Đều đạt. Những lượt xác minh này không được cộng vào bảng đo. Hai bộ Python qua 7 và 9 ca.

Khi chạy lại kiểm thử ứng dụng, một ca dùng đồng hồ giả trông đợi tin phòng ở giây thứ 13 nhưng để lịch thử lại chọn ngẫu nhiên. Tái hiện được lần hẹn ở mốc 18.275 ms. Đã cố định lịch thử lại trong bài kiểm tra, bổ sung ca hẹn muộn để kiểm tra cả lúc đang chờ và sau khi tái kết nối. Phải giữ đúng một đăng ký, chỉ lấy lại lịch sử một lần và bỏ phòng nếu bị từ chối quyền. Không thay đổi thời gian thử lại của ứng dụng.

Lần kiểm tra cuối qua 136 ca TypeScript cùng kiểm định dạng, kiểm kiểu, quy tắc và tương thích giao thức. Sau khi kết thúc, không còn container thử và số cổng lắng nghe trở về mức trước khi chạy.
