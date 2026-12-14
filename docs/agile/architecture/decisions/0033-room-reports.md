# ADR-0033. Báo cáo phòng từ nhật ký đã ghi

Ngày 14/12/2026. Bổ sung ADR-0025 và 0032.

`game_room_catalog` lấy trò, phòng, mã ví, hũ mặc định của lượt, mã phí và số ván từ cùng
danh mục. Không gán phí cho phòng không dùng tiền. Tên mã dùng để tra cấu hình, không tự thu phí.
Các ván có kết quả và các ván huỷ được đếm riêng. Đây là số quyết định đã ghi, có thể chậm
hơn chủ phòng và không xác nhận rằng mọi bút toán đã xong.

Mỗi lần tổng hợp đọc tối đa 512 bản ghi mỗi phòng, 64 phòng mỗi lượt. Khoá con trỏ báo cáo,
không khoá sổ ví hoặc hàng chủ. Chỉ chọn trường phục vụ báo cáo. Không đưa người gửi, số dư,
nội dung trò, mã thao tác hay dữ liệu riêng vào bảng báo cáo. Gắn phiên bản theo lịch sử gói
tại vị trí sự kiện. Đoạn trước khi ghim dùng phiên bản đầu tiên đã xác minh lúc chuyển đổi.

Mã bản ghi là khoá chống trùng. Bản cũ chưa có mã dùng cặp phòng và thứ tự. Mỗi cặp đó là duy nhất.
Nếu thiếu dữ liệu hoặc mã trùng khác nội dung báo cáo thì hoàn tác toàn lô, giữ nguyên vị trí,
ghi cảnh báo theo phòng và thử lại sau. Giữ phân vùng gốc cho tới khi kiểm đủ mốc báo cáo.
Không cấp tài khoản báo cáo quyền đọc bảng nhật ký gốc hoặc sổ ví.

Để kiểm tra lại phòng 12 sau vị trí 0, dùng `SELECT bzn_room_history_step(12,0,512)` trên bản
thử. Dùng giá trị trả về cho trang tiếp theo. Phát lại có vị trí tường minh không tăng bộ đếm
hoặc thay đổi con trỏ đang chạy. Không bỏ qua lỗ hổng bằng cách sửa con trỏ.
