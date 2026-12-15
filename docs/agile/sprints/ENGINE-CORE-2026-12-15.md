# Biên bản hoàn thiện lõi

[Kế hoạch và điều kiện nghiệm thu](../architecture/ENGINE-CORE-2026-12-15.md). Các mốc bên dưới ghi kết quả cục bộ. Chưa cấp chứng nhận tải hoặc vận hành thật.

## Điểm xuất phát

Ở `1715681`, mô phỏng xác nhận giữ tiền ngay sau từng yêu cầu cho thấy vé 10.001 bị giới hạn dù không còn lệnh chờ. Bộ đo `CellDrill` chỉ lập lịch tối đa 1.200.000 lượt. Với 612.000 lượt giả lập và 6.000 lượt bỏ, bộ chấm cũ vẫn cho qua ở 10.100 giao dịch mỗi giây. Đây là ba trường hợp cần kiểm lại sau sửa.
