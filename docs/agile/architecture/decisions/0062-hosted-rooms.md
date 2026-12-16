# 0062 · Phòng do người chơi quản lý và vòng đời trận

Chấp nhận ngày 16/12/2026. Phạm vi K2, K3, K3a, K4, K5, K6.

## Bối cảnh

Một nhóm bạn chơi nhiều trận trong cùng phòng, có thể mời người quan sát và đổi chủ. Mất kết nối, rời phòng, hết hạn hoạt động và kết thúc trận là bốn sự kiện khác nhau. Tách quyền quản lý khỏi ghế và tiền để chủ phòng không thể sửa kết quả hoặc đẩy đối thủ ra giữa trận.

## Quyết định

- Cấp phòng từ danh mục đã đăng ký luật. Chỉ bật khi cấp một phòng trống có ghế. Mỗi lần mở nhóm tạo mã nhóm và mốc lịch sử chat mới. Tài khoản là đơn vị của thành viên, ghế, hoạt động và phiếu. Mã thành viên thay đổi sau mỗi lần rời rồi vào lại. Gateway lấy mã này từ dịch vụ phòng đã kiểm quyền. Thiết bị không tự cấp mã.
- Phiên khách tùy chọn dùng dải mã riêng do dịch vụ định danh cấp và ký. Không tạo tài khoản ví. Cổng chỉ cho phép nhóm lệnh phiên, sảnh, phòng quản lý và chat. Dịch vụ phòng chặn phiên khách tại bàn có tiền và phòng xếp hạng. Chế độ và mùa gắn với cấu hình máy chủ, lưu cố định cùng phiên bản luật khi bắt đầu mỗi trận.
- Tất cả thay đổi của một phòng dùng cùng thứ tự khóa trong cơ sở dữ liệu phòng. Khóa bàn có tiền trước, sau đó khóa phòng quản lý và ghế. Chủ phòng là người điều hành nhóm. Chủ ghi dữ liệu của nút chạy luật vẫn do cơ chế cấp quyền của engine quản lý. Lệnh chơi không tiền kiểm phiên thành viên, danh sách chốt, gói luật, mã trận và phiên bản trạng thái. Ghi trạng thái, biên nhận và điểm trong cùng giao dịch.
- Thời gian hoạt động lấy theo đồng hồ cơ sở dữ liệu. Mặc định 300 giây cho mọi vai trò. Vào phòng, thao tác chơi, quản lý hợp lệ, gửi chat phòng hoặc xác nhận còn theo dõi sẽ gia hạn. Đọc dữ liệu, tự kết nối lại và nhịp giữ kết nối không gia hạn. Mỗi nút quét theo chỉ mục, kiểm lại sau khi lấy khóa. Quyền hết tại hạn kể cả khi thông báo chưa đến. Ghi lý do rời và mã thành viên vào hàng đợi bền. Các cổng chỉ gỡ đúng lần tham gia đó.
- Khi chủ rời, bốc ngẫu nhiên một người còn hạn trong cùng giao dịch. Khách quan sát có thể làm chủ và vẫn giữ vai trò quan sát. Nếu không còn ai, để trống chủ. Thu hồi lời mời chưa sử dụng khi đổi chủ. Chỉ gửi tin nhắn đến các lần tham gia hợp lệ khi ghi tin. Giữ riêng tin cũ giữa hai nhóm dùng lại cùng số phòng.
- Chủ được mời ra trước trận hoặc đặt và hủy lịch mời ra sau trận. Lịch theo qua lần chơi lại. Một lần hết hạn giữa trận chỉ thu hồi quyền trong phòng, giữ danh sách chốt và tài sản. Người chơi có thể trở lại trận đang dở. Khi toàn bộ người thi đấu rời trận không tiền, chờ thêm một chu kỳ hoạt động để quay lại. Sau đó ghi `ABANDONED`, giải phóng ghế và không cộng điểm. Đối với bàn tiền, áp dụng hạn ván và đối soát hiện có.
- Dừng và chơi lại cần toàn bộ danh sách thi đấu đồng ý trong tối đa 30 giây và trước khi khóa kết quả. Một người phản đối hoặc hết hạn thì trận tiếp tục. Trận mới có mã mới. Bàn tiền ghi quyết định chênh lệch bằng 0, phí bằng 0 trước khi gọi ví. Phải có xác nhận từ ví rồi mới mở lượt kế hoặc trả tiền. Nếu điều kiện chơi lại mất trong lúc chờ xác nhận, chuyển sang hoàn tiền.
- Lịch sử theo tài khoản và phòng chỉ gồm trận người đó đã chơi. Công bố trạng thái cuối theo bộ luật, xóa trạng thái kín khỏi bản ghi trận khi đóng. Biên nhận riêng được giữ để đối chiếu lệnh gửi lặp. Điểm công khai do `StateRules.Scored` cung cấp cho toàn bộ danh sách khi kết thúc tự nhiên. Bảng theo mùa cộng điểm theo trò và phiên bản luật, có khóa duy nhất cho mỗi người trong mỗi trận.

## Chi phí và giới hạn

Mỗi lần thay đổi đều cần giao dịch trên kho phòng. Đổi lại, hai cổng cùng nhận lệnh của một tài khoản dùng chung nguồn quyền. Phát thay đổi phòng có thể gộp nhiều lần trong một nhịp. Máy khách lấy lại ảnh hiện tại sau khi kết nối lại. Thông báo trực tuyến có thể trễ khi hàng chờ đông. Giới hạn 256 thành viên, 128 lời mời còn hiệu lực và ba trận mỗi trang lịch sử. Cần đo riêng tải ghi của phòng có chủ trước khi công bố sức tải.

Xem [hướng dẫn sử dụng](../../../LOBBY.md) và [kết quả kiểm thử](../../sprints/ENGINE-HOSTED-2026-12-16.md).

Yêu cầu toàn bộ danh sách thi đấu đồng ý ở trận không tiền được sửa ở [0068](0068-vote-active-roster.md).
