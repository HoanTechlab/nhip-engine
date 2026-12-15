# 0057 · Giảm số câu ghi sổ cho một lượt và dùng lại kế hoạch truy vấn

Chấp nhận ngày 16/12/2026. Phạm vi K5, K7.

## Lý do

Khi tạo tải hỗn hợp, thống kê câu lệnh bên trong hàm PostgreSQL cho thấy một lượt có góp hũ tra lại nhà cái và hũ sau khi đã xác định đúng mức. Mỗi lượt cũng ghi riêng dòng hũ vào hai bảng. Gọi lặp cùng dạng câu lệnh theo khóa còn tốn thời gian lập lại kế hoạch.

## Quyết định

V15 gộp hàm nội bộ `bzn_wallet_post_spin` vào `bzn_wallet_spin`. Lượt có góp hũ vẫn kiểm người chơi, nhà cái, loại tiền, mức và hũ bằng `bzn_wallet_target_pot` của V12. Lượt không góp hũ giữ bước kiểm riêng nhà cái. Giữ phép so biên nhận của [0056](0056-spin-receipts.md), khóa, cập nhật số dư có điều kiện và thứ tự trả lỗi. Ghi ba dòng sổ bằng một câu và hai dòng chờ cộng dồn bằng một câu trong cùng giao dịch. Giữ nguyên số dòng, mã và số thứ tự.

Chỉ đặt `plan_cache_mode=force_generic_plan` trong ba hàm ghi lượt, giữ và chốt. Đây là cách dùng lại kế hoạch truy vấn trong PostgreSQL. Kết nối trở về chế độ cũ khi hàm trả về. Không đổi xác nhận ghi bền, số làn hoặc giới hạn hàng đợi.

## Kiểm chứng và triển khai

Chạy `WalletWritePlanTest` trên cùng dữ liệu trước và sau nâng từ V14, so kết quả, tài khoản, biên nhận, sổ và khoản chờ cộng. Chạy lại phép đo khi số phân vùng tháng hoặc phân bố dữ liệu thay đổi vì kế hoạch chung có thể chọn đường đọc kém hơn. Đo cục bộ chưa đủ để duyệt L3.

Mã ứng dụng gọi hàm công khai. Đối chiếu các công cụ SQL ngoài repo trước khi bỏ hàm nội bộ. Nếu nâng từ trước V13 phải ngừng nhận lệnh, xử lý nốt, dừng hết ví cũ rồi mới nâng lược đồ và khởi động phiên mới.
