# Đề xuất lõi dùng chung cho nhiều trò chơi

Ngày 16/12/2026 · Chờ duyệt · Kế thừa [kế hoạch 1.0](ENGINE-1.0-PLAN.md) và [các tiêu chí lõi](ENGINE-CORE-2026-12-15.md).

**Tiêu chí kiến trúc.** Nhóm làm trò mới chỉ viết luật, trạng thái và giao diện riêng. Một phòng đố vui nhiều người chạy được khi tắt ví. Một bàn có tiền dùng cùng cơ chế phòng và gắn thêm ví. Thay trò hoặc thay số người chơi không cần sửa lõi. Chỉ dùng luật giả để kiểm thử đợt này.

| Đợt | Phần dùng chung | Bằng chứng hoàn thành |
|---|---|---|
| 1 | Giao diện tích hợp luật, đồng hồ, lưu trạng thái, sự kiện, khôi phục và thư viện máy khách | Nạp hai bộ luật giả từ ngoài lõi. Kiểm độc lập theo lượt và nhiều người trả lời đồng thời. |
| 2 | Sảnh, tạo và tìm phòng, công khai hoặc riêng tư, chủ phòng, ghế, khách quan sát, chat, mất kết nối và chuyển chủ | Mời theo tài khoản hoặc liên kết có hạn, thu hồi được. Khách chỉ thấy dữ liệu công khai, không chiếm ghế chơi. Tách quyền chủ phòng khỏi quyền máy chủ xử lý phòng. |
| 3 | Chờ, sẵn sàng, bắt đầu, đang chơi, chốt, kết thúc. Mời ra ngay trước trận hoặc đặt và hủy lịch mời ra cuối trận | Chốt danh sách người chơi lúc bắt đầu. Kiểm tranh chấp với thao tác mời ra, cả khi đổi máy chủ. Lịch tồn tại qua lần kết nối lại. |
| 4 | Biểu quyết dừng hoặc chơi lại, tách kết quả và điểm theo mã trận | Phiếu chỉ thuộc một trận và một tài khoản đang chơi. Hủy thành công thì bỏ kết quả cũ. Chơi lại cấp mã mới, chặn lệnh và phiếu cũ. |
| 5 | Ví tùy chọn, giữ tiền, hoàn, quyết toán và đối soát | Phòng chơi vui không gọi ví. Phòng có tiền không thu phí ván hủy, không trừ hai lần. Chặn đảo kết quả đã chốt. |
| 6 | Đo tải hỗn hợp và phục hồi | Đo lại 128 phòng với 1.024 người, sau đó tăng riêng số phòng, số người và nhịp lệnh. Thử cả một phòng đông, chat đồng thời, mất kết nối và đổi nút. |

**Mặc định đề xuất để duyệt.** Mỗi người đang chơi có một phiếu. Chủ phòng chỉ có phiếu nếu tham gia. Cần toàn bộ người chơi đồng ý trong 30 giây. Có phiếu phản đối hoặc hết hạn thì giữ nguyên trận. Khách quan sát không bỏ phiếu. Khi chơi lại, giữ nhóm người chơi và lịch mời ra đến khi dừng hoặc kết thúc hẳn. Chủ phòng không thể tự hủy kết quả.

**Vòng lặp ở từng đợt.** Viết điều kiện đạt, thử trường hợp đúng và sai, đo mốc đầu, chỉnh một yếu tố rồi đo lại. Ghi cả lệnh bị từ chối, chưa gửi, trả muộn và độ trễ của 99% yêu cầu. Dừng tăng tải khi sai dữ liệu hoặc máy hạ xung. [Mốc thử hiện tại](../sprints/ENGINE-MULTIROOM-2026-12-16.md) chỉ là tham chiếu cho lượt đo tiếp theo.
