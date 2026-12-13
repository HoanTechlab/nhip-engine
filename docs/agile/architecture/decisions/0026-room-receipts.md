# ADR-0026. Biên nhận bền và giới hạn trạng thái phòng

Ngày 14/12/2026. Bổ sung 0004, 0005, 0006 và 0021 cho E3.

## Vấn đề

Vé cũ, kết quả chốt và lượt tức thời làm ảnh tăng theo thời gian chơi. Bỏ vé sau khi đã giữ tiền
có thể bỏ mất việc chốt. Bỏ kết quả cũ trước khi lưu nơi khác có thể khiến cùng lệnh quay hai lần.

## Quyết định

Journal vẫn là nguồn sự kiện. Biên nhận là chỉ mục bền cùng cơ sở dữ liệu với journal. Mỗi phòng
giữ tính duy nhất của mã thao tác và mã chuyển tiền như trước. Kiểm đúng người, loại thao tác
và SHA-256 của đầu vào chuẩn hoá trước khi trả kết quả. Trùng mã khác nội dung chỉ trả lỗi.
Lưu cả kết quả lượt tức thời và số tiền đã chốt để không cần chạy lại luật hay gọi lại ví.

Chỉ chuyển vé thuộc ván trước đã bị loại, bị từ chối hoặc đã chốt xong, lượt tức thời có kết quả
và lệnh trạng thái đã ghi. Giữ nguyên ván đang chơi, khoản giữ chưa chốt, công việc đang bù
và ý định chưa giải quyết. Ghi theo lô, khoá dòng chủ phòng theo thế hệ và kiểm vị trí nhật ký
trong giao dịch. Chỉ bỏ khỏi bộ nhớ sau khi nhận xác nhận ghi bền. Lặp lại sau mất phản hồi
phải thấy cùng dữ liệu. Mâu thuẫn phải cô lập phòng. Không xoá sự kiện hay phân vùng journal.

Ảnh sau thu gọn có dấu phiên bản mới. Ảnh cũ vẫn đọc được. Nếu mất tiến trình trước khi lưu ảnh
mới, phát lại ảnh cũ và phần đuôi nhật ký rồi ghi lại đúng các biên nhận đó. Khi ảnh đã thu gọn,
tra chỉ mục ngoài luồng xử lý phòng trước khi coi một mã là mới, gộp lượt đọc và bảo toàn thứ tự
gửi. Không đọc được thì từ chối tạm thời. Kết quả đọc cũ không được vượt qua lần thu gọn mới.

## Nâng cấp và quay lui

Áp dụng V11 trước khi chuyển các chủ phòng. Dùng cùng bản hỗ trợ biên nhận cho mọi chủ có thể
nhận lại phòng. Chủ cũ không đọc được ảnh mới. Không quay lui sang bản cũ sau khi đã thu gọn
nếu chưa khôi phục đầy đủ từ nhật ký. Khi phục hồi cần dùng cùng mốc cho nhật ký, ảnh và biên nhận.
Giữ biên nhận đến khi có quyết định riêng về thời hạn. Không tái tạo dữ liệu mà bản cũ đã loại
khỏi ảnh phòng trạng thái nếu không có nhật ký để kiểm chứng.
