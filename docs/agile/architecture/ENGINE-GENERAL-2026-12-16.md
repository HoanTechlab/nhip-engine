# Kế hoạch engine game dùng chung

16/12/2026 · Đã duyệt hướng triển khai · Kế thừa [kế hoạch 1.0](ENGINE-1.0-PLAN.md) và [tiêu chí lõi](ENGINE-CORE-2026-12-15.md).

Đề xuất tiếp theo ngày 19/12/2026 về [khung game nhóm theo lượt và giai đoạn](SOCIAL-GAME-ENGINE.md) và [các bước tách khỏi Gián Điệp](../tasks/SOCIAL-GAME-EXTRACTION.md).

**Mục tiêu đầu tiên** là nhóm bạn vào bằng biệt danh, tạo phòng, gửi mã hoặc liên kết, chơi nhiều trận, kết nối lại và xem lịch sử mà không cần giao dịch. Một phòng tồn tại qua nhiều trận. Mỗi trận có mã, danh sách người chơi và phiên bản luật riêng.

**Cập nhật 19/12 theo [quyết định 0074](decisions/0074-player-account.md).** Ví thuộc người chơi trên toàn nền tảng. Người đã đăng nhập dùng một mã tài khoản khi đổi trò, phòng và chế độ. Chế độ xác định điều kiện tham gia và những giao dịch được phép phát sinh. Việc chọn chế độ không thể mở thêm, tắt hay đặt lại ví.

## 1. Phân loại theo hai trục

| Chế độ sản phẩm | Dịch vụ cần dùng |
|---|---|
| Chơi vui cùng bạn bè | Phiên khách hoặc tài khoản, phòng tùy chỉnh, điểm trong trận, chơi tiếp. Ván chơi không giữ hay trừ tiền |
| Thi đấu xếp hạng | Tài khoản, ghép đối thủ, luật thống nhất, điểm hạng, mùa giải và xử lý bỏ cuộc. Thay đổi điểm hạng không đổi số dư |
| Chơi có tiền | Xác thực, xác nhận mức tham gia và phí, giữ tiền, quyết toán, hoàn và đối soát |

Một trò có thể hỗ trợ nhiều chế độ. Cố định chế độ khi bắt đầu trận. Tham khảo [phòng bạn bè](https://dautri.com/noi-tu), [xếp hạng](https://dautri.com/caro) và [vai trò ẩn](https://dautri.com/ma-soi) trên Đấu Trí.

| Cách chơi | Trạng thái và lịch sử riêng |
|---|---|
| Theo lượt | Nước đi, thứ tự, đồng hồ, lý do kết thúc |
| Đồng thời, như đố vui | Câu hỏi, hạn trả lời, thời điểm trả lời, điểm từng câu |
| Theo đội hoặc vai trò ẩn | Phe, giai đoạn, hành động và phiếu. Lọc theo quyền cả khi xem lại |
| Thời gian thực | Trạng thái định kỳ, mốc đồng bộ và sự kiện chính |
| Lượt tức thời, nhiều bước hoặc theo kỳ | Mã lượt, bước đang dở, hạn chốt và kết quả |

## 2. Thứ tự phát triển

1. **Tài khoản và phiên.** Hồ sơ, biệt danh, thiết bị, hiện diện, khóa tài khoản. Mở hai thiết bị vẫn chỉ có một ghế và một phiếu. Phân biệt mất mạng với bỏ cuộc.
2. **Sảnh và phòng.** Tạo, tìm và ghép phòng công khai hoặc riêng. Mời theo tài khoản, mã hoặc liên kết có hạn và thu hồi được. Chuyển chủ, quản lý ghế, chat sảnh, phòng và đội. Khách quan sát chỉ thấy phần công khai, không chiếm ghế chơi.
3. **Trận đấu.** Sẵn sàng, chốt danh sách, chơi, kết thúc hoặc hủy. Máy chủ kiểm lệnh, lượt và thời hạn. Khôi phục đúng trạng thái khi đổi thiết bị hoặc máy chủ. Lệnh gửi lại chỉ có hiệu lực một lần.
4. **Lịch sử và quản trị.** Tra theo người, trò, phòng, trận. Mỗi trò chọn tóm tắt, diễn biến hoặc phát lại, quyền xem và thời hạn lưu. Giữ dấu vết ván hủy và thao tác quản trị để xử lý tranh chấp.
5. **Xếp hạng và giao dịch theo chế độ.** Hủy hợp lệ không tính thắng thua, điểm hạng hay phí. Chặn thanh toán trùng và sửa kết quả đã chốt.
6. **Tích hợp và vận hành.** Chuẩn hóa giao diện viết luật và thư viện máy khách. Giám sát, chống gian lận, cô lập phòng lỗi. Dùng luật giả để chứng minh có thể thay trò mà không sửa lõi. Chưa thêm game.

## 3. Quy tắc phòng

- Mọi thành viên, kể cả chủ và người quan sát, rời phòng khi hết thời hạn hoạt động. Mặc định 5 phút, cấu hình riêng từng phòng. Chủ rời vì bất kỳ lý do nào thì bốc ngẫu nhiên một người còn hạn làm chủ mới. Hết người thì để trống chủ. Xem [quyết định về vòng đời phòng](decisions/0062-hosted-rooms.md).
- Trước trận chủ có thể mời thành viên ra. Trong trận chỉ được đặt hoặc hủy lịch mời ra cuối trận. Kiểm cả trường hợp lệnh bắt đầu và mời ra đến cùng lúc.
- Phòng bạn bè mặc định cần toàn bộ người chơi đồng ý trong 30 giây để dừng hoặc chơi lại. Chủ chỉ có phiếu nếu tham gia. Hết hạn hoặc bị phản đối thì trận tiếp tục. Phiếu quản lý trận tách khỏi biểu quyết theo luật trò chơi.
- Dừng thì hủy kết quả và thực hiện lịch mời ra. Chơi lại dùng mã mới, vô hiệu lệnh và phiếu cũ, giữ lịch mời ra đến khi kết thúc hẳn. Công bố trước điều kiện hủy cho chế độ xếp hạng và có tiền.

**Mỗi đợt đều chạy vòng kiểm thử và tối ưu.** Đo thời gian từ lời mời đến vào trận, thời gian kết nối lại, lệnh mất, bị từ chối, trả muộn và độ trễ của 99% yêu cầu. Đo lại [128 phòng, 1.024 người](../sprints/ENGINE-MULTIROOM-2026-12-16.md) rồi tăng riêng số phòng, người và nhịp lệnh. Mốc cũ có hạ xung, chưa thể cam kết sức tải.
