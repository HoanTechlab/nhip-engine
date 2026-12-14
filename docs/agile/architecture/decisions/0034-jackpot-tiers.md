# ADR-0034. Hũ theo trò, mức và loại tiền

Ngày 14/12/2026. Bổ sung ADR-0006 và ADR-0033.

## Nguồn và quyền chi

Ví sở hữu liên kết từ trò, mức cược và loại tiền đến đúng một tài khoản hũ. Khi không có
liên kết riêng cho mức đó, lượt có thể dùng hũ chung trùng mã trò, trừ khi tài khoản đó thuộc
một liên kết riêng khác. Mức 0 trong bản tin biểu thị hũ chung. Mã trò từ chủ phòng được kiểm
với tài khoản nguồn và loại tiền người chơi. Máy khách không chọn tài khoản hũ.

Đăng ký bằng `bzn_wallet_open_tier` trước khi mở nhận lượt. Đã có tài khoản nguồn, cần mã hũ
mới chưa dùng. Ví dụ `SELECT bzn_wallet_open_tier(1100,100,1,1200)`. Lặp cùng bộ tham số giữ
nguyên tài khoản. Không cấp lại mã, dùng chung tài khoản giữa các mức hoặc đổi nguồn. Các
hàm ghi sổ và bảng gốc chỉ dành cho dịch vụ ví có quyền truy cập trực tiếp cơ sở dữ liệu.
Chỉ nguồn bên ngoài và nhà cái cùng loại tiền được gọi lệnh cộng tiền.

Khi ghi cược và thưởng, các lệnh rút cùng một hũ tuần tự trên khoá hàng PostgreSQL.
Số có thể lĩnh được tính trên số dư đã áp dụng trước lượt. Hoàn tác giao dịch cũng hoàn tác chi.
Phát lại dùng mã lượt, mã giao dịch, băm nội dung và bút toán thưởng gốc. Chủ phân vùng hũ
cộng các khoản góp đang chờ. Cần bảo đảm có chủ cho cả tài khoản chung lẫn người chơi.

## Phát số dư

Mỗi giây, các tiến trình ví cùng vùng tranh một mốc lấy mẫu theo giờ PostgreSQL. Cửa sổ chặn
lặp 900 ms. Mỗi ảnh tối đa 512 hũ trên cùng sổ. Vượt giới hạn thì báo lỗi, dừng phát ảnh thiếu.
Ảnh chỉ có mã trò, mức, mã hũ, loại tiền, số đã áp dụng, đời chủ, phiên bản và mốc thời gian.
Chưa chia ảnh thành trang. Kiểm số lượng trước khi mở dịch vụ.

Cổng nhận trên `wallet.<vùng>.jackpots.v1`, chỉ phát mã 1002 cho phiên đã đọc danh mục
thành công. Ảnh tự đủ thông tin, không dùng hàng đợi phát lại. Cổng bỏ ảnh cũ, hỏng hoặc
quá cỡ. Ứng dụng chỉ hiện hũ của trò tức thời có trong danh mục đã lọc. Mất kết nối, danh mục
hết hạn hoặc ảnh cũ bốn giây thì ẩn. Ảnh sau tự sửa khi mất một bản tin. Số trên màn hình
không được dùng để tính quyền chi.

## Cập nhật và dừng

Đối chiếu liên kết cũ, ngừng nhận lượt, giải quyết lệnh dở và đối soát trước khi chuyển đổi.
Cập nhật lược đồ ví V8 rồi khởi động ví trước cổng và ứng dụng. Không tự chuyển tiền từ hũ cũ.
Khi có lỗi, giữ V8, dừng nhận mới ở phạm vi lỗi, giữ lịch sử và khớp sổ trước khi mở lại.
Có thể tắt hiển thị độc lập. Không chạy ví cũ có thể ghi sai nguồn sau khi đã dùng hũ riêng.
