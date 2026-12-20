# Hoàn thiện sảnh, phòng, người chơi, ví và sức tải

Ngày lập 15/12/2026. Mốc so sánh `1715681` của `integration/p0.2`. Yêu cầu bổ sung ngày 15/12 gồm quản lý trò chuyện tại sảnh và từng phòng. Kế hoạch này đặt lại thứ tự của [bản 1.0](ENGINE-1.0-PLAN.md) theo yêu cầu chủ dự án. Giữ các ngưỡng ở mục 6 và 7, quyết định kiến trúc 0022 và nguyên tắc ghi tiền của 0004–0009. Chỉ dùng dữ liệu thử. Hoãn mở rộng danh mục trò đến khi các luồng quản lý dưới đây dùng được.

## Đích bàn giao

Người viết trò dùng thư viện để tìm chỗ, ngồi, vào lại từ máy khác và kết thúc ván. Nhân viên vận hành biết phòng nào còn nhận người, có thể cho phòng ngừng nhận và tra được diễn biến tiền. Một sự cố ở bàn khác không được làm mất quyền lợi đã xác nhận. Dùng cùng mã thao tác khi thử lại. Số người hiện diện chỉ để hiển thị.

## Đợt làm việc và điều kiện nghiệm thu

| Thứ tự | Đầu ra và phụ trách | Phép kiểm bắt buộc | Phụ thuộc |
| --- | --- | --- | --- |
| K1 | Kỹ sư hiệu năng và ví. Sửa chấm tải, lấy mẫu theo cửa sổ và đối soát theo từng phần | Báo cáo có một lượt bỏ hoặc lỡ lịch phải trượt. Chạy được lịch 73.440.000 lượt với bộ nhớ có giới hạn. Hai giờ có 24 cửa sổ năm phút. Chấm riêng từng cửa sổ và cả lượt, không tính phần xả cuối vào công suất | Cấu hình Q1 có bản sao ghi bền mới đủ điều kiện chấm thật |
| K2 | Lõi phòng. Tách số vé cả ván khỏi số lệnh dở. Gom ghi theo thứ tự và kiểm rào chủ, bảo trì, điểm khóa ván | Một ván 100.000 vé trong mô phỏng, kiểm vé 10.001, biên trên, gửi lặp, đổi chủ và phát lại. Trên PostgreSQL kiểm quyền ghi, số thứ tự và mất phản hồi. Không gỡ giới hạn đang chờ để qua bài | Kiểm chức năng độc lập K1, tải thật sau K1 |
| K3a | Trò chuyện sảnh và phòng. Giao thức, máy chủ, quyền kiểm duyệt, thư viện và giao diện | Gửi cả hai kênh qua hai cổng. Phòng chỉ tới thành viên, rời thì dừng nhận. Giới hạn tốc độ theo tài khoản, kiểm nội dung, tắt tiếng có hạn, mở lại, thu hồi tin và lưu vết theo người quản lý. Không đụng ví | S1, danh tính từ cổng |
| K3 | Sảnh và thư viện ứng dụng. Nhóm bàn theo trò, mức, loại tiền, chọn và giữ chỗ trong một thao tác. Tách quyền xem, giữ và mua chỗ | Hai người tranh chỗ cuối, chọn bàn khác khi đầy, gọi lặp giữ nguyên chỗ. Bỏ qua phòng lỗi, hết chủ hoặc bảo trì. Không tự trừ tiền. Người ngoài không nhận mã ghế. Vào lại bằng cổng khác | S1, S2, W4 |
| K4 | Vận hành phòng và người chơi. Ngừng nhận, rà soát ghế và khoản dở, xử lý khi vắng mặt. Kiểm quyền khi chuyển phiên và khi chặn tài khoản | Không cấp chỗ mới khi đã ngừng nhận. Cho phép chốt và hoàn khoản đã ghi. Cấm đóng khi còn tiền dở. Phiên bị thu hồi không tạo mới lệnh chơi. Một người mở hai thiết bị không được thực hiện hai lần cùng quyền lợi | K3 và định danh |
| K5 | Ví và vận hành. Tra cứu theo người, ván, mã lệnh. Đối chiếu, hạn mức và duyệt hai người cho nghiệp vụ điều chỉnh thử | Không trả dữ liệu người khác. Kiểm trùng, sai quyền, vượt hạn mức và hai bàn tranh tiền. Không sửa số dư trực tiếp. Lưu dấu vết và mã giao dịch gốc. Kiểm đường đối chiếu sau mất phản hồi | W1, W3, W4, H1 và K4 |
| K6 | Kỹ sư tích hợp. Tách bàn khi ví chậm. Đo nhiều bàn, kết nối lại và giới hạn nhận, diễn tập đổi chủ khi đang chơi | Một bàn chờ không làm tắc cả bộ xử lý. Số dư, phí, ký quỹ và tổng trung chuyển khớp sau từng ca. Lặp lại trên hai cụm tách máy | K1–K5 |
| K7 | Kiểm thử và vận hành. Đo năng lực và phục hồi trên bản đóng băng | L1–L4 và F1–F3 ở kế hoạch 1.0. Chốt số liệu thật và cấu hình. Thiếu máy độc lập hoặc chưa đủ số mẫu thì ghi chưa đo | K1–K6, hạ tầng được duyệt. Tải trộn đủ sáu kiểu cần thêm A3, A5 và A6 |

## Quy tắc ra quyết định

- Ở mốc so sánh, một phòng giới hạn 10.000 vé. Mục tiêu L2 là ít nhất 10.000 vé đã giữ và xác nhận mỗi giây trong 10 giây liên tiếp, ít nhất ba ván, 50.000 người. Tăng số vé trong mô phỏng là bước tiền kiểm. Phải đo riêng thời gian xác nhận, thời gian quyết toán, kích thước ảnh và thời gian phục hồi.
- Mỗi lượt chuẩn L3 phát 10.200 giao dịch nghiệp vụ mỗi giây, 70% tức thời và 30% giữ rồi chốt. Chạy sàng lọc 30 phút trước hai giờ. Mỗi cửa sổ 5 phút và toàn lượt cần ít nhất 10.000 giao dịch hoàn tất mỗi giây và p99 dưới 20 ms cho giao dịch lẫn lệnh. p99 là ngưỡng của 99% mẫu. Tách lần gửi lại khỏi giao dịch. Không bỏ mẫu thất bại.
- Dừng nghiệm thu nếu mất mã, lệch một đơn vị tiền, lộ dữ liệu riêng, quyền chủ cũ còn ghi được hoặc không thể đối chiếu. Mỗi thay đổi dữ liệu dùng phiên bản mới, giữ khả năng đọc bản cũ, dừng nhận mới và xử lý hết lệnh dở trước khi quay lui.
- Chạy từng lượt tải riêng. Dự toán dung lượng dữ liệu, nhật ký, bản sao, tệp đối chiếu và giới hạn bộ nhớ trước khi tăng tải. Máy hiện tại chỉ dùng cho thử nghiệm cục bộ. Không dùng cụm dịch vụ cũ, tự cấp máy hay chuyển quyền ghi thật.
- Mỗi phần có trường hợp hồi quy, mốc mã và [biên bản kiểm tra](../sprints/ENGINE-CORE-2026-12-15.md). Từ ngày 20/12 áp dụng [quyết định 0082](decisions/0082-single-development-branch.md) về nhánh phát triển chung. Phân biệt đã kiểm cục bộ, còn một phần, chưa đạt và chưa có môi trường. Đối chiếu lại sau từng đợt để quyết định việc tiếp theo.
