# 0080 · Theo dõi danh mục theo trò trong một ứng dụng

**Áp dụng từ 19/12/2026 cho NH-05 và NH-06.** Bổ sung cho [phòng có chủ](0062-hosted-rooms.md) và [tài khoản chung](0074-player-account.md). Mục tiêu là cập nhật sảnh công khai của trò đang xem. Không thay chính sách ví, vai trò trong phòng hay cấp quyền đọc danh mục.

## Phạm vi ứng dụng

Hiện chỉ có một ứng dụng với tài khoản và ví chung. Mã trò chọn một nhóm trong danh mục. Một nhóm bạn chơi cùng nhau có `hosted_room.group_id` riêng, tồn tại qua nhiều ván. Hai khái niệm này độc lập. Không cấp thêm không gian ứng dụng (Zone) cho mỗi trò.

| Tài nguyên | Dùng chung | Giới hạn |
|---|---|---|
| Phiên, tài khoản và ví | Các trò cùng ứng dụng | Tài khoản đã xác thực. Phiên khách chỉ chơi vui. Đổi nhóm không thêm quyền giao dịch |
| Cấu hình, danh mục trò và sự kiện sảnh | Một bộ cấu hình ứng dụng, danh mục lọc theo mã trò | Một nhóm công khai đang xem trên mỗi kết nối. Lọc quyền trước khi chia trang |
| Phòng, lượt, thuộc tính riêng và thoại | Chỉ dùng chung cơ chế quản lý | Mã nhóm, tư cách thành viên, vai và quyền theo giai đoạn. Không phát qua kênh danh mục |
| Luật và phần mở rộng | Gói luật theo phòng, phiên bản và mã băm | Chưa có nhu cầu nạp mã tùy ý ở cấp ứng dụng. Giữ dịch vụ tài khoản, sảnh và thông báo với hợp đồng riêng |

Nếu có ứng dụng thứ hai cần quản trị, quyền hoặc cách lưu dữ liệu độc lập, lập quyết định riêng về khóa phân vùng, xác thực theo ứng dụng, danh tính và ví có được chia sẻ hay không, cấu hình đã ký và định tuyến sự kiện. Cần thử cùng mã phòng và cùng người ở hai ứng dụng, kể cả khi nối lại và đổi chủ. Tên trò hoặc vùng triển khai không bảo đảm ranh giới này.

## Thay đổi và độ tin cậy

- `DIRECTORY_WATCH` thay đăng ký trên kết nối đã xác thực. Chuỗi rỗng hủy đăng ký. Cổng giữ chỉ mục những phiên đang xem từng nhóm, xóa khi ngắt, thay kết nối hoặc đóng. Không cộng vào bộ đệm phát lại lệnh.
- V31 giữ một cờ khi phòng hiện hoặc ẩn, đổi chủ, đổi nhóm, đổi trạng thái ván hoặc đổi số ghế đã ngồi. Ghi cờ trong giao dịch thay đổi, kể cả khi phòng mở rồi đóng giữa hai lần quét. Chỉ xóa cờ trong giao dịch phát thành công. Một đợt quét phát tối đa một tín hiệu trên mỗi trò đã thay đổi. Khán giả, sẵn sàng và dữ liệu riêng không thay đổi danh sách. Chuyển từ công khai sang ẩn phát tín hiệu để xóa phòng cũ, không kèm lý do.
- Máy chủ phòng gửi mã trò qua chủ đề nội bộ `lobby.directory.v1`. Cổng tạo lại khung `DIRECTORY_CHANGED` chỉ có mã trò. Không chứa mã phòng, tên người, số lượt, lịch sử hoặc trạng thái riêng. Hệ thống triển khai có danh sách quyền của NATS cần cho máy chủ phòng phát và cổng nhận chủ đề này.
- Ứng dụng đăng ký trước khi tải, gom thông báo trong 100 mili giây rồi đọc lại ảnh danh sách qua đúng truy vấn có kiểm quyền. Nếu tin đến lúc đang đọc, lên lịch đọc thêm một lần. Tin đến muộn hay đảo thứ tự chỉ yêu cầu đọc lại. Khi mất kết nối, bỏ đăng ký và ảnh cũ. Khi nối lại, đăng ký rồi đọc từ đầu.
- Vẫn đối chiếu mỗi 30 giây khi sảnh hiện, để bù mất tin hoặc thay đổi hạ tầng. Với cổng cũ không hỗ trợ, giữ chu kỳ 6 giây. Phương án này ưu tiên danh sách nhất quán qua nhiều trang. Khi thay đổi liên tục có thể đọc nhiều hơn trước, cần đo riêng trước khi tăng quy mô.

## Phát hành và hoàn tác

Áp dụng V31, cập nhật đồng bộ các nút phòng, kiểm quyền chủ đề, nâng cổng rồi cập nhật ứng dụng. Không dùng chu kỳ 30 giây để dự đoán tình trạng khi chỉ một phần nút phòng được nâng. Muốn quay về cách đọc định kỳ, dùng ứng dụng cũ và giữ nguyên các cột phụ. Khi bật lại sau thời gian ngừng phát, tải đầy đủ danh mục và kiểm sai lệch bằng [bộ thử hai nhóm](../../../../client/packages/net/test-integration/directory.it.ts).
