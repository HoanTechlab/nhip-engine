# 0059 · Đo chi phí ghi ví theo lô và khôi phục từ nhật ký

Chấp nhận ngày 16/12/2026. Phạm vi K5, K7.

## Bối cảnh

Ngay cả sau khi tách ổ ghi trước và chuẩn bị sẵn phân đoạn, phép đo cục bộ 18 giây của V15 vẫn bỏ 4.122 lượt. Trong 21.094 lần ghi của cấu hình sáu làn, không có lần chờ xác nhận nào từ 32 ms trở lên. p99 giao dịch vẫn là 73,215 ms. Chỉ cải thiện thời gian đồng bộ ổ đĩa chưa giải quyết được chi phí chung của hàng chờ, cập nhật và xác nhận nhiều bảng.

## Quyết định

Thử một chủ ghi theo thứ tự, gom các lệnh đã đến và lưu lệnh cùng kết quả vào một bản ghi PostgreSQL cho mỗi lô. Bộ thử tách biệt trong mã kiểm thử. V15 vẫn là đường ghi của dịch vụ. Giữ [ADR-0004](0004-write-authority-at-commit.md) và [ADR-0006](0006-journal-before-wallet.md) cho hệ thống đang vận hành. Không đưa cách ghi mới vào phòng, cổng kết nối hoặc cơ sở dữ liệu thật.

- Chỉ thử kịch bản cân bằng, hai loại tiền, một trò và một hũ. Mỗi giao dịch có mã UUIDv7. Lưu đủ đầu vào cố định và biến đổi để dựng lại số dư, số giữ, phần nhà cái, phần hũ, mã thao tác và trạng thái. Chặn cùng mã khác nội dung. Bản thử so khớp cả hạn giữ và cặp mã thao tác, mã giao dịch.
- Trạng thái tạm thuộc luồng ghi. Mỗi lần ghi phải tăng đúng số thứ tự với đúng `owner_epoch` trong cùng giao dịch PostgreSQL. Chỉ trả thành công sau xác nhận ghi bền. Nếu lỗi, ngừng luồng, bỏ bản tạm và khôi phục trước khi nhận lệnh mới. Nếu mất phản hồi, gửi lại cùng mã sau khi khôi phục.
- Khi khôi phục, tăng đời chủ ghi, đọc từ đầu theo thứ tự với số dòng mỗi lần đọc có giới hạn. Kiểm CRC32C để phát hiện hỏng dữ liệu, kiểm thứ tự, tính lại kết quả từng lệnh và tổng hai quỹ. Đối chiếu biên nhận, số dư từng người và đóng góp hũ theo mô hình độc lập của máy phát. CRC32C không chống sửa có chủ ý.
- Tài khoản ban đầu và chỉ mục chống trùng nằm trong giới hạn bài thử. Dữ liệu khởi động và đo có hai mã lượt riêng. Cấm dùng kết quả `journal-lab` để chấm dịch vụ ví, kể cả khi đạt ngưỡng trong bài ngắn.

## Điều kiện xem xét áp dụng

Còn thiếu hủy và hết hạn, nạp và chuyển, ký quỹ bàn, trả hũ lớn, lịch sử, sự kiện sau ghi, phân vùng, đồng bộ đọc, phục hồi có ảnh chụp, giới hạn bộ nhớ dài hạn và đối soát sổ kép đầy đủ. Phải chứng minh khả năng theo kịp của các bảng phục vụ đọc, so toàn bộ chuyển trạng thái với ví hiện hành và thử sự cố mất chủ trước khi đề xuất đổi ví. Cần quyết định kiến trúc riêng cho việc chuyển đổi. Nghiệm thu L3 vẫn theo kế hoạch K7 trên cụm có bản sao đồng bộ.
