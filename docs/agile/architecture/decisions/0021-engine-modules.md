# ADR-0021. Engine nạp luật theo module

## Bối cảnh

[ADR-0020](0020-round-and-instant-games.md) kiểm chứng hai dạng phòng có ví. Khi triển khai thêm luật,
việc chọn game theo mã phòng trong dịch vụ và giả định cố định về số phần tử kết quả buộc sửa lại lõi.
Mục tiêu hiện tại là phát hành thư viện dùng chung. Các luật cụ thể chỉ phục vụ kiểm thử.

## Quyết định

- Thay phần ràng buộc với luật cụ thể của ADR-0020. Giữ cách ghi ý định, rào quyền ghi, xử lý tiền và
  phục hồi. Chuyển luật mẫu sang `server/examples/test-games`, chỉ nạp khi chạy test hoặc lab. Dịch vụ
  nạp `GameModule` qua `ServiceLoader`. API Java nằm trong `bzn-archetypes` và chỉ dùng JDK.
- Giữ kết quả ván dưới dạng số nguyên do module diễn giải. Lượt tức thời lưu danh sách số nguyên.
  Dữ liệu loại cũ vẫn dùng bản ghi V1 và ảnh chụp đến V3. Kết quả khác định dạng cũ dùng bản ghi V2
  và ảnh chụp V4. Các thông điệp giao thức cũ giữ nguyên số trường cho client đã triển khai.
- Thêm `StateRules` cho phòng không có ví. Xử lý tuần tự, kiểm phiên bản mong đợi và chốt trạng thái
  riêng, phần công khai cùng biên nhận trong một bản ghi loại 15. Sau khi ghi thành công mới gửi dữ liệu.
  Khi nhận lại phòng, đọc kết quả đã lưu, không thực thi lại luật. Phiên bản trạng thái là số thứ tự
  lần đổi trạng thái gần nhất. Bản ghi chuyển chủ không làm thay đổi phiên bản này.
- Migration V8 thêm `room_module`. Một phòng gắn với định danh module, phiên bản luật, loại phòng,
  mã ví và thời gian nhận cược thực tế. Đăng ký thêm trong một giao dịch, từ chối ghi đè.
  Mỗi tiến trình kiểm tra toàn bộ danh sách trước khi xin quyền xử lý. `owner_epoch` vẫn rào tại nơi ghi.
  Cấu hình cũ bằng `BZN_ROOM_IDS` được đọc khi chưa đặt `BZN_ROOM_BINDINGS`.

## Hệ quả và cách kiểm

Module chạy trong cùng JVM, cần kiểm soát nguồn JAR. Bảng cấu hình kiểm phiên bản khai báo,
không xác minh hai JAR cùng phiên bản có cùng nội dung. Triển khai cùng bản dựng cho mọi tiến trình.
Bản cũ không đọc được phòng trạng thái hoặc kết quả có độ dài mới. Chỉ quay lại phiên bản đọc được
toàn bộ dữ liệu đã ghi. Biên nhận riêng của phòng trạng thái có cửa sổ giới hạn, không thay cơ chế
chống trùng của ví.

Thực hiện [kiểm thử bản cài, bàn giao và hồi quy](../../sprints/ENGINE-MODULES.md).
Cách viết và nạp module có trong [hướng dẫn tích hợp](../../../ENGINE-MODULES.md).
