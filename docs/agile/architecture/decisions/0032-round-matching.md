# ADR-0032. Tính trên toàn bộ vé và hoàn ván

Ngày 14/12/2026. Bổ sung ADR-0027 và 0028 cho A1.

Luật nhận toàn bộ vé đã giữ theo thứ tự ghi ý định, kể cả vé đã chốt sau khi đổi chủ.
Mỗi vé nhận đúng một tổng tiền trả, bao gồm phần dư. Kiểm đủ số vé, số tiền không âm
và khớp mọi quyết định đã bền trước khi gửi quyết định chốt tiếp theo. Không tính trên thứ tự
phản hồi ví hoặc chỉ trên phần vé chưa chốt. Kết quả được rút một lần. Mỗi quyết định vẫn
phải bền trước khi gọi ví và dùng lại đúng mã khi thử lại.

Bộ khớp ghép các cửa liền kề bắt đầu từ 0, tách theo loại tiền, phục vụ theo thứ tự ghi.
Ví dụ phía 0 có hai vé 60 và 40, phía 1 có 75. Lần lượt khớp 60, 15 và 75. Phần dư 25
trả cho người thứ hai. Nếu phía 0 thắng và thưởng bằng vốn đã khớp, tổng trả là 120, 55 và 0.

Chỉ chủ đang phục vụ nhận yêu cầu huỷ cho đúng ván, trước khi ghi kết quả hoặc chốt vé.
Đây là lời gọi nội bộ, chưa mở lệnh quản trị từ máy khách. Kết quả huỷ V3 khoá ván ngay
trong bản ghi, loại lệnh giữ dở và hoàn toàn bộ vé đã giữ qua cơ chế quyết toán.
Không rút kết quả cho ván huỷ. Đọc lại cờ huỷ từ ảnh V8, công bố số ván và cờ trên ảnh phòng.
Máy khách cũ thấy danh sách kết quả rỗng. Chỉ kích hoạt khi mọi chủ đã đọc được định dạng mới.
