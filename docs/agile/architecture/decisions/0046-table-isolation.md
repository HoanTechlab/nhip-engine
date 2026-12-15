# 0046 · Tách xử lý bàn khi chờ ví

Chấp nhận ngày 15/12/2026. Phạm vi K6.

Tiến trình quét không chờ phản hồi ký quỹ. Tối đa 32 bàn chạy đồng thời mỗi tiến trình, mỗi bàn chỉ một công việc cục bộ. Loại bàn đang xử lý trước khi giới hạn kết quả quét. Thực hiện các quyết định tiền của cùng một bàn theo thứ tự cũ, giữ nguyên mã lệnh bền và rào chủ ví. Hết chỗ thì quét lại từ dữ liệu bền. Khi dừng, ngắt chờ, cho phép quét lại bằng mã cũ. Có thể quay về bộ xử lý nối tiếp vì cấu trúc quyết định không đổi.

Bộ giới hạn không điều phối toàn bộ các bản sao trên máy khác. Các lần thử lại xuyên tiến trình vẫn dựa vào giao dịch cơ sở dữ liệu và chống trùng ở ví. Khi mọi suất cùng chờ, các bàn khác cần chờ có suất trống.
