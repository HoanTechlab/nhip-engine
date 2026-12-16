# 0068 · Biểu quyết dừng trận theo người còn thi đấu

Chấp nhận ngày 17/12/2026. Sửa một phần [0062](0062-hosted-rooms.md): yêu cầu toàn bộ danh sách thi đấu đồng ý. Thay đổi nằm ở migration V26, không đổi giao thức.

## Bối cảnh

Theo 0062, dừng hoặc chơi lại cần toàn bộ danh sách đã chốt đồng ý. Người rời phòng giữa trận vẫn nằm trong danh sách nhưng không thể bỏ phiếu, vì gateway chỉ nhận lệnh của thành viên còn hiệu lực. Nếu những người còn lại vẫn ở trong phòng, trận không bị coi là bỏ dở. Khi đó luật chơi không có đồng hồ lượt sẽ chờ người đã rời mãi, còn phiếu dừng không bao giờ đủ.

## Quyết định

- Trận không tiền: người có phiếu là những người trong danh sách chốt hiện còn vai trò `PLAYER` và còn hạn hoạt động. Người đã rời không giữ phiếu. Nếu họ vào lại trận đang dở thì lấy lại quyền bỏ phiếu.
- Phiếu được chốt ngay khi mọi người có phiếu đã đồng ý. Nếu chỉ còn một người thi đấu, đề xuất của người đó có hiệu lực ngay.
- Khi người cuối cùng chưa đồng ý rời trận, phiếu đang mở được chốt trong cùng giao dịch rời phòng, không phải chờ hết hạn rồi bỏ phiếu lại. Người hết hạn hoạt động mất phiếu giống người chủ động rời, vì ứng dụng bị tắt hay mất mạng hẳn cũng chỉ kết thúc bằng hết hạn. Phiếu đã quá hạn không được chốt.
- Chơi lại vẫn cần toàn bộ danh sách còn hiệu lực, vì trận mới dùng đúng danh sách đó. Khi thiếu người, đề xuất chơi lại trả `PHASE_CLOSED`. Muốn kết thúc thì dừng trận.
- Bàn tiền giữ yêu cầu cả hai người đồng ý. Hạn ván và đối soát hiện có đã kết thúc lượt chơi khi một bên rời, nên không đổi đường đi của tiền.
- Phần chốt phiếu tách thành `bzn_hosted_settle_vote`, dùng chung cho lệnh bỏ phiếu và lệnh rời phòng. `bzn_hosted_remove` cũ được giữ dưới tên `bzn_hosted_remove_v23` và được hàm mới gọi lại.

## Đánh đổi

- Người còn lại có thể dừng trận khi đối thủ đã rời. Trận dừng không cộng điểm và không tính xếp hạng, nên người rời không được lợi. Người ở lại tự chọn bỏ kết quả thay vì chờ đồng hồ lượt xử thua.
- Người mất kết nối ngắn vẫn còn vai trò `PLAYER` đến hết hạn hoạt động (mặc định 300 giây), nên vẫn giữ phiếu trong thời gian đó. Họ chỉ mất phiếu khi chủ động rời hoặc hết hạn.
- Khách cũ hiển thị mẫu số theo cả danh sách. Màn Gián Điệp đã đổi sang đếm người còn trong phòng. Ứng dụng khác nên đếm thành viên `PLAYER` có trong danh sách trận.
