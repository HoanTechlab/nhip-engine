# 0056 · Đối chiếu mã thao tác với giao dịch tức thời

Chấp nhận ngày 16/12/2026. Phạm vi K5.

Bổ sung cho 0009. Trước V14, một mã thao tác mới có thể bị gắn với một giao dịch cũ khác nội dung. Lần đầu trả sai nội dung, lần sau lại trả trùng kèm trạng thái thành công của giao dịch cũ. Một tài khoản chưa mở cũng có thể để lại mã thao tác không có giao dịch.

Khi ghi lượt, ví kiểm loại, trạng thái, tài khoản ghi nợ và mã băm yêu cầu của giao dịch đã có trước khi đăng ký mã thao tác. Khi hai làn tranh một mã, kiểm lại kết quả trong cơ sở dữ liệu sau khi chờ. Chỉ trả trùng khi có chứng cứ tương ứng. Nếu tài khoản chưa tồn tại, gỡ đúng mã vừa tạo trong giao dịch đó. Trường hợp thiếu tiền vẫn lưu kết quả từ chối để lần gọi lại không trừ thêm.

V14 thay thân hàm ghi lượt, dùng được với chữ ký từ V13. Khi nâng từ V12 trở về trước phải tuân thủ [đợt bảo trì V13](0052-hold-owner.md). Không sửa lịch sử. Mã cũ thiếu giao dịch hoặc gắn sai nội dung trả `MISMATCH`. Giữ nguyên các mã đó cho đối soát, không tự phát lại với mã khác. Áp dụng cả khi lĩnh hũ. Kiểm thử trên PostgreSQL gồm hai người tranh mã, người chơi chưa có ví, dữ liệu cũ không khớp và thử lại nhiều lần.
