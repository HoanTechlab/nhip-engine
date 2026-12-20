# 0083 · Kho công khai và kiểm thử trên Dot

Áp dụng từ ngày 20/12/2026. Thay phần phạm vi công bố của [0077](0077-nhip-engine.md).
Giữ [quy trình một nhánh phát triển](0082-single-development-branch.md).

## Bối cảnh

Chủ dự án đã cho công khai [Nhip Engine](https://github.com/nguyenduchoan/nhip-engine) để Dot đọc
qua HTTPS mà không nhận khóa GitHub. Ở mốc `acea9bc`, Dot đã đối chiếu được cả mã mốc lẫn cây
895 tệp với kho gốc. Chủ dự án yêu cầu tách việc chạy thử khỏi máy phát triển.

## Quyết định

- Đưa mã và tài liệu đã rà soát lên `integration/p0.2`. Giữ dữ liệu thử, bí mật, gói chạy và báo cáo
  thô ngoài Git. Việc công khai mã không cho phép công khai dịch vụ hay mở quyền ghi cho Dot.
- Máy phát triển chỉ xử lý mã nguồn và Git. Giao Dot mốc cần kiểm, cách dựng, ca thử và điều kiện dừng.
  Trên máy đám mây, Dot cập nhật bản sao sạch theo chiều tiến của nhánh, đối chiếu mã mốc trước khi chạy.
  Nếu nhánh đã thay đổi, báo chênh lệch trước khi gán kết quả cho một phiên bản.
- Dot dùng dữ liệu giả, kiểm kê cổng trước khi chạy, chỉ dùng cổng trống trên `127.0.0.1`.
  Kiểm tra tiến trình, trạng thái sẵn sàng và việc giải phóng cổng sau khi dừng.
- Dot trả mã mốc, phiên bản gói thực chạy, lệnh, mã thoát, số liệu và giới hạn. Khi thiếu công cụ,
  ghi rõ bước chưa đạt và vẫn chạy các ca độc lập khả thi trên Dot. Kiểm tra một gói cũ với công cụ
  mới chỉ chứng minh kết quả của đúng tổ hợp đó.

## Hệ quả và quay lui

Giữ các điều kiện nghiệm thu trong [quy trình dự án](../../README.md). Không suy ra kết quả của
cả bộ thử từ một ca đạt. Lỗi mới cần được sửa trên nhánh tích hợp và kiểm lại trên Dot. Có thể dùng
mốc đã đạt gần nhất cho lần triển khai thử tiếp theo, giữ nguyên lịch sử Git.
