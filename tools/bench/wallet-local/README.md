# Đo tải ví trên một máy

Dùng JDK 25, Docker, Bash, Python 3 và `ss`. Kiểm dung lượng trống của nơi Docker lưu dữ liệu và ổ chứa kết quả. Chạy từ gốc repo khi không có bài tải khác. Mỗi mức chạy riêng trên PostgreSQL 18.7 tạm thời, cổng động ở 127.0.0.1, bật `fsync` và `synchronous_commit`. Lệnh dừng đúng kho dữ liệu do nó tạo sau mỗi lượt.

```bash
tools/bench/wallet-local/bench.sh 2000 4000 10200
```

Mặc định 30 giây mỗi mức, 5.000 người chơi, 8 làn ví, tối đa 384 lượt đang chờ. Có thể đặt `BZN_LOCAL_SECONDS`, `BZN_LOCAL_PLAYERS`, `BZN_LOCAL_LANES` và `BZN_LOCAL_INFLIGHT`. Lịch cân bằng cần tổng số lượt là bội số của 50. Trong 50 lượt có 28 lượt tức thời VIN, 7 lượt tức thời XU, 12 lượt giữ rồi chốt VIN và 3 lượt giữ rồi chốt XU. Tổng cộng 65 lệnh nếu xong đủ cả nhóm. Luôn dùng dữ liệu thử.

Mỗi mức tải in ba dòng. Dòng đầu đối chiếu lịch với số giao dịch đã gửi, chưa gửi vì đầy và lỡ lịch. Dòng thứ hai phân biệt số xong trước và sau mốc, biên nhận, từ chối nghiệp vụ và lần ví báo quá tải. Dòng cuối đếm lệnh ví và độ trễ. Một giao dịch giữ rồi chốt thành công sinh hai lệnh và một biên nhận. Bộ chấm kiểm tổng này ngay cả với lượt ngắn.

Đọc tệp JSON trong thư mục kết quả dưới `local/`. Các trường dưới `fixedRate` mô tả lịch gốc. Tách `capacityDrops` khi bộ phát hết chỗ chờ, `scheduleMisses` khi bộ phát lỡ lịch và `rejected` khi giao dịch đã bắt đầu nhưng không được chấp nhận. `overloaded` đếm lần ví báo quá tải, kể cả khi thử lại thành công. `businessInWindow` là số hoàn thành trước khi hết giờ. `businessCompleted` tính cả phần xử lý sau mốc đó. Dùng `okOps` để biết số lệnh ví thành công.

Kiểm số dư, giao dịch đã xác nhận, trạng thái và sổ với từng lượt. Lượt ngắn vẫn có thể kết thúc bình thường dù không theo kịp tải. Nếu có lượt bị bỏ, p99 chỉ phản ánh phần đã hoàn tất. Không dùng bài này để nghiệm thu L3. Cụm chuẩn cần ba máy dữ liệu độc lập và xác nhận ghi đồng bộ từ ít nhất một bản sao.
