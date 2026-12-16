# Kiểm tra năng lực và phục hồi trước khi vận hành

Trạng thái ngày 16/12/2026 là **chưa nghiệm thu thương mại**. Quy mô đích và điều kiện giữ nguyên theo [kế hoạch 1.0, mục 6–7](agile/architecture/ENGINE-1.0-PLAN.md). [Kiểm thử cục bộ](agile/sprints/ENGINE-CLOCK-2026-12-16.md) và [chạy bền hai giờ](agile/sprints/ENGINE-COMPETITION-2026-12-16.md) phục vụ phát hiện lỗi và tìm giới hạn.

## Đọc kết quả

Đặt từng hồ sơ JSON ở thư mục riêng, ngoài các tệp được quản lý phiên bản. Chạy bằng Python 3 từ gốc kho mã trên bản dựng cần đánh giá.

```bash
python3 -B deploy/cell-local/qualify.py local/qualification --revision "$(git rev-parse HEAD)"
```

Bộ chấm chỉ đọc, không thay đổi dữ liệu hoặc cấp máy. Mã thoát 2 nghĩa là một hay nhiều mục trượt hoặc chưa đo. Mã 0 cho biết các điều kiện được lập trình đều đạt với dữ liệu người vận hành cung cấp. Cần người phụ trách kiểm tra nguồn gốc số đo, biểu đồ, bố trí máy, xác nhận sự cố và phê duyệt phát hành. Chương trình không tự xác minh chữ ký, tính độc lập của miền lỗi, độ tin cậy của nguồn hay quyền phát hành.

Mỗi tệp là một đối tượng có cùng ba trường `scope` bằng `target`, `revision` là mã Git đầy đủ 40 chữ số thập lục phân viết thường và `campaign` là định danh đợt đo từ 1 tới 64 ký tự chữ, số, gạch ngang hoặc gạch dưới. Chỉ dùng phạm vi này cho đợt đo thật trên cấu hình đích. Giữ bản gốc độc lập để kiểm toán. Đổi bản dựng thì chấm lại bằng chứng gắn với bản đó.

| Tệp | Bằng chứng cần thu |
| --- | --- |
| `topology.json` | Hai ô dịch vụ độc lập, hai vùng, tối thiểu ba miền lỗi dữ liệu, bộ phát tải riêng, kiểm dự trữ đĩa trước tải dài. Cả kho phòng và ví có bản sao ở miền khác. Q1 là bản chính chờ ít nhất một trong hai bản sao xác nhận ghi bền. |
| `L1.json` | Giữ tối thiểu 200.000 phiên đã xác thực trên một ô trong 30 phút. Riêng một cổng 4 CPU ảo, 8 GiB đạt 50.000 phiên, có mã hóa, nhịp sống và phát tin. Mẫu riêng 100.000 kết nối, 5.000 lệnh/giây, p99 cổng dưới 5 ms. |
| `L2.json` | Một phòng 50.000 người, từ ba ván. Từng ván có chuỗi đếm theo giây liên tiếp trong `confirmedHoldsPerSecond`. Chỉ tính vé đã giữ ví thử và xác nhận ở phòng. Mỗi ván cần tối thiểu 10 giây liên tiếp đạt 10.000 vé mỗi giây. Đối soát, giao đủ kết quả và hết tồn từng ván. |
| `L3.json` | `mode` bằng `q1`. `screen` và `full` là đối tượng gốc của hai dòng `DRILL_RESULT` từ dịch vụ ví, có `backend` bằng `wallet`. Dùng [bộ chấm ví](../deploy/cell-local/grade_wallet.py) với lịch 10.200 lượt/giây, 30 phút rồi 2 giờ. Kiểm cửa sổ 5 phút, cơ cấu giao dịch, số lệnh, hai loại tiền, p99 dưới 20 ms và tối thiểu 10.000 nghiệp vụ hoàn thành/giây. |
| `L4.json` | Hai ô, tối thiểu 100.000 phiên mỗi ô. Đo 60 phút với ít nhất 5.000 lệnh/giây và sáu loại nghiệp vụ, mỗi loại ít nhất 5%. Tính cả ví và thời gian thử lại. p99 dưới 50 ms, p95 phát số dư dưới 200 ms trong ô và 300 ms khác ô. |
| `F1.json` | Dừng tiến trình, mất miền lỗi và mất ô. Đổi chủ trong 10 giây kể cả phục hồi, không có hai chủ ghi hoặc mất lệnh đã xác nhận. Tách trường hợp đổi chủ có kế hoạch. |
| `F2.json` | Diễn tập mất vùng với nguồn đối chiếu độc lập, kể cả giao dịch dở và nhịp khi rảnh. Cô lập nguồn cũ. RPO là khoảng dữ liệu có thể mất, tối đa 5 giây. RTO là thời gian khôi phục, tối đa 15 phút. |
| `F3.json` | Phát lại thông báo, khôi phục dữ liệu theo thời điểm, nâng cấp dần và quay lui, nối lại phiên, chạy bền có giám sát 24 giờ. Kiểm trực cảnh báo và diễn tập quý. Độ sẵn sàng thực tế tối thiểu 99,95% mỗi ô trong tháng đầy đủ. |

Số đếm phải là số nguyên không âm, phân vị tính bằng mili giây. `scheduled` và `confirmed` đếm thao tác gốc, với L2 là tổng vé. `missing`, `duplicateEffects`, `unresolved` và `balanceMismatches` đều phải bằng 0. Xem [tên trường và các điều kiện](../deploy/cell-local/qualify.py) và [dữ liệu giả dành riêng cho kiểm thử](../deploy/cell-local/test_qualify.py). Không sử dụng dữ liệu giả làm kết quả nghiệm thu.

## Xử lý cảnh báo đồng hồ

1. [Bộ lấy số đo](../deploy/multi-cell/monitor/collect.py) đọc `bzn_match_clocks` và `bzn_match_clock_lag_seconds`, tách lượt chơi `turn` và mô phỏng `live`. Độ trễ là số giây quá hạn của lịch cũ nhất còn hoạt động. Bộ thu mất kết nối có cảnh báo nguồn riêng.
2. [BznMatchClockStalled](../deploy/multi-cell/monitor/prometheus/alerts.yaml) bật khi độ trễ vượt 1 giây liên tục 10 giây. Với độ trễ nhỏ hơn, dùng phân vị từ [bài đo thời gian thực](../tools/bench/engine-local/README.md#phòng-thời-gian-thực). Cảnh báo kẹt không thay thế phép đo độ mượt.
3. Khi cảnh báo bật, kiểm hạn thuê và thế hệ chủ, phiên bản bộ luật, tình trạng cô lập phòng, nghẽn kết nối cơ sở dữ liệu, thời gian chờ khóa và trạng thái đường liên vùng. Ngừng cấp trận mới ở nhóm lỗi khi cần. Không sửa hạn, thứ tự hoặc điểm trong kho để xóa cảnh báo.
4. Khắc phục đường kết nối hoặc khôi phục đúng phiên bản luật. Chỉ một chủ có quyền ghi. Kiểm lịch tiếp tục, phiên bản tăng, điểm không trùng và lệnh cũ bị chặn. Nếu nghi hai chủ ghi hoặc lệch sổ, giữ đóng quyền ghi và đối soát trước khi mở lại.

Câu lệnh chẩn đoán chỉ đọc cho kho phòng đã lên V25.

```sql
SELECT a.room_id,a.match_no,a.turn_no,a.tick_no,a.tick_hz,a.version,
       floor(extract(epoch FROM statement_timestamp())*1000)-a.due_ms AS overdue_ms,
       h.owner_epoch,l.expires_at,a.module_id,a.rules_version
FROM hosted_match a JOIN room_head h USING(room_id)
LEFT JOIN node_lease l ON l.node_id=h.owner_node
WHERE a.stage='PLAYING' AND a.due_ms<=extract(epoch FROM statement_timestamp())*1000
ORDER BY a.due_ms LIMIT 50;
```
