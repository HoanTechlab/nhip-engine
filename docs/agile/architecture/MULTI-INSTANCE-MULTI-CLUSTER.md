# Kế hoạch mở rộng ngang qua nhiều tiến trình và nhiều cụm

Ngày 08/12/2026. Áp dụng cho P1–P2 của kế hoạch 2.1. P1 thực hiện trên một máy theo
[ADR-0017](decisions/0017-p0-conditional-acceptance.md).

## Mục tiêu và kiến trúc

Thêm instance (tiến trình phục vụ) để tăng lượng kết nối, phòng và yêu cầu. Thêm cell (ô, một cụm Kubernetes) để
phân bổ tải và giảm phạm vi sự cố. Các ô chạy cùng ứng dụng, phiên bản giao thức và cấu hình vùng. Client có thể
sang gateway ở ô khác và tiếp tục dùng đúng tài khoản, phòng, mã lệnh và số dư.

P1 dùng một ô với nhiều tiến trình. P2 ưu tiên hai ô ứng dụng hoạt động đồng thời, cùng truy cập lớp PostgreSQL cấp
vùng có vòng đời vận hành độc lập với hai ô. Sổ ví vẫn có một bản chính. Mỗi phòng trỏ về một nhóm journal có bản
chính và bản sao riêng theo quy hoạch dữ liệu. Cụm ứng dụng có thể khởi động lại độc lập với DB. Số DB journal
và cách đặt bản sao dựa trên tải và các miền lỗi của hạ tầng đích.

```mermaid
flowchart LR
    C[Client] --> E[Điểm vào có kiểm tra sức khoẻ]
    E --> GA[Gateway A]
    E --> GB[Gateway B]
    subgraph A[Ô A]
      GA --> NA[NATS A]
      NA --> RA[Game node A1 A2]
    end
    subgraph B[Ô B]
      GB --> NB[NATS B]
      NB --> RB[Game node B1 B2]
    end
    NA <--> NB
    NA --> W[Tiến trình ví cấp vùng]
    NB --> W
    W --> D[(Một bản chính sổ ví)]
    RA --> J[(Bản chính journal của phòng)]
    RB --> J
    D -. sao chép .-> DS[(Bản sao khác ô)]
    J -. sao chép .-> JS[(Bản sao journal khác ô)]
```

| Thành phần | Cách mở rộng và đồng nhất |
| --- | --- |
| Gateway | Mọi replica đọc cùng tập khoá công khai và cấu hình phiên bản. Kết nối và bộ đệm phát lại nằm trong RAM của gateway đang phục vụ. Khi đổi gateway hoặc thiếu sự kiện, SDK vào lại phòng, đọc ảnh chụp và lấy số dư. Khi giảm replica, ngừng nhận kết nối mới rồi báo `SERVER_DRAINING`. |
| Game node | Mỗi phòng có một chủ tại một thời điểm. PostgreSQL lưu `room_head.owner_epoch`, `last_seq` và lease (quyền có thời hạn) theo đồng hồ DB. Chủ mới tăng thế hệ, phục hồi journal và xử lý tác vụ dở rồi mới phục vụ. Lệnh cũ và mới dùng cùng `actionId` và `transferId` đã lưu. Hạn ván, phiên bản luật và kết quả ngẫu nhiên đã chốt đi theo journal. |
| Ví cấp vùng | Dùng một DB ghi cho 1.024 phân vùng logic. Mỗi phân vùng có một tiến trình ghi tại một thời điểm và `partition_head.owner_epoch` được kiểm trong giao dịch. Mọi ô gọi cùng vùng ví. Thêm worker để chia lại phân vùng, với ngân sách kết nối DB tính cho cả vùng. |
| Số dư và lịch sử | Ghi biến động và outbox trong một giao dịch. Mỗi sự kiện có `eventId`, bên nhận lưu hoặc xử lý chống trùng. Số dư dùng phiên bản `(epoch, version)` riêng từng loại tiền, và điểm đọc từ bản chính để phục vụ ảnh chụp. Phân biệt thế hệ quyền ghi của worker với thế hệ nguồn số dư. |
| Identity và cấu hình | Replica Identity đọc cùng DB tài khoản và phiên, dùng chung khoá HMAC OTP và tập khoá ký được quản lý tập trung. Công bố khoá công khai cho các gateway trước khi ký bằng khoá mới. Cấp cấu hình đã ký theo vùng và phiên bản, gắn phiên bản luật với từng ván trước khi nhận cược. |
| NATS và bộ đệm | NATS chuyển lệnh và sự kiện. Nhóm đăng ký dùng cho đọc số dư và công việc chỉ một bản cần thực hiện. Sự kiện người chơi phát đến mọi gateway có phiên. PostgreSQL quyết định quyền ghi và dữ liệu bền. Cache tuyến có hạn, làm mới khi gặp `ROOM_MOVED` hoặc `NOT_OWNER`. |

Tài liệu tham chiếu [nhóm đăng ký và request/reply của NATS](https://docs.nats.io/learn/core-nats/#queue-groups),
[stream và xác nhận JetStream](https://docs.nats.io/learn/jetstream/your-first-stream), [quorum của CloudNativePG](https://cloudnative-pg.io/docs/1.30/failover/#failover-quorum-quorum-based-failover).

## Hợp đồng định tuyến và chuyển quyền

1. Định danh `region_id`, `cell_id`, `node_id` phải ổn định trong bản ghi và duy nhất trong phạm vi định tuyến.
   Định danh node gắn với lần khởi động. Dữ liệu người dùng dùng cùng một định danh trong toàn vùng. Vùng ví được
   suy ra từ cấu hình tin cậy, để client chỉ chọn điểm vào.
2. Phòng tách vị trí journal khỏi ô đang phục vụ. Bảng định tuyến phòng lưu vị trí journal, ô phục vụ và thế hệ
   phân công. Node quét và nhận phòng theo ô được giao. SQL kiểm thế hệ phân công và thế hệ chủ tại nơi giành
   quyền. Việc phân công khác ô dùng một giao dịch điều phối ở DB có quyền ghi.
3. Lúc quay vòng replica, gateway rút êm, game node bàn giao ở ranh giới ván, worker ví ngừng nhận phần phân vùng sắp
   giao. Sau xác nhận dừng, worker đích lấy thế hệ mới và công bố tuyến. Khi mất tiến trình, chủ đích lấy quyền sau
   điều kiện hết hạn hoặc rào cũ. Yêu cầu chưa rõ kết quả được gửi lại cùng mã qua tuyến mới.
4. Một DB journal hoặc ví có một bản chính. Muốn cam kết mất cả ô giữ mọi ghi nhận đã xác nhận, bản sao tham gia
   xác nhận phải ở ngoài ô của bản chính. Kiểm bằng vị trí bản sao thực tế và giá trị WAL khi diễn tập. Nếu ô còn
   lại thiếu bằng chứng dữ liệu hoặc thiếu bản sao đủ điều kiện ghi đồng bộ, đường ghi tiền dừng. Hai cụm độc lập
   cần quy trình cô lập bản chính cũ, kiểm tra dữ liệu rồi mới nâng bản sao. Điều phối chuyển vùng thực hiện riêng
   với quy trình và người duyệt. [Cấu hình cụm bản sao CloudNativePG](https://cloudnative-pg.io/docs/1.30/replica_cluster/)
5. Luồng số dư có hai mức phục hồi. Mất tin hoặc chuyển gateway thì SDK đọc ảnh chụp hiện tại. Khi mất toàn stream
   JetStream, điều phối chạy đồng bộ lại số dư từ PostgreSQL và phát lại lịch sử từ nguồn lưu bền có checkpoint
   (mốc đã xử lý). Outbox hiện xoá dòng sau xác nhận, vì vậy nguồn phát lại lịch sử cần được triển khai và kiểm ở P2.

## Triển khai và tải

- Một bộ image theo mã phiên bản cố định. Dùng cấu hình riêng cho từng ô, migration chạy một lần mỗi DB, schema và
  giao thức hỗ trợ cả phiên bản cũ và mới trong lúc cập nhật cuốn chiếu. Cấu hình NATS tách tài khoản theo môi trường
  và vùng, cấp quyền theo subject. Readiness (kiểm tra để nhận tải) đóng khi phiên bản cấu hình, quyền sở hữu hoặc
  kết nối DB cần thiết chưa sẵn sàng. NATS và DB dùng kết nối xác thực qua mạng nội bộ.
- Cấu hình số replica tối thiểu và mức dự phòng theo số đo. Gateway co giãn theo số socket, hàng đợi gửi và CPU.
  Game node theo số phòng hoạt động, độ trễ hộp thư và tồn việc. Scale down đợi bàn giao. Ví tăng số worker theo
  tải phân vùng sau khi kiểm ngân sách DB, thời gian chờ commit, WAL và replica. Giới hạn tải nếu hàng đợi tăng.
- Dashboard báo số socket mỗi gateway, thời gian nhận lại phòng, số lần rào từ chối, tuyến cũ, độ trễ và dung lượng
  WAL, điểm trễ outbox, cùng kết quả đối soát theo loại tiền. Điều phối giảm số replica có thời gian đệm.
  [Kubernetes HPA và chỉ số tuỳ chỉnh](https://kubernetes.io/docs/concepts/workloads/autoscaling/horizontal-pod-autoscale/),
  [phân bổ pod theo miền lỗi](https://kubernetes.io/docs/concepts/scheduling-eviction/topology-spread-constraints/)

## Trình tự và nghiệm thu

| Mốc | Đầu ra | Cách kiểm |
| --- | --- | --- |
| **MC-01 · P1.2** | Hai tiến trình ví dùng cùng PostgreSQL, nhận phân vùng tĩnh riêng, API nội bộ Protobuf qua NATS, nhóm đọc số dư và tra chủ ví từ DB. | Thử đồng thời hai phân vùng và cấu hình chồng. Tắt tiến trình ví sau khi ghi và bỏ phản hồi, khởi động chủ mới, gửi lại cùng mã. Kiểm tuyến tự làm mới, một biến động, chủ thay đổi một lần và phiên bản số dư khớp. |
| **MC-02 · P1.3–P1.5** | Một ô chạy nhiều gateway, game node và ví. Điều phối phân công khi thêm hoặc rút tiến trình ví. Đồng nhất khóa, cấu hình và luồng đăng nhập trên nhiều replica. Triển khai trên Kubernetes với readiness và rút êm. | Thêm rồi giảm replica dưới tải P1, chạy hai phiên bản liền kề trong một lượt cập nhật. Đăng nhập ở replica này và làm mới phiên ở replica khác. Cắt router, gateway, Identity và chủ phòng. Đối soát phiên, vé và sổ cái. Phục hồi phòng trong 10 giây và cập nhật số dư trong ô p95 dưới 200 ms. |
| **MC-03 · P2** | Hai cụm có mạng và định tuyến theo ô. Dựng kết nối NATS giữa hai ô và journal có bản sao ngoài ô. Thêm quy trình chuyển DB chính và rào ô cũ. | Diễn tập mất kết nối giữa ô, mất cả ô, chủ cũ quay lại và trình tự lỗi khi đang chuyển quyền. Đối soát từ các mã đã nhận xác nhận, kiểm số chủ đang ghi và buộc client đồng bộ lại khi đổi gateway. Bước đầu dùng hai cụm trên máy dev, nghiệm thu miền lỗi dùng hạ tầng độc lập. |
| **MC-04 · P2** | Phát lại sau mất stream, giám sát bản sao vùng dự phòng và giới hạn nhận lệnh theo D-V2-12. Chạy T-P2-L1..L4 theo từng kịch bản. | Đo 200.000 người chơi đồng thời mỗi ô, phòng 50.000 người với 10.000 cược/giây, ví có bản sao đồng bộ chạy trong 2 giờ và tải trộn có sự cố. Đo cập nhật số dư khác ô p95 dưới 300 ms. Diễn tập chuyển vùng sau khi chốt cam kết RPO/RTO, tức mức mất dữ liệu cho phép và thời gian phục hồi. |

MC-01 đã kiểm với PostgreSQL, NATS và dữ liệu thử. MC-02 dùng phòng mẫu để thử cập nhật cuốn chiếu, rồi kiểm lại với
game P1. MC-03 cần hợp đồng phân công phòng theo ô, cách bố trí bản sao
được kiểm và quy trình nâng bản sao. Dữ liệu của P2 quyết định nhu cầu tách DB ví vật lý và ngân sách hạ tầng.
