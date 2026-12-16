# Đo tải ví trên một máy

Dùng JDK 25, Docker, Bash, Python 3 và `ss`. Kiểm dung lượng trống của nơi Docker lưu dữ liệu và ổ chứa kết quả. Chạy từ gốc repo khi không có bài tải khác. Mỗi mức chạy riêng trên PostgreSQL 18.7 tạm thời, cổng động ở 127.0.0.1, bật `fsync` và `synchronous_commit`. Lệnh dừng đúng kho dữ liệu do nó tạo sau mỗi lượt.

```bash
tools/bench/wallet-local/bench.sh 2000 4000 10200
```

Mặc định 30 giây mỗi mức, 5.000 người chơi, 8 làn ví, tối đa 384 lượt đang chờ. Có thể đặt `BZN_LOCAL_SECONDS`, `BZN_LOCAL_PLAYERS`, `BZN_LOCAL_LANES` và `BZN_LOCAL_INFLIGHT`. Lịch cân bằng cần tổng số lượt là bội số của 50. Trong 50 lượt có 28 lượt tức thời VIN, 7 lượt tức thời XU, 12 lượt giữ rồi chốt VIN và 3 lượt giữ rồi chốt XU. Tổng cộng 65 lệnh nếu xong đủ cả nhóm. Luôn dùng dữ liệu thử.

Mỗi mức tải in ba dòng. Dòng đầu đối chiếu lịch với số giao dịch đã gửi, chưa gửi vì đầy và lỡ lịch. Dòng thứ hai phân biệt số xong trước và sau mốc, biên nhận, từ chối nghiệp vụ và lần ví báo quá tải. Dòng cuối đếm lệnh ví và độ trễ. Một giao dịch giữ rồi chốt thành công sinh hai lệnh và một biên nhận. Bộ chấm kiểm tổng này ngay cả với lượt ngắn.

Đọc tệp JSON trong thư mục kết quả dưới `local/`. Các trường dưới `fixedRate` mô tả lịch gốc. Tách `capacityDrops` khi bộ phát hết chỗ chờ, `scheduleMisses` khi bộ phát lỡ lịch và `rejected` khi giao dịch đã bắt đầu nhưng không được chấp nhận. `overloaded` đếm lần ví báo quá tải, kể cả khi thử lại thành công. `businessInWindow` là số hoàn thành trước khi hết giờ. `businessCompleted` tính cả phần xử lý sau mốc đó. Dùng `okOps` để biết số lệnh ví thành công.

Kiểm số dư, giao dịch đã xác nhận, trạng thái và sổ với từng lượt. Lượt ngắn vẫn có thể kết thúc bình thường dù không theo kịp tải. Nếu có lượt bị bỏ, p99 chỉ phản ánh phần đã hoàn tất. Không dùng bài này để nghiệm thu L3. Cụm chuẩn cần ba máy dữ liệu độc lập và xác nhận ghi đồng bộ từ ít nhất một bản sao.

## Ví đầy đủ trong bài thử tích hợp

Xem [cách đo qua hai cổng](../../../docs/WALLET-JOURNAL.md) và [kết quả đo cùng sảnh, phòng, người chơi, chat](../../../docs/agile/sprints/WALLET-MIXED-2026-12-16.md). Đường này ghi sổ dịch vụ và có tùy chọn ghi thêm nhật ký thay đổi. Không gộp kết quả với bản thử giới hạn dưới đây.

## Vòng lặp tìm cấu hình

[ADR-0059](../../../docs/agile/architecture/decisions/0059-wallet-journal-experiment.md) mô tả phạm vi và phần còn thiếu. Mặc định bộ đo dùng lớp thử `JournalDrill`, có hai loại tiền, quay thường, giữ và chốt. Phần tạo lịch, ghi biên nhận và đo trễ dùng chung với `CellDrill`. Không thể dùng đầu ra này để duyệt triển khai dịch vụ ví.

Dùng Linux x86 có cảm biến nhiệt độ gói CPU, bộ đếm hạ xung, cgroup v2 để giới hạn tài nguyên, Docker cục bộ và tài khoản thường. Đặt `JAVA_HOME` tới JDK 25 và chuẩn bị sẵn đúng bản PostgreSQL 18.7 theo mã băm trong `sandbox.py`. Dành ít nhất 3 GiB trống ở mỗi ổ dùng cho bài đo. Chạy từ gốc repo khi máy rảnh.

```bash
./gradlew :server:services:wallet:drillDist
python3 -B -m unittest discover -s tools/bench/wallet-local
python3 -B tools/bench/wallet-local/loop.py
```

Muốn khảo sát trực tiếp dịch vụ ví, dùng lệnh sau. Chạy riêng từng lần từ máy ảo Java mới. Mỗi lần tạo tài khoản và kiểm tra sổ kế toán bằng `CellDrill` và `grade_wallet.py`. Nếu chưa đạt, giảm lần lượt từ 8 làn xuống 6, 4, 2 và 1 để giảm tranh chấp. Không đổi số lệnh mỗi lô, không tự cài kết quả tìm được vào cấu hình dịch vụ. Đường này có đầy đủ chi phí tạo giao dịch và cập nhật sổ. Không so trực tiếp với lượt đã khởi động của bản ghi thử.

```bash
python3 -B tools/bench/wallet-local/loop.py --service
```

- Mặc định tối đa sáu lượt, 30 giây mỗi lượt, lịch 10.200 giao dịch mỗi giây, 5.000 người và giới hạn 384 lượt đang chờ. Đổi bằng `--seconds` và `--attempts`. Với bản ghi thử, có thể dùng `--batch 256` để kiểm lại từ đầu cấu hình lô 256, chờ 800 micro giây. Dùng `--linger-us 1400` để bắt đầu từ cấu hình lô 128, chờ 1.400 micro giây. Mỗi lần gọi bắt đầu lại số lượt đạt liên tiếp. Trần cứng mỗi lượt là 60 giây và 650.000 giao dịch vì bản thử giữ chỉ mục chống trùng trong bộ nhớ.
- Có thể truyền `--wal-dir` trỏ đến một thư mục cha có sẵn trên ổ thứ hai để tách phần ghi trước của PostgreSQL. Mỗi lượt tạo hai thư mục tạm mới và chỉ thu dọn phần đã tạo. Chạy riêng từng lượt trong mạng cô lập, cổng 5432 trên 127.0.0.1 bên trong, không công bố cổng máy chủ. Tự kiểm tra dịch vụ, cấu hình ghi bền và hạn mức CPU. PostgreSQL và Java chia sẻ một luồng CPU, tối đa 40% khi khởi tạo kho và mặc định 60% khi chạy. Dùng `--cpu-percent 75` để so với mức 75% trên cùng một luồng. Hạn mức cố định trong suốt mỗi vòng tìm cấu hình. Vùng thử có giới hạn bộ nhớ 2 GiB. Mặc định nghỉ 12 giây giữa hai lượt rồi kiểm tra lại cảm biến. Có thể tăng thời gian nghỉ bằng `--rest-seconds 30`.
- Khởi tạo riêng một kho trống mỗi lượt và chuẩn bị phân đoạn ghi trước. Riêng bản ghi thử chạy ba giây ở 1.500 giao dịch mỗi giây để khởi động. Lượt khởi động cũng phải khớp tiền, không được bỏ lịch hay gửi lại. Lượt chính chạy với số dư đầu riêng. Thông lượng tính theo thời điểm hoàn tất. Thời gian từ lịch đến phản hồi bao gồm cả phần chờ. Không bỏ mẫu khi xả sau hạn.
- Phải đạt ba lượt liên tiếp cùng cấu hình. Ở lịch 10.200, cần ít nhất 10.000 giao dịch mỗi giây trong hạn, p99 giao dịch và lệnh đều dưới 20 ms, không rớt lượt, lỡ lịch, gửi lại, báo quá tải hoặc từ chối. Sai tiền, thiếu biên nhận, hỏng nhật ký, lỗi dịch vụ hay quá nhiệt dừng hẳn. Hết cấu hình hoặc hết lượt trước khi đủ ba lần thì báo chưa đạt.
- Dùng `--ceiling 14200 --attempts 12` để thăm dò cao hơn. Chỉ tăng lịch sau ba lượt đạt, mỗi bước thêm tối đa 2.000. Mức yêu cầu ở mỗi bước bằng lịch trừ 200 giao dịch mỗi giây. Kết quả là mức đã lặp lại được trong phạm vi thử. Không suy ra giới hạn tối đa hoặc năng lực chạy dài.
- Đọc từng tệp JSON trong `local/wallet-loop-*`. Phần `runs` gồm khởi động rồi đo ở bản thử, một báo cáo ở chế độ dịch vụ. `cpuSeconds` gồm khởi động Java, phát tải và đọc lại dữ liệu của kịch bản. `memoryPeak` gồm bộ nhớ của PostgreSQL, Java và phần đệm tệp. Ở bản thử, `journalBytes` gồm bảng nhật ký và chỉ mục của cả hai lượt, không tính tệp ghi trước. Các cờ `separateWal` và `peakC` cho biết hai thư mục có khác thiết bị và nhiệt độ cao nhất lấy mẫu được. Không đưa các tệp này vào Git.

Bộ đo kiểm kê cổng trước khi chạy. Khi máy bận hoặc cảm biến không sẵn sàng, bài thử tự dừng. Bộ ngắt dừng đúng vùng thử khi chạm 92°C, có hai mẫu liên tiếp từ 88°C cách nhau 100 ms hoặc bộ đếm hạ xung tăng. Tệp có đuôi `.aborted.json` ghi nhận lượt bị ngắt, không được tính là một lượt đo. Nếu chạm ngưỡng nhiệt, kiểm tra tải nền và tản nhiệt trước khi thử lại. Không tăng ngưỡng để lấy đủ mẫu.
