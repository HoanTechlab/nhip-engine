# 0045 · Tra sổ cá nhân và phê duyệt hoàn giao dịch thử

Chấp nhận ngày 15/12/2026. Phạm vi K5.

Tra qua WALLET_OP_HISTORY bằng tài khoản từ cổng, loại tiền và mã giao dịch hoặc mã lệnh. Trả bút toán đã ghi theo mã giảm dần, 30 kết quả mỗi trang và mốc trang sau. Không đưa số dư đang giữ, danh tính đối tác hoặc bút toán kỹ thuật vào lịch sử cá nhân. Tra theo bàn và số ván tại `wallet_round_trace` của ví. Phí trên mỗi dòng là phí toàn ván, chỉ tính một lần. Bảng này bao phủ ván đã chốt của bàn ký quỹ. Các trò khác dùng biên nhận và mã chuyển tiền để đối chiếu.

V11 không cấp hạn mức mặc định. Trên cơ sở dữ liệu thử, chủ dữ liệu đặt `wallet_review_limit(currency,per_order,per_day)`. Cấp quyền EXECUTE hàm yêu cầu và hàm quyết định cho hai vai trò vận hành riêng. Mỗi người dùng một tài khoản đăng nhập DB riêng, không dùng chung tài khoản chủ hoặc cấp quyền ghi trực tiếp bảng. Truy vấn có tham số liên kết trong công cụ nội bộ.

```sql
SELECT bzn_request_reversal($1,$2,$3);
SELECT bzn_decide_reversal($1,$2,$3);
SELECT * FROM wallet_review_status WHERE review_id=$1;
SELECT * FROM wallet_round_trace WHERE table_id=$1 AND round_no=$2;
```

Gửi mã yêu cầu UUIDv7, mã lần chuyển gốc và lý do. Người khác chọn APPROVE hoặc DECLINE theo mã yêu cầu, kèm ghi chú. Cho hoàn toàn bộ đúng một giao dịch đã hoàn tất giữa hai người chơi. Không dùng để đảo kết quả trò, cấp tiền tùy ý, đảo ký quỹ hay hoàn tiếp giao dịch hoàn. Mỗi quyết định phê duyệt trừ hạn mức ngày UTC kể cả khi chặng sau bị từ chối. Kiểm chủ phân vùng trước khi xếp lệnh hoàn, khôi phục bằng mã cố định. Chỉ COMPLETED là hoàn tất, REJECTED cần tra soát thủ công. Nếu quay lui, dừng duyệt và xử lý hết phê duyệt chưa xếp, giao dịch đang đi đường.
