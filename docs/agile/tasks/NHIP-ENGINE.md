# Lộ trình Nhip Engine

Ngày 19/12/2026 · Mốc ban đầu `5abf4bb` · [Năm nhóm kiến trúc](../architecture/overview.md) · [Việc hiện tại](current.md) · [Danh sách gốc](backlog.md)

**Đích gần.** Người vận hành đổi cách gọi hai đồng tiền ở một nơi. Người chơi tìm được phòng của đúng trò và quay lại đúng số dư. Nhà phát triển có thể viết luật khác, dùng lại phiên và phòng. Tất cả phép thử tài chính dùng dữ liệu thử.

Mỗi chu kỳ dài hai tuần theo [quy trình hiện tại](../README.md). Các đợt thể hiện thứ tự phụ thuộc. Chốt khối lượng từng chu kỳ sau khi xem bằng chứng đợt trước. Một đợt có thể cần nhiều chu kỳ. [Điều kiện phát hành 1.0](../architecture/ENGINE-1.0-PLAN.md) và các việc còn mở trong danh sách gốc vẫn áp dụng.

## Đợt 1 · Thương hiệu, hai mã tiền và sảnh nhiều trò

Đã kiểm [NH-01 đến NH-04 trên máy thử](../sprints/NHIP-ENGINE-2026-12-19.md). [Mẫu Nối Từ](../../ENGINE-SDK.md#mẫu-nối-từ-dùng-lại-phòng-có-chủ) cung cấp một phần bằng chứng cho SG-01. Phạm vi 1.0 vẫn theo các điều kiện phát hành bên dưới.

| Việc và người phụ trách | Phụ thuộc và phạm vi | Nghiệm thu và bằng chứng cần thu |
|---|---|---|
| NH-01 · Quản lý sản phẩm và vận hành | [Tên đã chốt](../architecture/decisions/0077-nhip-engine.md). [Kho công khai, triển khai thử và kiểm tra trên Dot](../architecture/decisions/0083-public-repo-dot.md) | Git dùng danh tính riêng ngay cả khi bỏ cấu hình toàn máy. Dựng sạch, mở sảnh thử thấy Nhip Engine. Mật Hội và mã gói cũ còn hoạt động |
| NH-02 · Phân tích nghiệp vụ, máy chủ và ứng dụng | Kế thừa HUB-1, W1, C2. Danh mục hai mã do máy chủ cấp. Tiếng Việt và Anh, ký hiệu, biểu tượng. Giữ mã 1 và 2 | Thay cấu hình một lần, xem ví, lịch sử, hũ, bàn và chuyển ngôn ngữ. Đăng nhập lại và nối lại khi còn khoản giữ. Đối chiếu số dư, phiên bản, giao dịch và chủ. Chặn mã lạ, trùng, thiếu. Hỗ trợ máy chủ và ứng dụng cũ |
| NH-03 · Máy chủ và ứng dụng | Kế thừa K3, S1. Lọc phòng công khai theo trò trước khi phân trang, giữ danh sách chung cho bản cũ | Trộn trên 50 phòng, có phòng riêng và hai nhóm cùng con trỏ. Đếm trang, truy vấn, dung lượng, không mất hoặc trùng phòng, không trả nhầm nhóm. Kiểm nối lại và truy vấn cũ |
| NH-04 · Kiểm thử và vận hành | Đo K7 trước thay đổi và sau NH-02, NH-03 bằng cùng cấu hình | Vòng đo nhiều phòng có hai nút, thử gửi lặp, xác nhận đủ tin, không lệch sổ. Theo dõi tỷ lệ đúng hạn và p99 (mức trễ mà 99% mẫu không vượt). Bỏ kết quả khi có hạ xung. Không suy rộng sang hạ tầng đích |

Không thêm mã tiền thứ ba, không thay kho dữ liệu hay tên kỹ thuật hàng loạt. Trước lần đưa mã lên GitHub phải xem lại lịch sử, thông tin tác giả và nhánh được phép. Giữ nguyên nhánh chính.

## Đợt 2 và 3 · Kết quả kiểm chứng

[Biên bản thử](../sprints/NHIP-ENGINE-SOCIAL-2026-12-19.md) ghi kết quả SG-01 đến SG-07 và NH-05 đến NH-06. Mẫu Nối Từ đã dùng được bộ công cụ, Gián Điệp đọc lại bản lưu luật 5, danh mục cập nhật đúng trò. [Quyết định 0080](../architecture/decisions/0080-directory-watch.md) giữ chung một ứng dụng. [Quyết định 0081](../architecture/decisions/0081-directory-bursts.md) giới hạn lượt đọc khi nhiều phòng thay đổi. Còn các điều kiện kiểm bền, thiết bị và quyền ở giai đoạn kín trước khi mở rộng.

[Vòng kiểm ngày 20/12](../sprints/NHIP-ENGINE-RECOVERY-2026-12-20.md) bổ sung bằng chứng khi mất hẳn tiến trình, kiểm 12 ghế thoại mô phỏng, 16 ván Nối Từ cùng 2.048 lệnh ví, sảnh tự cập nhật khi mất thông báo và đối chứng trên cùng máy. Giữ yêu cầu thiết bị thật và chạy bền trên môi trường đích.

## Phạm vi từng đợt và điều kiện kết thúc

| Đợt và đầu ra | Việc, phụ trách và phụ thuộc | Điều kiện kết thúc |
|---|---|---|
| 2 · Viết trò thứ hai bằng bộ công cụ | Máy chủ, ứng dụng, kiểm thử tiếp tục [SG-01 đến SG-07](SOCIAL-GAME-EXTRACTION.md). Chụp hành vi cũ trước khi tách phần chung. Dùng NH-03 cho danh sách và SG-04 cho cấu hình | Mẫu Nối Từ tối giản, 2 và 4 người, dùng lại phòng, mời, trò chuyện và đồng hồ. Đạt A–G, không sửa lõi theo tên trò, không lộ vai hoặc phiếu kín khi đổi thiết bị. Chỉ mở cơ chế đêm kín sau SG-08 và H |
| 3 · Phân phối sự kiện đúng phạm vi | NH-05, máy chủ và ứng dụng. Sau NH-03, so tải đọc định kỳ với đăng ký theo nhóm. NH-06, phân tích phạm vi ứng dụng trước khi mở rộng cấp không gian | Hai nhóm cùng hoạt động, mất hoặc đảo sự kiện phải tải lại trạng thái đúng, rời nhóm ngừng nhận. So yêu cầu, byte, truy vấn và p99. Nếu cần hai không gian, ghi quyết định mới và kiểm cách ly quyền, tệp cấu hình, tài khoản, ví và sự kiện |
| 4 · Bạn bè, tổ đội và thi đấu | NH-07, sản phẩm và dịch vụ trò chơi. Dùng HUB-2, HUB-3, ghép trận và xếp hạng hiện có. Làm tổ đội trước giải đấu | Mời và thu hồi đúng quyền, đổi phòng vẫn giữ nhóm, hai thiết bị không nhân đôi thành viên. Giải thử xử lý bỏ cuộc, phục hồi và chốt điểm một lần. Kiểm gửi lại sau đổi chủ |
| 5 · Tài sản tùy chọn | NH-08, nghiệp vụ và ví. Sau NH-02, chỉ triển khai theo nhu cầu. Tách kho vật phẩm khỏi số dư, tách thay đổi số loại tiền khỏi đổi nhãn | Chạy được trò không dùng ví. Cấp và tiêu một vật phẩm đúng một lần khi thử lại. Nếu thêm mã 3, kiểm đủ giao thức, ứng dụng, ví và ràng buộc dữ liệu. Khóa giao dịch mới vẫn chốt hoặc hoàn được giao dịch cũ |
| 6 · Vận hành và phát hành | Vận hành và kiểm thử tiếp tục D2, D3, B2, O2, K7. Chuẩn bị từ đợt 1, đợi môi trường đích. Giữ các điều kiện A3, C3, E7, G1–G2, H2 và các kiểu luật còn lại | Quản trị phân quyền, truy vết, diễn tập sao lưu, nâng cấp và quay lui. Chỉ xét phát hành sau khi [L1–L4 và F1–F3](../../ENGINE-QUALIFICATION.md) cùng bản đạt, có bằng chứng ứng dụng và người phụ trách duyệt |

## Cách điều hành

- Trước khi nhận việc, xác định người dùng, tình huống lỗi, hợp đồng, phụ thuộc và cách kiểm. Đưa vào [việc hiện tại](current.md) khi đủ điều kiện. Dùng lại mã SG, K và HUB đã có.
- Mỗi thay đổi cần ca kiểm đúng hành vi và trường hợp biên. Kiểm bản cũ với bản mới. Dừng mở rộng khi có sai quyền, mất lệnh đã xác nhận, ghi trùng, lệch sổ hay không phục hồi được.
- Đo hiệu năng xuyên suốt. Phân biệt chi phí cổng, xếp hàng, ghi bền và phát tin. Theo dõi CPU, bộ nhớ trên 1.000 người, số byte của bộ đệm nối lại, p99 và p99,9. Giữ Java 25. Chỉ thử Rust ở thành phần có số đo chứng minh giới hạn, với cùng đầu vào và tiêu chí đúng.
- Cuối chu kỳ trình diễn bằng dữ liệu thử, so mốc ban đầu, ghi phần chưa đạt và quyết định tiếp tục hoặc quay lui. Chọn một cải tiến có người phụ trách và cách đo cho chu kỳ sau.
