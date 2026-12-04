# ADR-0007: Một CSDL ví vật lý cho P1–P2, 1.024 phân vùng logic, tài khoản cộng dồn

- Trạng thái: Đề xuất – chốt ở cổng P0
- Ngày: 2026-12-04
- Liên quan: mục 3.1, 5.1, 5.3–5.6, 5.8 kế hoạch bản 2.1 (`docs/project/GAME_ENGINE_PLAN_V2_2026-11-29.md` trong repo `game-vin-full`); D-V2-4, D-V2-14; phép thử T-S3-4, T-S3-6, T-S3-7, T-S5-5

## Bối cảnh
- Một lượt chơi gồm cược, thưởng và đóng góp hũ; cần một transaction nguyên tử.
- Tài khoản nhà cái, hũ, phí là dòng nóng: khoá từng dòng sẽ nghẽn.
- Mốc JDBC một node, không bản sao (chỉ là mốc, không phải nghiệm thu): PostgreSQL 17 có một lượt p99 vượt 20 ms.
- Số đo thật phải qua Wallet Service có bản sao đồng bộ (S3, S5, P2-L3).
- Kế hoạch để ngỏ lõi sổ cái (PostgreSQL hay TigerBeetle, D-V2-4) tới cổng P0.

## Quyết định
- **Đề xuất:** P1–P2 dùng **một DB vật lý** PostgreSQL 18.7: một chính + hai bản sao đồng bộ ở zone khác (từ P2: ít
  nhất một bản sao ở ô khác).
- **1.024 phân vùng logic**, mỗi phân vùng một chủ ghi (lease + `partition_head` để rào, xem ADR-0004).
  Chủ phân vùng xếp hàng theo tài khoản trong bộ nhớ.
- Gom commit: lệnh đến trong 1–2 ms vào một transaction.
- **Tài khoản cộng dồn** cho nhà cái (`house`), hũ (`jackpot`), phí/khuyến mãi, bên ngoài:
  - chuyển khoản chỉ thêm bút toán;
  - một bộ áp dụng cho mỗi tài khoản cộng dồn cộng vào mốc và đánh dấu từng bút toán đã áp dụng **trong cùng
    transaction**, nên thứ tự commit không quan trọng;
  - nếu đắt, dùng bảng nhỏ `pending_credit` (T-S3-6 đo).
- Tài khoản người chơi lưu sẵn `available`, `held`, `version`, ràng buộc `available ≥ 0`.
- Giao thức liên phân mảnh (giữ bên gửi, ghi có chờ bên nhận, chốt hai bên) **chỉ bật sau khi S3 chứng minh**.
- Mô hình dữ liệu tương thích TigerBeetle (mã 128 bit, `ledger`/`code`/`user_data`, hai pha, lô liên kết). API Wallet
  Service không lộ CSDL bên dưới.
- **Phép thử quyết định:** T-S3-6 (PostgreSQL qua Wallet Service) và T-S3-7 (TigerBeetle 0.17, 3 ngày), cộng T-S5-5.
- Chuyển sang TigerBeetle cho đường nóng chỉ khi: PostgreSQL vẫn không đạt mục tiêu kể cả sau chia phân mảnh, và
  TigerBeetle có bản 1.0 hoặc đội chấp nhận rủi ro bản 0.x.

## Hệ quả
- Tích cực: một transaction cho lượt chơi; hết tranh khoá dòng nóng; đội đã quen PostgreSQL.
- Tiêu cực: một DB vật lý là điểm tập trung tới khi có phân mảnh; chi phí ghi thêm khi đánh dấu bút toán.
- Việc phải làm:
  - lược đồ ví (P0-08), nguyên mẫu S3;
  - ghi kết luận D-V2-4 ở P0-09.

## Cách kiểm
- T-S3-4: hai đóng góp hũ commit đảo thứ tự, bộ áp dụng chạy lại: cộng đúng một lần mỗi đóng góp.
- T-S3-6: tải qua Wallet Service, có nhà cái và hũ dùng chung: giao dịch/giây và p99 đồng thời; dừng ngẫu nhiên thì
  bất biến từng loại tiền đúng.
- T-S3-7: cùng tải trên TigerBeetle 0.17.
- T-S5-5: Wallet Service + bản sao đồng bộ ở tải mục tiêu (≥ 10.000 giao dịch/giây, p99 < 20 ms).
