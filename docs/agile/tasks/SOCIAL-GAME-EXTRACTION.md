# Kế hoạch tách khung game nhóm

**Đề xuất ngày 19/12/2026.** Đầu vào là Gián Điệp luật 5. [Phân tích kiến trúc](../architecture/SOCIAL-GAME-ENGINE.md) · [Quyết định 0073](../architecture/decisions/0073-social-game-engine.md).

**Cập nhật sau đợt 2 và 3.** [Biên bản và phép thử](../sprints/NHIP-ENGINE-SOCIAL-2026-12-19.md) ghi phần đã chạy của SG-01 đến SG-07. [Quyết định 0079](../architecture/decisions/0079-social-entry.md) áp dụng cấp phòng và ghế trong một giao dịch. Có [mẫu Nối Từ](../../ENGINE-SDK.md#mẫu-nối-từ-dùng-lại-phòng-có-chủ) trong bộ công cụ. Còn điều kiện mở rộng của SG-07 và phần quyền kín SG-08. SG-09 tùy nhu cầu.

## Mục tiêu giao hàng

1. **Có thể thêm trò đơn giản.** Người làm game mới chỉ bổ sung gói luật, dữ liệu, cấu hình công bố và phần giao diện trong ván. Không chép phòng, chat, thoại hoặc sửa mã của Gián Điệp.
2. **Giữ nguyên trải nghiệm cũ.** Gián Điệp vẫn chơi được bằng liên kết cũ, trên điện thoại, có khán giả, đổi chủ sau 45 giây và tự chốt phiếu theo hạn.
3. **Có đường phát triển trò vai ẩn.** Chứng minh không lộ hành động kín qua dữ liệu mà người ngoài vai nhận được. Điều này được kiểm riêng sau khi khung cho trò theo lượt đã sẵn sàng.
4. **Bảo toàn nhánh có tiền.** Không đổi điều kiện xác thực, bàn ký quỹ, chốt, hoàn hoặc theo dõi sổ ví.

## Các đợt thực hiện

| Mã | Ưu tiên và phụ thuộc | Kết quả phải giao | Tiêu chí hoàn tất |
|---|---|---|---|
| SG-01 | Đầu tiên | Chụp hành vi chuẩn của Gián Điệp v5 bằng dữ liệu thử cố định. Ghi đường đo từ tạo nhóm đến vào ván. Tạo tình huống trò theo lượt không vai và đêm kín ở bộ thử | Có cùng đầu vào cho bản cũ và mới. So được các góc nhìn, thời hạn tương đối, kết quả và tải. Không bổ sung game vào danh mục người dùng |
| SG-02 | Sau 01 | Tách `@bzn/social-room` trên giao thức hiện có. Chuyển danh sách phòng, lời mời, chọn ghế, chủ, xác nhận, đồng hồ và quản lý ra trước. Giữ bộ nối v5 | Luồng phòng chạy trên hai bộ nối giả lập khác nhau. Không nhập kiểu dữ liệu của Gián Điệp trong khung. Một lần vào tạo một bộ đăng ký, rời dọn hết |
| SG-03 | Sau 02 | Đưa chat, thoại, nhắc riêng, thanh giai đoạn, bố cục hẹp và thao tác quản lý vào khung. Trò gửi hành động có kiểu và giao diện bàn | Không tìm nút của trò từ mã chat. Không tự bật lại mic. Hành động từ chat và bàn gửi cùng lệnh. Kiểm thử bàn phím và màn hình 360, 390 điểm ảnh |
| SG-04 | Sau 01, làm độc lập với 02–03 | Định nghĩa cấu hình theo trò và chế độ, nguồn danh mục, cơ chế kiểm mã phụ thuộc. Trả thông số cho máy khách. Bản đầu giữ cấu hình cố định | Chỉ cấu hình hợp lệ được cấp phòng. Bất đồng thư viện hay từ điển bị phát hiện trước khi nhận người. Không đổi trò hoặc chế độ giữa ván |
| SG-05 | Sau 02 và 04 | Cấp phòng theo trò trên máy chủ, chọn ghế nguyên tử cùng thao tác vào chơi, kiểm tra được khi thử lại. Chuyển dần người dùng mới qua luồng này | Không thử tuần tự dải mã. Nhiều yêu cầu đồng thời không cấp trùng một phòng, ghế hoặc tạo nhóm thừa. Vẫn tiếp tục được khi mất phản hồi trước khi đăng ký nhận tin |
| SG-06 | Sau 01 và 04 | Tách hàm thuần xếp lượt, chọn không lặp, đủ xác nhận, kiểm phiếu từ Gián Điệp. Giữ `SpyRules` quyết định chuyển bước và thắng thua | Cùng bộ thử ở 01 cho kết quả tương đương. Không đổi phiên bản dữ liệu công khai chỉ vì đổi chỗ mã. Nếu đổi gói luật, nâng phiên bản và kiểm dữ liệu cũ theo quy trình |
| SG-07 | Sau 03, 05, 06 | Ghép tình huống Nối Từ tối giản vào khung. Chạy lại phòng nhiều người, lỗi mạng, tải hỗn hợp và kiểm tra nhánh tiền | **Đủ điều kiện bắt đầu game theo lượt thứ hai** khi không sửa lõi, khung hay trò cũ để thêm trường hợp này, và các kiểm tra A–G đạt |
| SG-08 | Thiết kế từ 01, triển khai sau 07 | Chính sách quyền theo giai đoạn ở máy chủ, lựa chọn kín, phục hồi, lọc theo người và kiểm tra giao tiếp. Dùng đêm Ma Sói giả lập | **Đủ điều kiện phát triển Ma Sói** khi A–H đạt. Mặc định tắt mọi kênh bí mật chưa chứng minh được quyền. Không coi mở thoại phe riêng là điều kiện để dùng thao tác đêm |
| SG-09 | Tùy nhu cầu sau 08 | Chat phe động, thoại do máy chủ kiểm soát, cấu hình chủ phòng có thể sửa hoặc chuyển cả nhóm sang game khác | Mỗi chức năng có trường hợp sử dụng riêng, chính sách thu hồi, phép thử lỗi và ngân sách tải trước khi bật |

**Bằng chứng ngày 20/12.** Đã [thử dừng hẳn tiến trình sát hạn](../sprints/NHIP-ENGINE-RECOVERY-2026-12-20.md) ở bốn trường hợp, chạy đủ 12 ghế thoại giả lập và đối chiếu 16 ván Nối Từ cùng 2.048 lệnh ví trong 256 giây. Trước khi đóng SG-07 cần đo thoại trên thiết bị thật và chạy bền nhiều giờ trên máy thử tách biệt. Hành vi v5 đã được đóng dấu trước khi tách. Không thay dấu đối chứng để làm cho luật mới vượt kiểm.

## Bộ kiểm tra nghiệm thu

| Nhóm | Tình huống và kết quả cần thấy |
|---|---|
| A · Cấp và vào phòng | Hai người giành ghế cuối, hai lần gửi cùng ý định tạo, mất mạng ngay sau ghi, dùng lại vé, đổi chủ rồi dùng vé cũ, mã phòng tái sử dụng, chuyển cổng. Chỉ một người có ghế cuối, đúng một nhóm trên một yêu cầu, không trùng thành viên, không đọc dữ liệu nhóm cũ |
| B · Chờ và quản lý | Gián Điệp từ 2 lên 3, hủy sẵn sàng, thêm người chưa sẵn sàng, thêm người xem, đến hạn 45 giây đúng lúc chủ bấm, chủ rời khi có khán giả, mất kết nối ngắn, hết hạn vắng mặt. Chỉ một kết quả thắng tranh chấp. Không dùng chung quy tắc chọn chủ khi rời và khi hết hạn bắt đầu |
| C · Trong ván | Mô tả, thảo luận, bầu sớm khi đủ xác nhận, sửa và rút trước hạn, hòa, bầu phụ, đoán riêng khi bị loại. Chạy biên 3, 5, 6, 7, 9, 10, 12 người. Phiếu quản trị dừng và chơi lại vẫn theo danh sách hợp lệ, không mời ra tức thì trong ván |
| D · Nối lại và quyền | Người chơi, người xem, người đã loại, người rời rồi trở lại, hai thẻ cùng tài khoản. Trùng mã hành động, phiên cũ, nhắc trùng, gỡ quyền mic, tin nhắn đến sau khi rời. Không có thêm vai, phiếu, lời nhắc hoặc audio ngoài quyền |
| E · Dữ liệu và phục hồi | Tắt tiến trình trước và sau khi ghi lượt, đổi nút ngay sát hạn, đọc bản lưu cũ, hủy hoặc chơi lại, vô hiệu gói sai. Không rút lại vai, không tính hai lần, không nhận lệnh của ván cũ. Chỉ hiện phần công khai của khung phát lại đúng thời điểm |
| F · Nối Từ tối giản | Hai và bốn người, không vai và không phiếu. Từ đúng chuyển lượt, từ sai giữ hạn, lặp từ, sai dấu, hết giờ, mất kết nối, đổi phiên bản từ điển giữa hai ván. Cùng một ván luôn xử lý bằng một phiên bản từ điển |
| G · Kiểm tra ví chung | Theo [0074](../architecture/decisions/0074-player-account.md), cùng tài khoản đổi trò và phòng vẫn dùng một ví. Ván chơi vui không phát sinh giữ tiền hoặc bút toán. Khách không thể đổi sang bàn có tiền. So số dư và sổ trước, sau bộ thử tài chính hiện có. Chạy lại đồng thời hai nhóm trên cụm thử |
| H · Ma Sói tối giản | Hai ván cùng ảnh công khai nhưng số lệnh đêm khác nhau. So thông điệp, thông báo, phiên bản, người có lượt, hạn vắng, khung phát lại, lịch sử chat và danh sách thoại tới người không có quyền. Thử cả chủ là Dân, người xem, người đã loại, hai thiết bị sửa mục tiêu cùng lúc và chủ ghi chết sát bình minh. Chỉ các kết quả được luật cho phép mới khác nhau |

## Sức tải và điều kiện phát hành

- Chạy đối chứng trên máy thử tách biệt, cố định cấu hình phần cứng, gói luật, bộ tạo tải, số cổng, số nút và cách khởi động. Tăng riêng số phòng, số người ngồi, người xem và nhịp gửi. Đối chiếu [128 phòng × 8 người](../sprints/ENGINE-MULTIROOM-2026-12-16.md) như một mốc thử. Bài thoại tách riêng trường hợp 12 ghế cùng tham gia. Dừng tăng khi máy phải hạ xung hoặc bộ tạo tải không duy trì được lịch phát.
- Ghi số lệnh định phát, thực phát, nhận, từ chối theo nguyên nhân, chốt thành công và còn chờ cuối bài. Tách từ chối do sai quyền khỏi từ chối do quá tải. Đo cả thời gian từ lịch dự kiến tới lúc thiết bị nhận được, thời gian chốt trễ so với hạn, lưu lượng mỗi phòng và thời gian nối lại. Không chỉ đếm lệnh đã nhận.
- **Ngưỡng bắt buộc** là không sai quyền, không nhân đôi, không mất thay đổi đã ghi, không lệch kết quả hay sổ ví. **Ngưỡng hiệu năng đề xuất ban đầu** là thời gian mà 99% thao tác hoàn tất và số lượt truy cập kho trên một thao tác không tăng quá 10% so với trung vị ba lần đo chuẩn cùng điều kiện. Phải kiểm cả tỷ lệ từ chối và số lệnh quá hạn. Đây là giới hạn hồi quy để thẩm định, chưa phải cam kết thương mại. Nếu nhiễu vượt ngưỡng thì đo lại trước khi kết luận.
- Chạy bộ kiểm tra mã chuẩn của kho, các ca tích hợp thực và trình duyệt. Với thay đổi dữ liệu, diễn tập trên bản sao. Kiểm thiết bị thật khi thay đổi âm thanh. Chạy bền nhiều giờ trước khi tăng quy mô, ghi độ tăng bộ nhớ, hàng chờ, số phòng không dọn và thời gian giải phóng sau tải.

## Chuyển đổi và hoàn tác

1. Giữ bộ nối v5. Đưa khung mới vào phòng thử, so cùng dữ liệu trước khi chuyển mặc định. Nếu có lỗi giao diện, quay về bộ nối cũ tương thích với luật hiện hành.
2. Mở rộng giao thức và dữ liệu theo hướng đọc được bản cũ trước khi bật tính năng mới. Tách thay đổi cấp phòng khỏi thay đổi luật. Thử lại yêu cầu đang dở theo cùng mã, không thử tạo lần hai qua một đường khác.
3. Khi gói luật thay đổi, dùng nhóm phòng trống tách biệt, kiểm phiên bản và mã băm theo [quy trình nâng luật](../../ENGINE-MODULES.md#nâng-luật-trong-bảo-trì). Không chạy hai bộ luật ghi vào cùng một phòng. Chuyển từng nhóm sau khi kiểm quyền, lịch sử, lượt và chỉ số tải.
4. Khi lỗi, ngừng cấp nhóm mới cho phiên bản lỗi. Ván đang chạy tiếp tục trên đúng bộ luật đã chốt nếu còn an toàn. Nếu phát hiện lộ thông tin, đóng ngay kênh liên quan và cách ly phòng. Chỉ mở lại sau khi xác minh. Dùng gói sửa có phiên bản cao hơn đọc được dữ liệu đã ghi hoặc phục hồi theo phương án đã diễn tập, tránh hạ phiên bản mù.
5. Ghi kết quả theo từng nhóm A–H, kèm phiên bản, cấu hình thử, sai lệch còn lại và quyết định mở rộng hay giữ nguyên. Chỉ chuyển trạng thái mục đã có bằng chứng.
