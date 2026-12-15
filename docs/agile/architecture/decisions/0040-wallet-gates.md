# 0040. Tách chẩn đoán ngắn, sàng lọc và nghiệm thu ví

Bổ sung 0017 và 0023. Hàng chờ thật giữ nguyên. Trong bài lịch cố định, phần trăm độ trễ gom theo thời điểm dự kiến của giao dịch gốc, tính cả thao tác kết thúc sau hạn. Thông lượng tính theo lúc trả kết quả thực, không cộng phần xả cuối. Độ trễ đo tới micro giây ở ngưỡng 20 ms. Trên ngưỡng này dùng cận trên từng khoảng với 128 khoảng mỗi bậc hai.

Ghi mã và trạng thái mong đợi của từng giao dịch vào tệp tạm của bộ phát, 17 byte mỗi mã. Kiểm dung lượng trước khi phát và đọc đối chiếu mỗi lần tối đa 20.000 mã. Tệp được dọn khi đóng chương trình, mất tệp làm vô hiệu lượt đo. Kho dữ liệu ví cần dự toán riêng.

Chế độ chấm nghiêm từ chối cả một lượt lỡ lịch, bị bỏ hay quá tải. Từng cửa sổ và toàn lượt phải qua ngưỡng, đối soát khớp, không có mã chưa rõ. Thay bộ đo và bộ chấm cùng nhau. Bộ chấm mới từ chối báo cáo thiếu cửa sổ. Giữ kết quả lịch sử theo cách đo tại thời điểm ghi nhận.
