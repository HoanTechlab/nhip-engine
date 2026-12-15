# 0042 · Ghi nhật ký theo lô và giới hạn độc lập theo ván

Chấp nhận ngày 15/12/2026. Phạm vi K2.

Trần vé mỗi ván là 100.000. Lệnh tiền đang chờ vẫn tối đa 512, mỗi mã tối đa 8 nơi nhận phản hồi. Giới hạn theo ván cũng chặn tăng bộ nhớ vô hạn. Các cổng lưu không hỗ trợ ghi lô vẫn nhận từng bản ghi.

Áp V17 trước khi nâng máy chủ. Một phòng chỉ gửi một lô tại một thời điểm. Lấy các bản ghi liền nhau cùng loại ở đầu hàng, tối đa 64, không đợi gom thêm. Chỉ gom ý định đặt, xác nhận giữ, từ chối, loại và quyết toán. Ghi riêng mốc khóa, kết quả và đổi ván. Hàm cơ sở dữ liệu gọi lại kiểm tra hiện hành trên từng bản ghi trong một giao dịch. Khi mất quyền, sai thứ tự, chặn hoặc lỗi giữa lô, cả lô quay lui. Hạn mức dự phòng có thể từ chối cả lô ở sát ngưỡng.

Khi mất phản hồi, đọc lại đúng thế hệ và đối chiếu mã, loại, nội dung, thứ tự. Áp đúng một lần nếu đủ lô. Nếu không thấy bản ghi nào thì xếp lại đầu hàng theo thứ tự ban đầu. Dừng xử lý khi thiếu một phần hay đổi chủ. Chỉ yêu cầu ví sau khi có bằng chứng ghi trọn lô. Máy chủ cũ đọc được nhật ký mới, cần xả các ván vượt 10.000 vé trước khi quay lui.
