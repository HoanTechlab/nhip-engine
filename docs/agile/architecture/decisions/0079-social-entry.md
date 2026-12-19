# 0079 · Vào phòng chơi vui và nhận ghế cùng một lần ghi

**Áp dụng từ 19/12/2026.** Cụ thể hóa SG-02 đến SG-06 của [đề xuất 0073](0073-social-game-engine.md). Giữ hợp đồng [phòng có chủ](0062-hosted-rooms.md) và [hạn bắt đầu](0072-host-start-clock.md). Chưa mở chế độ đêm hoặc chuyển trò giữa ván.

## Lựa chọn

Thử lần lượt các mã phòng làm số lượt đi qua cổng phụ thuộc số phòng bận. Nhận vé và lấy ghế bằng hai giao dịch còn cho phép mất vé dù người khác đã giành ghế cuối. Dùng lệnh mới `ROOM_OPERATION_OPEN` để máy chủ cũ từ chối rõ ràng. Người dùng cũ tiếp tục dùng các lệnh tách rời.

- Ứng dụng gửi một UUIDv7 theo giờ máy chủ, mã trò, phiên bản luật, phạm vi mã và biệt danh. Mã phòng 0 nghĩa là tạo nhóm. Mã cụ thể là vào nhóm có sẵn. Máy chủ kiểm tra danh mục, phiên bản và liên kết tới gói luật đã kiểm lúc khởi động. Phạm vi khách gửi chỉ thu hẹp tập phòng. Chỉ hỗ trợ luật có số người tối thiểu do chủ bắt đầu, không mùa giải và không bàn dùng ví.
- Khóa theo tài khoản và mã yêu cầu trong giao dịch PostgreSQL. Khi cấp nhóm mới, bỏ qua các phòng đang bị khóa. Khi vào bằng mã cụ thể, chờ khóa của phòng đó. Dùng lại thủ tục quản lý thành viên để kiểm vé, quyền và ghế. Không tự ngồi cho khán giả hoặc khi ván đang chạy. Lỗi trước khi ghi xong hoàn tác cả vé, ghế, nhóm và biên nhận.
- V30 lưu dấu SHA-256 của yêu cầu, người gửi, phòng, nhóm và tư cách thành viên. Không lưu khóa mời dạng rõ. Cùng mã nhưng đổi nội dung bị từ chối. Gửi lại chỉ đọc trạng thái hiện tại nếu tư cách còn hiệu lực trong đúng nhóm. Giới hạn lệnh trong một giờ qua, cho phép đồng hồ nhanh tối đa một phút. Dọn theo lô sau hai giờ. Mã cũ đã hết hiệu lực trước khi dọn.
- Sau biên nhận, ứng dụng đăng ký phòng, đọc lại và so mã thành viên. Nếu mất phản hồi, gửi lại cùng lệnh. Gián Điệp lưu mã yêu cầu và tham số nhận diện trong phiên của thẻ, loại trừ khóa. Không tự chuyển sang tạo phòng bằng lệnh cũ khi kết quả còn chưa rõ.
- Giao diện chung trong `@bzn/social-room` nhận số người tối thiểu và hạn bắt đầu qua `RoomView.profile`. Thư viện hàm lượt được biên dịch trong gói luật dùng nó để mã băm bao phủ cả hai. Thay gói phải nâng phiên bản theo [quy trình nâng luật](../../../ENGINE-MODULES.md#nâng-luật-trong-bảo-trì).

## Đưa vào và quay lui

Áp dụng V30 và nâng tất cả nút phục vụ phòng trước ứng dụng mới. Thử trên nhóm phòng trống đúng phiên bản. Khi cần dừng mở mới, giữ máy chủ tương thích cho các ý định đang chờ và đưa giao diện cũ về các lệnh cũ cho lượt mới. Giữ V30 và lịch sử đã ghi. Không hạ luật của phòng đang có ván. Kiểm lại bằng [bộ đối chứng](../../../../client/packages/spy/engine/reference.test.ts) và [phép thử tranh ghế](../../../../client/packages/spy/engine/entry.test.ts).
