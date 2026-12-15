# 0047 · Tra hũ theo tài khoản và mức chơi

Chấp nhận ngày 15/12/2026. Phạm vi K5, K7.

## Quyết định

Ở V11, phép nối hũ theo biểu thức chọn tài khoản chiếm 29,615 giây trong 42,754 giây tổng thời gian hàm chơi tức thời của một lượt đo. V12 tách phép nối thành các lần tra theo khóa trong cùng ảnh dữ liệu của câu lệnh. Bổ sung chỉ mục theo tài khoản nguồn và mức chơi, giữ hàm ở chế độ `STABLE`. Chỉ nhận đúng gợi ý hũ chung hoặc hũ riêng được cấu hình cho mức. Hũ đã dành riêng không thể trở thành hũ chung của trò khác.

Giữ nguyên mã lệnh, thứ tự khóa, kiểm chủ, số dư, sổ, ghi bền, hạn mức và cơ chế nhận tải. Không lưu cấu hình hũ trong bộ nhớ của máy dịch vụ. Chạy nâng cấp trong kỳ bảo trì. Khi cần quay lui, dừng nhận mới, xả hết việc đang chờ rồi dùng phiên bản chuyển đổi mới khôi phục thân hàm ở V8 và bỏ chỉ mục bổ sung.

## Kiểm tra

So kết quả với chính hàm cũ trên 864 tổ hợp trong `WalletServiceTest`. Các lượt đo riêng trên một máy chỉ dùng để so sánh hiệu năng. Chấm theo thời gian hoàn tất giao dịch, ghi riêng số lệnh và phần xả cuối. Xem [biên bản](../../sprints/ENGINE-CORE-2026-12-15.md).
