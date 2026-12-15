# 0050 · Dùng chỉ mục người chơi khi phân trang sổ ví

Chấp nhận ngày 15/12/2026. Phạm vi K5.

## Quyết định

Giữ điều kiện bằng đúng tài khoản đã xác thực và giới hạn mã tài khoản vào miền người chơi trong truy vấn lịch sử. Đây là cùng cận trên với chỉ mục riêng `ledger_entry_player` của V2. PostgreSQL có thể chọn chỉ mục khi tái sử dụng kế hoạch truy vấn cho nhiều giá trị. Không thêm dữ liệu hoặc chỉ mục vào đường ghi.

Trang công bố tối đa 30 giao dịch. Dòng thứ 31 chỉ dùng để phát hiện còn trang sau. Dùng mã giao dịch cuối đã công bố làm cận trên loại trừ cho trang tiếp theo. Tìm theo mã tham chiếu vẫn phải khớp tài khoản và loại tiền. Có thể quay lui bằng cách trả lại truy vấn trước đó.

## Kiểm tra

`WalletHistoryTest` ép PostgreSQL dùng kế hoạch chung, phân tích cùng đầu vào trước và sau khi ghi điều kiện, thử đọc ba trang và truy vấn trái phạm vi. Phép so số dòng bị lọc không phải phép đo độ trễ ở quy mô cụm.
