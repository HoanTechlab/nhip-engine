# 0073 · Khung dùng chung cho game nhóm theo lượt và giai đoạn

**Trạng thái đề xuất ngày 19/12/2026.** Phạm vi máy chủ, giao thức và ứng dụng. Bổ sung cho [kế hoạch engine chung](../ENGINE-GENERAL-2026-12-16.md), [0062 về phòng có chủ](0062-hosted-rooms.md) và [0064 về đồng hồ](0064-match-clock.md). Chưa thay đổi hành vi của các phòng đang chạy.

## Bài toán

Một nhóm bạn có thể thích Gián Điệp, Ma Sói và Nối Từ. Họ muốn giữ cách tạo phòng, mời bạn, ngồi chơi, gọi thoại và bắt đầu ván. Người phát triển cần viết được trò thứ hai mà không sao chép màn phòng, bổ sung nhánh theo tên trò vào máy chủ hoặc buộc Nối Từ lưu vai ẩn và phiếu.

## Lựa chọn

| Phương án | Giá trị | Giới hạn quyết định |
|---|---|---|
| Mỗi trò tự ghép trực tiếp vào API phòng hiện nay | Nhanh cho một trò | Nhân bản việc chọn phòng, giành ghế, xử lý lỗi, các nút quyền chủ, nhắc lượt và kiểm thử trên điện thoại |
| Một bộ luật tổng quát đọc kịch bản cấu hình | Dễ thay hạn và số người | Sớm cần ngôn ngữ riêng để giải xung đột hành động ban đêm, danh sách bí mật và luật từ tiếng Việt |
| Một dịch vụ riêng quản lý game nhóm | Có thể mở rộng hạ tầng độc lập | Phải phối hợp hai nơi ghi cho cùng ván, thêm bước phục hồi và thêm chi phí vận hành |
| **Thư viện nghiệp vụ trong tiến trình phòng, khung giao diện dùng chung, từng trò ghép tính năng** | Giữ một nơi chốt ván, tách được phần giao nhau và phần tùy chọn | Cần kiểm soát chiều phụ thuộc, phiên bản gói, nội dung và khả năng tương thích của máy khách |

## Đề xuất chọn phương án thứ tư

1. Giữ một lõi quản lý danh tính, phiên, phòng và giao dịch. Phân biệt **chế độ sản phẩm** (chơi vui, xếp hạng, có tiền) với **cách chơi** (theo lượt, đồng thời, vai ẩn…). Giai đoạn đầu chỉ cấp cấu hình chơi vui cho khung mới.
2. Bổ sung thư viện `bzn-social` thuần và khung `@bzn/social-room` dùng chung. Chúng ghép vào `GameModule`, `StateRules`, `HostedRooms`, `HostedRoom` và các thư viện sẵn có. Mỗi trò khai báo cấu hình, luật chuyển giai đoạn, nội dung, dữ liệu được phép lộ và thành phần giao diện đặc thù. Chưa thêm loại phòng vật lý hay loại lệnh ví mới.
3. Máy chủ sở hữu chính sách phòng và chốt danh sách. Luật trả quyết định trên dữ liệu được cấp. Lõi xác thực lại, kiểm hạn, ghi và gửi theo đối tượng. Bắt đầu từ cấu hình cố định có phiên bản. Chỉ cho chủ thay những mục mà máy chủ cho phép sau khi có cơ chế vô hiệu hóa xác nhận cũ.
4. Tách người có ghế, người trong ván, người còn sống, người được hành động, người được biết và chủ phòng. Phân biệt biểu quyết quản lý ván, sẵn sàng sang giai đoạn và phiếu trong luật. Mọi quyền bí mật phải có phép thử đối chiếu đầu ra thực tế.
5. Chỉ thêm phần nhận lựa chọn kín khi có tình huống cần che cả việc ai đó vừa hành động. Không bật Ma Sói trên đường truyền để lộ vai. Chưa bật thoại phe bí mật. Cần kiểm chứng với tình huống thay đổi quyền và dữ liệu đang truyền trước khi hỗ trợ.
6. Xác định phiên bản mã dùng chung và nội dung cùng phiên bản gói luật. Cùng một ván phải cho cùng cách giải thích sau khi đổi nút. Tách phát hành mã nền, chuyển từng phòng trống và thu hồi có kiểm chứng.

## Hệ quả và điều kiện xem lại

- Nối Từ là phép thử cho lối chơi tối giản. Một tình huống đêm giả lập kiểm chứng cách ly quyền. Chưa triển khai hai game hoặc đổi luật Gián Điệp trong quyết định này.
- Xem lại phương án tách tiến trình khi đo được cạnh tranh tài nguyên giữa nhóm phòng hoặc phần âm thanh cần mở rộng riêng. Có thể tách cụm theo loại tải và điều phối âm thanh trước khi tách quyền ghi ván.
- Xem lại thiết kế cấu hình khi có ít nhất hai trò thật dùng cùng một cơ chế và sự khác biệt chỉ còn là tham số. Tối ưu cho thay đổi đã quan sát được.

Xem [phân tích và hợp đồng](../SOCIAL-GAME-ENGINE.md) và [thứ tự triển khai, nghiệm thu](../../tasks/SOCIAL-GAME-EXTRACTION.md).
