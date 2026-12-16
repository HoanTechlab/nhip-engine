# Thử giảm chi phí ghi ví trên máy cấu hình thấp

Ngày 16/12/2026. Tiếp theo [đợt đối soát ví](ENGINE-CORE-2026-12-16.md) và [kế hoạch K5, K7](../architecture/ENGINE-CORE-2026-12-15.md), mốc mã nguồn `3794105` của `integration/p0.2`. Phạm vi là ví. Chưa đo gộp với máy chủ sảnh, phòng, người chơi và trò chuyện.

**Kết luận.** Bản thử nhật ký đạt ba lượt độc lập 30 giây ở hạn mức 75% một luồng CPU, bình quân 10.198,76 giao dịch mỗi giây trong hạn, p99 giao dịch cao nhất 8,973 ms. Cả 918.000 giao dịch đã phát đều đối soát đúng. **Ví V15 vẫn chưa đạt ngưỡng.** Chỉ đưa sửa lỗi chờ rỗng vào đường phục vụ. Không triển khai phép thử làm ví thật.

## Tiêu chí

Lịch cố định 10.200 giao dịch mỗi giây trên 5.000 người, 384 lượt đang chờ. Mỗi 50 giao dịch có 28 lượt quay VIN, 7 lượt quay XU, 12 lượt giữ rồi chốt VIN và 3 lượt giữ rồi chốt XU. Tổng 65 lệnh ví. Cần ít nhất 10.000 giao dịch mỗi giây hoàn tất trong hạn. p99 là thời gian mà 99% mẫu không vượt quá, cần dưới 20 ms cho cả giao dịch và từng lệnh. Không chấp nhận một lượt bỏ, lỡ lịch, gửi lại, quá tải, từ chối hay sai đối soát.

Máy có 4 lõi, 8 luồng, khoảng 23 GiB RAM và hai ổ SSD. PostgreSQL 18.7 bật ghi đồng bộ, `fsync` và ghi toàn trang. Chỉ dùng cơ sở dữ liệu tạm. Tải nền và nhiệt độ thay đổi trong khi đo. Các phép đo ngắn dùng tìm hướng tối ưu. Nghiệm thu L3 vẫn cần ba máy dữ liệu độc lập, xác nhận đồng bộ từ ít nhất một bản sao, 30 phút sàng lọc rồi hai giờ và kiểm từng cửa sổ năm phút.

## Đường ghi V15

Mỗi dòng là một lượt 18 giây, 183.600 giao dịch theo lịch. WAL là nhật ký ghi trước của PostgreSQL. Mặc định dữ liệu và WAL cùng trên NVMe. Cột bỏ là bộ phát hết chỗ chờ. Cột lỡ là các lượt chưa kịp phát khi hết giờ. p99 chỉ có trên phần đã phát, gồm cả phần xử lý sau hạn.

| Cấu hình | Đúng hạn mỗi giây | Bỏ | Lỡ | p99 giao dịch, ms | p99 lệnh, ms |
|---|---:|---:|---:|---:|---:|
| Mặc định, 8 làn | 9.044,4 | 20.436 | 8 | 104,447 | 75,263 |
| Ghi trực tiếp với open_datasync | 9.280,7 | 16.387 | 0 | 98,303 | 73,215 |
| Tắt khởi tạo WAL bằng số 0 | 8.120,2 | 37.114 | 0 | 110,591 | 77,823 |
| Phân đoạn WAL 256 MiB | 9.585,2 | 10.835 | 0 | 87,551 | 55,807 |
| 256 MiB và open_datasync | 9.381,3 | 14.479 | 0 | 94,207 | 60,415 |
| WAL trên SATA | 9.432,2 | 13.696 | 0 | 93,695 | 70,655 |
| WAL trên SATA và open_datasync | 9.437,3 | 13.596 | 7 | 95,231 | 71,679 |
| Cả hai trên SATA | 9.233,3 | 17.022 | 0 | 103,935 | 78,335 |
| Khởi động riêng, WAL trên SATA, 6 làn | 9.960,1 | 4.122 | 0 | 73,215 | 49,151 |
| Khởi động riêng, WAL trên SATA, 8 làn | 9.819,0 | 6.706 | 0 | 74,239 | 45,055 |
| Khởi động riêng, cùng trên NVMe, 8 làn | 9.924,7 | 4.703 | 0 | 73,727 | 46,847 |

Ba dòng cuối dùng thêm bộ đếm thời gian, chuẩn bị 64 phân đoạn WAL 16 MiB trên kho tạm, bộ đệm chia sẻ 512 MiB, bộ đệm WAL 16 MiB, ngưỡng WAL 1.536 MiB và 4 GiB. Sáu giây khởi động có lịch riêng 42.000 lượt. Số biên nhận khởi động theo thứ tự là 40.727, 40.480 và 39.029. Cả ba giai đoạn khởi động đều thiếu lượt. Không tách riêng được tác động của từng thay đổi ở nhóm này.

Lượt sáu làn có 179.478 biên nhận, 179.282 giao dịch hoàn tất trong hạn và 196 giao dịch xong sau hạn. Ví xử lý 233.347 lệnh, không trả quá tải, không từ chối và không sai số dư. Vẫn còn thiếu công suất và p99 cao. Không đổi mặc định dịch vụ theo các số đo đơn lẻ.

## Thử ghi theo lô

[Quyết định 0059](../architecture/decisions/0059-wallet-journal-experiment.md) và [cách chạy](../../../tools/bench/wallet-local/README.md). Mỗi lô đi qua một lần kiểm quyền và ghi bền. Sau khi đóng luồng ghi, mở kết nối mới, phát lại nhật ký và đối chiếu với bộ phát. Bộ thử có ít công việc hơn V15, đặc biệt chưa duy trì các bảng sổ và truy vấn của dịch vụ. Không dùng hai nhóm số để kết luận tốc độ tăng của ví thật.

Hai lượt thăm dò ban đầu dùng giới hạn tài nguyên khác nhau và chưa đặt trước dung lượng bảng băm. Mỗi lượt khởi động riêng 3 giây ở 1.500 giao dịch mỗi giây. Hai lượt chính đều không đạt.

| Giây | Hạn mức CPU chung | Đúng hạn mỗi giây | Bỏ | Lỡ | p99 giao dịch, ms | p99 lệnh, ms | Biên nhận đã kiểm |
|---:|---:|---:|---:|---:|---:|---:|---:|
| 10 | 1,2 | 10.187,8 | 104 | 0 | 9,015 | 5,092 | 101.896 |
| 18 | 0,8 | 10.181,1 | 326 | 0 | 26,751 | 18,213 | 183.274 |

Sau đó, đặt trước dung lượng chỉ mục mã giao dịch và mã thao tác, dùng bộ thu gom bộ nhớ ZGC, chuẩn bị tám phân đoạn WAL, giới hạn chung 60% thời gian một CPU cho PostgreSQL và máy ảo Java trong lúc chạy. Mỗi lượt đối chiếu cả 4.500 giao dịch khởi động riêng. Trong nhóm dưới, lô tối đa 128 lệnh và thời gian chờ thêm 800 micro giây.

| Phạm vi lập lịch | Giây | Đúng hạn mỗi giây | Bỏ | Lỡ | p99 giao dịch, ms | p99 lệnh, ms | Phát lại, ms |
|---|---:|---:|---:|---:|---:|---:|---:|
| Nhiều luồng CPU, chu kỳ cấp thời gian 2,5 ms | 10 | 9.880,2 | 3.172 | 0 | 72,191 | 62,719 | 559 |
| Một luồng CPU, chu kỳ 3 ms, lần 1 | 10 | 10.197,5 | 0 | 0 | 10,950 | 7,873 | 270 |
| Một luồng CPU, chu kỳ 3 ms, lần 2 | 10 | 10.196,5 | 0 | 0 | 10,272 | 7,601 | 264 |

Lượt dùng nhiều luồng còn bỏ 205 giao dịch khi khởi động. Hai lượt một luồng đều có 102.000 giao dịch và 132.600 lệnh hoàn tất, không có lệnh gửi lại, từ chối hay giao dịch lệch sổ thử. Riêng 25 và 35 giao dịch xong sau hạn, đã loại khỏi thông lượng. Độ trễ lớn nhất là 44,577 và 41,066 ms. Hai lượt thuộc hai vòng khác nhau. Mỗi vòng bị ngắt do nhiệt ở lần kế tiếp. Không cộng hai vòng để chứng nhận ba lần liên tục. Cả phạm vi lập lịch lẫn chu kỳ cấp thời gian có thay đổi, chưa thể kết luận mức đóng góp của riêng từng yếu tố.

## Sửa lỗi khi CPU ít luồng

Ở cấu hình hai luồng Java, phép thử chuyển chủ bàn ký quỹ đã hết hạn chờ phản hồi. Với chu kỳ quét khoản giữ bằng 0, một làn gọi `poll(0)` ngay cả khi rỗng. Khi không còn phân vùng nào, bước quét cũng trở về ngay. Làn có thể chiếm luồng chạy dù không có việc.

[Thay đổi cấu hình](../../../server/services/wallet/src/main/java/bzn/wallet/pg/PgWalletService.java) ở `5f94dd2` dùng lại mặc định 100 ms nếu nhận số 0, bác số âm, giữ nguyên số dương. Lệnh đến vẫn đánh thức hàng đợi ngay. Việc trả tiền cho khoản giữ hết hạn vẫn hoạt động. Chu kỳ mặc định trước đó cũng là 100 ms. Không gán kết quả tối ưu của trường hợp số 0 cho tải V15 mặc định.

Đo riêng một làn trống không còn quyền ghi, trên một luồng hệ điều hành, hạn mức 30% CPU. Sau 120 ms khởi động, dùng bộ đếm thời gian CPU của luồng trong 750 ms. Trước sửa mất 213,333 ms CPU, sau sửa 0,730 ms. Đây là một cặp đo khi rảnh, không suy ra tốc độ ghi tiền.

Hai phép thử phòng trước đó đọc ngay khi thấy giao dịch hoặc nhật ký đã ghi xong. Luồng xử lý của phòng có thể vẫn đang đối soát, hoặc chủ mới chưa công bố phòng. `d5a1f95` chờ cả điều kiện tiền và trạng thái phục vụ trong cùng hạn 30 giây. Giữ nguyên kiểm tra kết quả ván, số dư, số lần chốt, lỗi và quyền sở hữu.

## Vòng thử có giới hạn tài nguyên

Các lượt bên dưới dùng mạng cô lập, hai ổ tách dữ liệu và WAL, giới hạn bộ nhớ vùng thử 2 GiB. Các tiến trình chỉ chạy trên một luồng CPU, có hạn mức chung từ 60% đến 75% tùy vòng thử. Không thêm hàng đợi, không thay đổi mốc 384, không dùng xác nhận sớm. Mỗi lượt dựng kho mới, không gộp số liệu giữa các lần khởi động.

**Dịch vụ V15 với hạn mức 60%.** Ở lịch 10.200 mỗi giây, một lượt 10 giây trên 8 làn từ máy ảo Java mới có 17.839 giao dịch hoàn tất trong hạn, 18.223 biên nhận, 23.685 lệnh thành công, 83.770 lượt không gửi vì đầy và 7 lượt lỡ lịch. p99 giao dịch 761,855 ms, p99 lệnh 688,127 ms. Ví không trả quá tải hoặc từ chối, đối soát không lệch. Cần phân biệt giới hạn này với nhóm V15 ban đầu có nhiều CPU hơn. Không lấy số liệu bản thử để ước lượng công suất V15.

**Nhật ký thử với hạn mức 60%.** Loạt dò năm lượt 10 giây có hai lượt lô 128 đạt trước khi lượt thứ ba bỏ 16 và lỡ 1. Vòng lặp thử lô 256, hai lượt còn lại đạt. Vòng xác nhận sau đó bắt đầu lại từ đầu với cùng lô 256, chờ gom thêm 800 micro giây. Cả ba lượt sau đạt tiêu chí ngắn, kiểm đủ 306.000 giao dịch và 397.800 lệnh tính chung, không bỏ, lỡ, từ chối, gửi lại, sai tiền hoặc sai biên nhận. Mỗi lượt khởi động còn kiểm thêm 4.500 giao dịch riêng.

| Lượt 10 giây | Hoàn tất trong hạn | Xong sau hạn | p99 giao dịch, ms | p99 lệnh, ms | Dựng lại, ms | Nhiệt cao nhất, °C |
|---|---:|---:|---:|---:|---:|---:|
| 1 | 101.936 | 64 | 11,392 | 8,134 | 262 | 83 |
| 2 | 101.987 | 13 | 12,362 | 8,859 | 263 | 80 |
| 3 | 101.960 | 40 | 10,325 | 7,177 | 251 | 78 |

Ba lượt độc lập có khoảng nghỉ. Không coi là một lượt liên tục 30 giây. Khi kéo dài mỗi lượt thành 30 giây, loạt đầu bỏ lần lượt 0 và 4 giao dịch, lượt tiếp theo bị ngắt nhiệt. Loạt kế bỏ lần lượt 18, 46 và 0 giao dịch với các cấu hình lô lần lượt 256, 128 và 128. Không xác nhận đủ ba lượt dài ở hạn mức 60%.

**Kiểm tra các đợt dồn.** Trong một lượt chẩn đoán 20 giây có bộ đếm tạm, số lượt đang xử lý thường quanh 70, đạt 347–359 ở các giây có thu gom bộ nhớ ZGC. Lượt này lỡ một giao dịch. Đổi sang G1 với mục tiêu tạm dừng 4 ms trong một lượt riêng 25 giây cho p99 giao dịch 43,263 ms và bỏ 3.322 lượt. Giữ ZGC. Cấp 75% của cùng một luồng CPU cho lượt chẩn đoán 30 giây, số chờ cao nhất quan sát được là 270, p99 giao dịch 8,128 ms và phát đủ lịch. Không đưa lượt có bộ đếm tạm vào chuỗi xác nhận.

**Nhật ký thử với hạn mức 75%.** Hai lượt 30 giây đầu có 305.979 và 305.975 giao dịch hoàn tất trong hạn, p99 giao dịch 8,294 và 7,635 ms, đều khớp 306.000 biên nhận. Lượt thứ ba chạm 92°C và bị hủy. Các lượt bị ngắt không được tính là lượt đạt hoặc dùng để nối hai vòng thử.

Khi tăng khoảng nghỉ giữa hai lượt từ 12 lên 30 giây, loạt kế tiếp ở lô 256 không đầy hàng chờ nhưng lỡ 1 giao dịch. Phép dò sau đó chuyển sang lô 128 với thời gian gom 1.400 micro giây. Hai lượt ở cấu hình này đều đạt. Đợt xác nhận mới bắt đầu đếm lại từ đầu, giữ nguyên thời gian nghỉ 30 giây. Chạy ba lượt riêng, mỗi lượt 30 giây, cùng cấu hình.

| Lượt | Xong trong hạn | Xong sau hạn | p99 giao dịch, ms | p99 lệnh, ms | Trễ giao dịch lớn nhất, ms | Lô đã ghi | Dựng lại, ms | Đỉnh nhiệt, °C |
|---|---:|---:|---:|---:|---:|---:|---:|---:|
| 1 | 305.967 | 33 | 8,973 | 6,534 | 35,091 | 11.492 | 582 | 85 |
| 2 | 305.964 | 36 | 8,867 | 6,461 | 32,015 | 11.490 | 564 | 86 |
| 3 | 305.957 | 43 | 8,891 | 6,461 | 35,571 | 11.504 | 572 | 88 |

Tổng 918.000 giao dịch tương ứng 1.193.400 lệnh ví và 34.486 lần ghi lô. Đối chiếu lại đủ 918.000 biên nhận. Không lỡ lịch, không đầy chỗ chờ, không gửi lại, không từ chối, không báo quá tải và không sai tiền. Thông lượng tính từ 917.888 giao dịch đúng hạn chia tổng 90 giây đo. Không tính 112 giao dịch xong sau hạn hoặc 13.500 giao dịch khởi động. Độ trễ vẫn tính cả phần xả sau hạn.

Bộ nhớ cao nhất của cả vùng thử xấp xỉ 1.064 MiB, bao gồm bộ đệm tệp. Số giây CPU mỗi lượt nằm trong khoảng 14,106–14,285 tính cả khởi động Java, chạy hai lịch và dựng lại số dư. Đây là lượt đo theo thời gian cố định, không xác định mức tối đa của phần cứng. Dựng lại từ nhật ký trên cùng máy còn bộ đệm tệp khác với khôi phục cả cụm sau khi mất máy.

Lệnh lặp lại từ gốc repo, sau khi đã đặt `JAVA_HOME` và chuẩn bị ảnh Docker. Để tái hiện bố trí hai ổ, thư mục `local/wal-test` phải có sẵn trên ổ thứ hai, đồng thời ổ chứa thư mục kết quả còn đủ dung lượng.

```bash
./gradlew :server:services:wallet:drillDist
python3 -B tools/bench/wallet-local/loop.py --wal-dir local/wal-test --seconds 30 --attempts 5 --cpu-percent 75 --linger-us 1400 --rest-seconds 30
```

**Việc cần làm trước khi cân nhắc thay ví.** Thiết kế cách cập nhật sổ, lịch sử và sự kiện từ nhật ký với khả năng phát lại không nhân đôi. Đo riêng độ trễ cập nhật, tồn đọng, chi phí giữ chỉ mục và sao lưu. Đối chiếu mọi loại lệnh, bao gồm hủy, hết hạn, chuyển, trả hũ, ký quỹ và tranh chấp khi đổi chủ. Phải thử lại cả luồng phòng và ví cùng tải, khôi phục từ ảnh và nhật ký, rồi mới đủ cơ sở đánh giá trên cụm chuẩn.

## Kiểm chứng phần mềm

- `./gradlew build` đã qua, 268 ca Java gồm 93 ca ví và 40 ca cụm. Trong nhóm ví có 6 ca riêng cho bản ghi thử. So 100 giao dịch cân bằng với dịch vụ thật trên dữ liệu thử, bao gồm số phiên bản, số dư và trạng thái. Kiểm mất phản hồi ngay sau ghi, lặp và xung đột mã, đổi chủ, tràn số ở giữa lô, hỏng nội dung, thiếu lô và từ chối cấu hình ghi bất đồng bộ.
- Trong lần chạy đầu, ca ký quỹ hết hạn và ba ca phòng gặp sai thời điểm quan sát hoặc quá hạn. Sau sửa chu kỳ và chờ phản hồi phòng, lượt hai còn một ca mất quyền giữ phòng. `a51c01c` dùng lại kết nối qua HikariCP ở bộ kiểm tra để tránh mở kết nối mới mỗi lần đọc 20 ms, tương tự dịch vụ thật. Lần chạy lại đủ 40 ca đều qua, giữ nguyên thời hạn thuê 1.500 ms và chu kỳ gia hạn 200 ms.
- 135 ca TypeScript cùng kiểm tra mã, kiểu dữ liệu, quy tắc giao thức và tương thích giao thức đã qua. 16 ca Python đã qua, gồm 9 ca vòng lặp và 7 ca chấm dịch vụ. Bộ chấm dịch vụ từ chối đầu ra bản thử. Hướng dẫn và các lệnh kiểm tra Python có trong [bộ đo cục bộ](../../../tools/bench/wallet-local/README.md).
- Giai đoạn dò V15 ban đầu đã thấy CPU chạm 100°C và hạ xung. Có cả mẫu nền 99°C khi chưa mở kho thử. Bộ đo mới dùng giới hạn riêng, kiểm trước khi chạy rồi ngắt khi nhiệt cao hoặc phát hiện hạ xung. Không thay cấu hình hệ điều hành hay dịch vụ đang vận hành.
