# ADR-0018. Phân công ví tự động và môi trường thử hai ô

Áp dụng ngày 08/12/2026 cho MC-02 và bước thử cục bộ của MC-03.

## Bối cảnh

MC-01 dùng các khoảng phân vùng ví cố định. Khi thay số tiến trình, người vận hành phải tính lại các khoảng rồi
khởi động chủ mới. Hai ô ứng dụng cần dùng chung quyền ghi, tuyến tới từng chủ và trạng thái đã xác nhận. Đợt
nghiệm thu cục bộ chạy trên một máy theo [ADR-0017](0017-p0-conditional-acceptance.md).

## Quyết định

- PostgreSQL giữ danh sách worker với lease 5 giây, gia hạn mỗi 250 ms. Khi danh sách thay đổi, hàm điều phối
  dùng rendezvous hashing để chia 1.024 phân vùng, giữ lại chủ của những phân vùng có cùng kết quả. Mỗi lượt
  đổi tối đa 128 dòng và bỏ qua dòng đang bị giao dịch giữ khoá. PostgreSQL tăng `owner_epoch` trên các dòng
  đổi chủ. Lệnh đã vào hàng đợi mang theo thế hệ tại lúc nhận và kiểm lại thế hệ dưới khoá chia sẻ đến hết giao
  dịch. [Khoá dòng và khoá điều phối của PostgreSQL](https://www.postgresql.org/docs/18/explicit-locking.html)
- Worker công bố đầu nhận NATS trước khi đăng ký sở hữu. Mã worker gồm định danh triển khai và UUID của lần khởi
  động. Khi rút êm, tiến trình đóng đầu nhận và làn ghi rồi bỏ đăng ký. Khi tiến trình chết, worker còn sống
  phân công lại sau hạn lease. Client gửi lại đúng `transferId` khi tuyến cũ trả `NOT_OWNER` hoặc chưa rõ kết quả.
- Bật qua `BZN_WALLET_PARTITIONS=auto`. Migration V4 bổ sung bảng và hàm. Triển khai bản mới với cùng khoảng tĩnh
  trong đợt cập nhật ban đầu. Để đổi chế độ, rút hết worker đang dùng chế độ cũ, gồm worker bản MC-01, rồi bật
  worker tự động. Bản này chặn khởi động đồng thời hai chế độ trên cùng DB. Quy trình quay lui rút worker tự
  động trước khi bật lại các khoảng tĩnh.
- Chạy mỗi ô thử trên một VM KVM có Kubernetes 1.36 và mạng Pod/Service riêng. PostgreSQL 18.7 và NATS JetStream
  cấp vùng chạy ngoài hai VM. Mỗi ô gắn một NATS leaf (máy chuyển tin nối máy chủ vùng) cho gateway và phòng.
  Identity dùng chung DB phiên, khoá ký và khoá OTP. Các gateway chỉ cần tập khoá công khai. [K3s với image nhập
  sẵn](https://docs.k3s.io/installation/airgap) · [NATS leaf nodes](https://docs.nats.io/learn/topologies/leaf-nodes)

## Hệ quả và cách kiểm

- Đổi số worker dùng thao tác đổi replica. Thông lượng vẫn phụ thuộc PostgreSQL, số kết nối toàn vùng, mức
  tranh chấp từng phân vùng và khả năng ghi JetStream.
- Mất VM ứng dụng khác với mất PostgreSQL hoặc NATS vùng. Lab dùng một bản chính DB và một bản stream trên cùng
  máy. Nghiệm thu nhân bản đồng bộ, rào DB cũ và miền lỗi theo [kế hoạch](../MULTI-INSTANCE-MULTI-CLUSTER.md).
- Chạy test PostgreSQL/NATS cho lệnh ví và diễn tập WebSocket khi tăng giảm replica hoặc tắt ô. Lệnh chạy lại
  và kết quả tại [biên bản](../../sprints/P1-MULTI-CELL.md).
