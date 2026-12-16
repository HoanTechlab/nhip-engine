# 0060 · Nhật ký thay đổi của ví và phát lại vào sổ đối chiếu

Chấp nhận ngày 16/12/2026. Phạm vi K5, K7.

## Mục tiêu và phạm vi

[Bản thử 0059](0059-wallet-journal-experiment.md) chứng minh lợi ích của gom lô với trạng thái trong bộ nhớ. Lúc đó dữ liệu, số người chơi và tập lệnh đều có giới hạn. Dịch vụ ví còn có giao dịch đi qua nhiều chủ, hết hạn, hoàn tiền có duyệt, ký quỹ bàn và phát sự kiện. Để đo với các chức năng này, giữ một nguồn số dư có thẩm quyền ở PostgreSQL và cho phép ghi thêm một nhật ký để kiểm chứng. Quyết định này chỉ cho phép dùng trong môi trường thử biệt lập. Chưa đổi nguồn dữ liệu phục vụ hay phê duyệt chuyển hệ thống đang chạy.

## Các phương án

| Phương án | Lợi ích | Rủi ro |
|---|---|---|
| Dùng bản thử trực tiếp cho một phần lệnh | Có thể giữ đường ghi nhanh của kịch bản hẹp | Hai nơi quyết định số dư trong lúc rút, chuyển, chốt bàn hoặc đổi chủ |
| Tính lại từng quy tắc trong một ví mới rồi đổi toàn bộ cùng lúc | Có thể chỉ ghi một lô trên đường xác nhận | Khó tìm sai khác ở lệnh hết hạn, trả hũ, mã trùng, khôi phục và thao tác của quản trị viên |
| Ghi các dòng đã thay đổi ngay trong giao dịch gốc | Đo được với toàn bộ nghiệp vụ hiện tại, có dữ liệu chuẩn để so khi phát lại | Ghi thêm dữ liệu, tốn CPU, một điểm tuần tự hóa khi nối lô |

Chọn phương án thứ ba làm bước kiểm chứng. Vẫn dùng [quyền ghi tại nơi xác nhận](0004-write-authority-at-commit.md) và [nhật ký ý định của phòng trước lời gọi ví](0006-journal-before-wallet.md). Nhật ký thay đổi trong ví lưu kết quả đã ghi, không thay vai trò của nhật ký phòng.

## Hợp đồng

- V16 tạo hạ tầng. Chỉ khi người vận hành bật lúc đã dừng ghi, PostgreSQL mới cài bộ thu thay đổi và lấy ảnh gốc trong cùng giao dịch. Yêu cầu bật ghi đồng bộ, đồng bộ ổ và ghi toàn trang. Chỉ áp dụng với lịch sử sổ đầy đủ còn trực tuyến.
- Theo dõi 14 bảng nghiệp vụ, gồm tài khoản, giao dịch, mã thao tác, bút toán, khoản chờ cộng dồn, chuyển tiền, bàn, lệnh ký quỹ, ghế, ván, hạn mức, phê duyệt, mức hũ và hàng đợi sự kiện. Lấy cả ghi trực tiếp và ghi gián tiếp do hàm SQL, gồm cập nhật và xóa. Loại trừ quyền ghi, trạng thái điều phối, tiến trình phát bù và mẫu quan sát.
- Một giao dịch ghi thông thường trên một kết nối tạo một lô theo thứ tự thực hiện. Dùng vùng ghép theo mã giao dịch PostgreSQL 64 bit. Vùng ghép không ghi bền, chỉ chứa các dòng chưa xác nhận. Bộ ghi hoãn gom dòng theo thứ tự, khóa mốc đuôi, ghi lô vào bảng bền và xóa vùng ghép ngay trong giao dịch đó. Mã SHA-256 liên kết lô trước, thứ tự và nội dung. Ghi lô lỗi làm hủy cả giao dịch. Giữ chế độ hoãn kiểm tra ràng buộc mặc định. Không thay đổi cấu hình bền trong giao dịch.
- Bộ phát lại kiểm chuỗi, khóa dòng, mã kiểm tra dữ liệu trước thay đổi rồi cập nhật bảng riêng. Mốc tiến độ và dữ liệu cùng được xác nhận. Khi lỗi, giữ mốc ở trang thành công cuối. Đọc số dư phục vụ người chơi vẫn đi tới dữ liệu gốc. Phát lại không gửi sự kiện và không chạy lại nghiệp vụ.
- Chỉ thay ảnh khi kiểm tra lại ảnh cũ, lịch sử lô, các bộ ghi, từng dòng và các bất biến sổ kép đều đạt tại cùng một ảnh đọc. Với từng tài khoản, số khả dụng cộng số giữ cộng bút toán chờ phải bằng tổng sổ. Số giữ phải bằng tổng khoản đang mở. Mỗi giao dịch cân bằng theo đơn vị tiền.
- V17 thêm chiều rút đã xác thực nội bộ, đối ứng với tài khoản cổng. Số nguyên dương, UUIDv7 cố định, kiểm chủ phân vùng, khóa số dư, chỉ trừ phần khả dụng. Từ chối thiếu tiền được lưu cùng mã. Lần sau không thể dùng lại mã để rút tiền vừa nạp. Mã trùng khác người, tiền tệ, cổng, loại hay số tiền phải bị chặn. Không có đường gọi từ thiết bị người chơi và không kết nối nhà cung cấp thanh toán.

## Chi phí và giới hạn

Khoản đồng bộ thêm gồm thu dữ liệu từng dòng, nối lô, lưu lịch sử và ghi nhật ký trước của PostgreSQL. Bộ phát lại dùng một kết nối và giới hạn số lô mỗi trang. Một giao dịch rất lớn vẫn có thể tạo một lô lớn. Tạo ảnh và kiểm sổ quét toàn bộ dữ liệu. Chưa có cơ chế dọn nhật ký và hỗ trợ lịch sử tách kho. Không thay lược đồ, tách phân vùng, xóa trắng bảng hay vô hiệu hóa bộ ghi trong lúc thử. Cần lập đường cơ sở mới khi đổi cách mã hóa bản ghi.

Mã kiểm tra giúp phát hiện mất hoặc sửa dữ liệu ngoài ý muốn. Người nắm toàn quyền cơ sở dữ liệu có thể sửa đồng thời cả bản ghi và mã kiểm tra. Bản đối chiếu nằm cùng cơ sở dữ liệu, không dùng thay sao lưu hay bản sao ngoài máy. Nhật ký có dữ liệu tài khoản, lý do duyệt và sự kiện, cần bảo vệ như sổ chính.

Chưa cho phép dùng số liệu của 0059 để tính năng lực dịch vụ. Trước khi xét chuyển đường ghi cần bộ tính trạng thái độc lập đạt tương đương toàn bộ lệnh, thử mất chủ và mất máy, giới hạn dung lượng, tách kho, khôi phục ngoài máy và nghiệm thu tải K7.
