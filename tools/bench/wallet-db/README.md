# Đo giao dịch ví trên MySQL và PostgreSQL

Chuyển từ `tests/wallet-db-bench` của repo `game-vin-full` (việc P0-07), dùng làm mốc cho thử nghiệm S3/S5 của
kế hoạch bản 2.1 (`docs/project/GAME_ENGINE_PLAN_V2_2026-11-29.md` trong repo `game-vin-full`). Nó chạy cùng một
giao dịch ví `betWin`
trên MySQL 8.4 và PostgreSQL ở chế độ bền vững (commit là ghi đĩa), bằng cùng một chương trình tạo tải JDBC.

Đây là **mốc JDBC trên một node, không có bản sao**. Nó không thay cho phép đo qua Wallet Service với bản sao đồng
bộ ở S5.

## Giao dịch được đo

Mỗi lần gọi là **một** transaction:
1. thêm `wallet_tx` (khoá chính `tx_id`, chống trùng);
2. khoá dòng `account` của user;
3. cập nhật số dư và `version`;
4. thêm `ledger_entry` (có chỉ mục phụ `(user_id, id)`);
5. thêm `outbox`;
6. cập nhật trạng thái `wallet_tx`;
7. commit.

Có 100.000 tài khoản.
- Chế độ `client` gửi từng câu lệnh từ ứng dụng rồi commit.
- Chế độ `proc` gọi stored procedure (MySQL) hoặc hàm (PostgreSQL).
- PostgreSQL dùng `UPDATE ... RETURNING`; MySQL dùng `SELECT ... FOR UPDATE` rồi `UPDATE`.

## Chạy

Cần Docker, JDK 17+, và các image `mysql:8.4`, `postgres:18.7` (đổi được bằng `MYSQL_IMAGE`, `PG_IMAGE`; ví dụ
`PG_IMAGE=postgres:17` để so với số đo cũ). Chạy từ
thư mục này của một checkout sạch:

```bash
mkdir -p classes
"$JDK_HOME/bin/javac" -d classes Bench.java
M=https://repo1.maven.org/maven2/mysql/mysql-connector-java/8.0.21/mysql-connector-java-8.0.21.jar
curl -sSfL -o classes/mysql.jar "$M"
echo "$(curl -sSfL "$M.sha1")  classes/mysql.jar" | sha1sum -c -
curl -sSfL -o classes/pg.jar https://repo1.maven.org/maven2/org/postgresql/postgresql/42.7.4/postgresql-42.7.4.jar
echo "$(curl -sSfL https://repo1.maven.org/maven2/org/postgresql/postgresql/42.7.4/postgresql-42.7.4.jar.sha1)  classes/pg.jar" | sha1sum -c -
JDK_HOME=/đường/dẫn/jdk ./matrix.sh mysql        # đủ kịch bản, khoảng 4 phút
JDK_HOME=/đường/dẫn/jdk ./matrix.sh pg
JDK_HOME=/đường/dẫn/jdk BENCH_PROFILE=quick BENCH_SECONDS=5 ./matrix.sh pg   # kiểm nhanh bộ đo
```

Hai driver đều tải từ Maven Central và kiểm SHA-1. Không chép driver từ thư mục `lib` của repo: trong clone chưa
chạy `git lfs pull`, file JAR ở đó chỉ là con trỏ Git LFS. Connector/J 8.0.21 tải về có SHA-256 trùng với file JAR mà
repo đang quản lý bằng LFS (`2f62d886…`).

Mỗi lần chạy, script:
- dựng một container CSDL `--network none` (4 CPU, 4 GB RAM), tên có kèm mã lần chạy để không đụng phiên khác;
- chạy bộ tạo tải trong container thứ hai dùng chung không gian mạng (3 CPU);
- xoá container và volume khi thoát, kể cả khi lỗi.

Không mở port, không dùng mạng ngoài. **Không chạy hai phiên đo song song trên cùng máy**: lần đo ngày 29/11 từng
bị nhiễm vì hai phiên dùng chung container.

## Kết quả và mã thoát

Mỗi dòng kết quả có:
- số giao dịch/giây và độ trễ p50/p95/p99/p99.9;
- `errors` và `invariant`: tổng thay đổi số dư bằng tổng sổ cái, số giao dịch thành công bằng số dòng sổ cái;
- số lần đồng bộ log:
  - PostgreSQL: `wal_syncs` = số fsync WAL. Từ PostgreSQL 18 lấy từ `pg_stat_io` (`object = 'wal'`), vì bản 18 đã
    bỏ cột `pg_stat_wal.wal_sync`; bản 17 trở về trước vẫn dùng `pg_stat_wal.wal_sync`;
  - MySQL: `redo_fsyncs` = `Innodb_os_log_fsyncs` (đếm chính xác fsync của redo log).
  - MySQL còn có `binlog_misc_ops` = `COUNT_MISC` của file binlog trong performance_schema. Bộ đếm này **gộp cả mở,
    đóng, seek và sync**, nên chỉ để tham khảo, không phải số fsync.
- `commits`: số giao dịch đã ghi sổ cái;
- kết luận `OK` hoặc `FAIL(...)`.

Script trả **mã khác 0** khi:
- thiếu schema, class hoặc driver;
- CSDL không khởi động được hoặc nạp schema lỗi;
- cấu hình không bền vững;
- một lượt không có kết quả, có lỗi, hoặc bất biến sai;
- không đọc được số liệu thống kê của CSDL, hoặc một lượt đếm được 0 commit;
- lượt tuần tự có số lần đồng bộ log ít hơn số commit, nghĩa là commit không được ghi bền từng lần.

## Kết quả

Script ghi vào `results/` (không commit). Số đo được chọn lọc ghi vào báo cáo sprint trong `docs/agile/sprints/`.
Số đo gốc ngày 29/11/2026 (MySQL 8.4 và PostgreSQL 17, máy dev 8 CPU, ổ NVMe phổ thông) nằm ở
`tests/wallet-db-bench/results/` của repo `game-vin-full`; ở bản script đó, cột `db_syncs` của MySQL cộng cả
`binlog_misc_ops`, nên không dùng cột đó để suy ra số fsync.
