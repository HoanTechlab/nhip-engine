# 0064 · Đồng hồ lượt và mô phỏng thời gian thực trong phòng có chủ

Chấp nhận ngày 16/12/2026. Mở rộng [0062](0062-hosted-rooms.md) và [0063](0063-ranked-team-replay.md) cho K2–K7. Giao thức bổ sung hai mã 49, 50. Kho nhật ký lên V25. Hai chế độ đều do bộ luật máy chủ lựa chọn.

## Quyết định

Một trận chọn tối đa một cơ chế điều khiển. Trận cũ không có lịch, không tự tạo hạn từ dữ liệu thiếu. Tách đồng hồ mô phỏng khỏi thời hạn ngồi phòng, thời hạn biểu quyết và đồng hồ quyết toán.

| Cơ chế | Nguồn thời gian | Chống áp dụng hai lần |
| --- | --- | --- |
| Lượt riêng | Hạn tuyệt đối lưu trên trận | Mã trận, số lượt, phiên bản và người có lượt |
| Lượt chung | Cùng hạn tới khi đổi lượt | Một biên nhận mỗi bộ phòng, trận, lượt và người. Cho phép phiên bản trong lượt hiện tại |
| Điều khiển liên tục | Nhịp cố định 20, 30 hoặc 60 Hz | Mã trận và thứ tự riêng theo người, lưu cùng ảnh bền |

Giờ PostgreSQL quyết định có đến hạn. Đồng hồ đơn điệu trong tiến trình chỉ xếp lịch đánh thức và giới hạn tuổi mẫu. Khóa phòng trước khi xét hạn hoặc áp dụng. Nút giữ quyền khai thác chỉ mục hạn để phát hiện trận mới và tiếp quản sau lỗi. Mỗi phòng thời gian thực tự hẹn lần đánh thức kế tiếp sau khi ghi thành công. Khi mất quyền, nút cũ không thể ghi thêm qua thế hệ cũ.

Khi hết lượt, gọi hàm thuần của bộ luật. Ghi trạng thái, điểm, xếp hạng, ảnh phát lại và lịch mời ra trong cùng giao dịch đang giữ khóa. Không gia hạn phiên người chơi khi bộ đếm chạy. Khi biểu quyết dừng, thay thế trận hoặc bỏ hoang, trạng thái hết hoạt động loại bản ghi khỏi lịch. Khi một luật hỏng, giao dịch được hoàn tác và phòng được thử lại sau một giây.

## Chi phí và giới hạn

- Vẫn dùng WebSocket. Với mẫu điều khiển, có thể dùng lại đường đến chủ trong 500 ms, tối đa 4.096 mục mỗi nút. Đối chiếu đúng loại lệnh, mã phòng, mã người dùng, thời điểm cấp phiên và tư cách thành viên. Mọi mẫu đều được kiểm tra lại trong giao dịch ghi về quyền tài khoản, người trong trận, vai trò, thời gian hoạt động và thế hệ chủ. Không dùng lại kết quả kiểm quyền này cho giao dịch tài chính.
- Mỗi nhịp lấy mẫu mới nhất mỗi người, chạy theo thứ tự danh sách đầu trận. Khi trễ chỉ chạy bù tối đa bốn bước rồi đặt lại mốc thời gian, không áp đầu vào mới vào quá khứ. Phiên bản tăng theo giao dịch, số nhịp tăng theo bước. Khi máy chậm có thể giảm số ảnh phát. Sau gián đoạn dài thời gian mô phỏng bị ngắt quãng.
- Nút trả kết quả và phát ảnh sau khi ghi. Đường ra chỉ gửi phần công khai tới mã thành viên còn hạn, bỏ qua tài khoản bị đình chỉ và phiên đã thu hồi. Có thể mất phản hồi khi nút dừng sau ghi, vì vậy ứng dụng đọc mốc đầu vào từ ảnh riêng. Ảnh trực tiếp không chiếm vòng lưu sự kiện của phiên. Khung cuối được kiểm lại bằng lịch sử.
- Mỗi nhịp vẫn cần ghi kho phòng. Lưu phát lại ở bốn ảnh mỗi giây mô phỏng để giảm số bản ghi. Vượt giới hạn thì bỏ bản phát lại như 0063. Muốn tăng số phòng tiếp, cần đo riêng chi phí ghi bền và phát ảnh trước khi thay đổi mức bảo đảm.

## Cách kiểm chứng

[Hợp đồng ứng dụng](../../../MATCH-CLOCK.md) · [Kết quả và giới hạn](../../sprints/ENGINE-CLOCK-2026-12-16.md) · [Chấm bằng chứng vận hành](../../../ENGINE-QUALIFICATION.md)
