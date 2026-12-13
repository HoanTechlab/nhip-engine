package bzn.wallet;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import bzn.core.id.Uuid7;
import bzn.core.id.Uuid7Generator;
import bzn.testkit.containers.BznContainers;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;
import org.postgresql.util.PSQLException;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * T-W0 (kế hoạch engine 1.0, mục 3): ví tự tạo trước phân vùng tháng trên PostgreSQL 18.7. Mỗi ca dùng một khoảng
 * tháng riêng, cách xa nhau, nên thứ tự chạy không ảnh hưởng kết quả.
 */
class WalletPartitionMaintenanceTest {

    private static final PostgreSQLContainer PG = BznContainers.postgres();
    private static final String[] TABLES = {"tx_registry", "ledger_entry", "action_registry", "outbox"};

    record Status(int created, Instant coveredUntil, int gaps, int failed, String problems) {
    }

    @BeforeAll
    static void start() throws SQLException {
        PG.start();
        PGSimpleDataSource ds = new PGSimpleDataSource();
        ds.setUrl(PG.getJdbcUrl());
        ds.setUser(PG.getUsername());
        ds.setPassword(PG.getPassword());
        WalletSchema.migrate(ds);
    }

    @AfterAll
    static void stop() {
        PG.stop();
    }

    private static Connection connect() throws SQLException {
        return DriverManager.getConnection(PG.getJdbcUrl(), PG.getUsername(), PG.getPassword());
    }

    private static Status maintain(Connection c, LocalDate today) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT created, covered_until, gaps, failed, problems FROM bzn_wallet_maintain(?)")) {
            ps.setObject(1, today);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return new Status(rs.getInt(1), rs.getObject(2, OffsetDateTime.class).toInstant(), rs.getInt(3),
                        rs.getInt(4), rs.getString(5));
            }
        }
    }

    private static Instant monthStart(YearMonth month) {
        return month.atDay(1).atStartOfDay(ZoneOffset.UTC).toInstant();
    }

    private static UUID idAt(String instant) {
        long ms = Instant.parse(instant).toEpochMilli();
        return new Uuid7Generator(() -> ms, new Random(ms)).next();
    }

    private static void insertTx(Connection c, UUID txId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO tx_registry (tx_id, partition_id, kind, state) VALUES (?, 7, 1, 1)")) {
            ps.setObject(1, txId);
            ps.executeUpdate();
        }
    }

    private static String partitionOf(Connection c, UUID txId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT tableoid::regclass::text FROM tx_registry WHERE tx_id = ?")) {
            ps.setObject(1, txId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    private static boolean attached(Connection c, YearMonth month) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT bzn_wallet_month_attached(?::timestamp)")) {
            ps.setString(1, month.atDay(1) + " 00:00");
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getBoolean(1);
            }
        }
    }

    /** Số phân vùng của bảng có cận dưới trong [from, to] (tính theo đầu tháng). */
    private static int partitions(Connection c, String table, YearMonth from, YearMonth to) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT count(*) FROM bzn_wallet_partition_bounds(?::regclass) b"
                + " WHERE b.lo >= ? AND b.lo <= ?")) {
            ps.setString(1, table);
            ps.setObject(2, Uuid7.lowerBound(monthStart(from).toEpochMilli()));
            ps.setObject(3, Uuid7.lowerBound(monthStart(to).toEpochMilli()));
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getInt(1);
            }
        }
    }

    private static String bound(YearMonth month) {
        return Uuid7.lowerBound(monthStart(month).toEpochMilli()).toString();
    }

    private static String attachSql(String table, String name, YearMonth month) {
        return "ALTER TABLE " + table + " ATTACH PARTITION " + name + " FOR VALUES FROM ('" + bound(month) + "') TO ('"
                + bound(month.plusMonths(1)) + "')";
    }

    private static UUID oldestOnline(Connection c) throws SQLException {
        try (Statement s = c.createStatement(); ResultSet rs = s.executeQuery("SELECT bzn_wallet_oldest_online()")) {
            rs.next();
            return rs.getObject(1, UUID.class);
        }
    }

    private static Instant coveredUntil(Connection c) throws SQLException {
        try (Statement s = c.createStatement();
             ResultSet rs = s.executeQuery("SELECT bzn_wallet_partitions_covered_until()")) {
            rs.next();
            return rs.getObject(1, OffsetDateTime.class).toInstant();
        }
    }

    @Test
    void migrationLeavesCurrentMonthPlusThreeAndNoGap() throws SQLException {
        YearMonth now = YearMonth.now(ZoneOffset.UTC);
        try (Connection c = connect(); Statement s = c.createStatement()) {
            assertThat(coveredUntil(c)).isAfterOrEqualTo(monthStart(now.plusMonths(4)));
            try (ResultSet rs = s.executeQuery("SELECT bzn_wallet_partition_gaps()")) {
                rs.next();
                assertThat(rs.getInt(1)).isZero();
            }
        }
    }

    @Test
    void uuidTimeRoundTripsTheLowerBound() throws SQLException {
        try (Connection c = connect(); Statement s = c.createStatement(); ResultSet rs = s.executeQuery(
                "SELECT bzn_uuid7_time(bzn_uuid7_lower_bound('2036-02-29T12:34:56.789Z'))")) {
            rs.next();
            assertThat(rs.getObject(1, OffsetDateTime.class).toInstant()).isEqualTo(Instant.parse("2036-02-29T12:34:56.789Z"));
        }
    }

    @Test
    void yearEndAndLeapFebruaryRouteToTheRightMonth() throws SQLException {
        try (Connection c = connect()) {
            Status first = maintain(c, LocalDate.parse("2035-12-15"));
            assertThat(first.created()).isEqualTo(5 * TABLES.length); // 11/2035 … 03/2036
            assertThat(first.failed()).isZero();
            assertThat(first.problems()).isNull();
            assertThat(first.coveredUntil()).isEqualTo(Instant.parse("2036-04-01T00:00:00Z"));
            Status again = maintain(c, LocalDate.parse("2035-12-15"));
            assertThat(again.created()).isZero();
            assertThat(again.coveredUntil()).isEqualTo(first.coveredUntil());
            for (String table : TABLES) {
                assertThat(partitions(c, table, YearMonth.of(2035, 11), YearMonth.of(2036, 3))).as(table).isEqualTo(5);
            }
            String[][] edges = {
                {"2035-12-31T23:59:59.999Z", "tx_registry_203512"},
                {"2036-01-01T00:00:00.000Z", "tx_registry_203601"},
                {"2036-02-29T23:59:59.999Z", "tx_registry_203602"},
                {"2036-03-01T00:00:00.000Z", "tx_registry_203603"},
                {"2036-03-31T23:59:59.999Z", "tx_registry_203603"},
            };
            for (String[] edge : edges) {
                UUID id = idAt(edge[0]);
                insertTx(c, id);
                assertThat(partitionOf(c, id)).as(edge[0]).isEqualTo(edge[1]);
            }
            assertThatThrownBy(() -> insertTx(c, idAt("2036-04-01T00:00:00.000Z")))
                    .isInstanceOf(PSQLException.class)
                    .extracting(e -> ((PSQLException) e).getSQLState()).isEqualTo("23514");
            // Bảng gắn sau vẫn có giá trị mặc định và đủ chỉ mục của bảng cha (khoá chính và chỉ mục chưa phát).
            try (Statement s = c.createStatement()) {
                s.execute("INSERT INTO outbox (event_id, partition_id, topic, payload) VALUES ('"
                        + idAt("2036-01-10T00:00:00Z") + "', 1, 'test', '\\x00')");
                try (ResultSet rs = s.executeQuery("SELECT count(*) FROM pg_indexes WHERE tablename = 'outbox_203601'")) {
                    rs.next();
                    assertThat(rs.getInt(1)).isEqualTo(2);
                }
            }
        }
    }

    @Test
    void longStopCreatesFromPreviousMonthAndReportsOlderGaps() throws SQLException {
        try (Connection c = connect()) {
            YearMonth end = YearMonth.from(coveredUntil(c).atZone(ZoneOffset.UTC));
            LocalDate today = end.plusMonths(5).atDay(10);
            Status s = maintain(c, today);
            assertThat(s.created()).isEqualTo(5 * TABLES.length); // tháng trước … tháng hiện tại + 3
            assertThat(s.coveredUntil()).isEqualTo(monthStart(end.plusMonths(9)));
            assertThat(s.gaps()).isEqualTo(4);
            // Không tự tạo bù tháng cũ: có thể là tháng đã chuyển ra kho (ADR-0009).
            for (int i = 0; i < 4; i++) {
                assertThat(attached(c, end.plusMonths(i))).isFalse();
            }
            // Người vận hành xác nhận rồi tạo bù bằng công cụ riêng.
            try (PreparedStatement ps = c.prepareStatement("SELECT bzn_wallet_ensure_partitions(?, 4)")) {
                ps.setObject(1, end.atDay(1));
                try (ResultSet rs = ps.executeQuery()) {
                    rs.next();
                    assertThat(rs.getInt(1)).isEqualTo(4 * TABLES.length);
                }
            }
            Status filled = maintain(c, today);
            assertThat(filled.created()).isZero();
            assertThat(filled.gaps()).isZero();
        }
    }

    @Test
    void concurrentMaintainersWaitAndCreateEachPartitionOnce() throws Exception {
        LocalDate today = LocalDate.parse("2040-06-10");
        try (Connection first = connect(); Connection second = connect()) {
            first.setAutoCommit(false);
            Status created = maintain(first, today);
            assertThat(created.created()).isEqualTo(5 * TABLES.length);
            CompletableFuture<Status> waiting = CompletableFuture.supplyAsync(() -> {
                try {
                    return maintain(second, today);
                } catch (SQLException e) {
                    throw new IllegalStateException(e);
                }
            });
            Thread.sleep(300);
            assertThat(waiting).isNotDone(); // chờ khoá tư vấn của lần bảo trì chưa commit
            first.commit();
            Status after = waiting.get(10, TimeUnit.SECONDS);
            assertThat(after.created()).isZero();
            assertThat(after.coveredUntil()).isEqualTo(Instant.parse("2040-10-01T00:00:00Z"));
            for (String table : TABLES) {
                assertThat(partitions(first, table, YearMonth.of(2040, 5), YearMonth.of(2040, 9))).as(table).isEqualTo(5);
            }
        }
    }

    @Test
    void detachedMonthIsReportedNotRecreatedAndDoesNotBlockOtherMonths() throws SQLException {
        try (Connection c = connect(); Statement s = c.createStatement()) {
            s.execute("SELECT bzn_wallet_ensure_partitions('2045-01-01', 1)");
            s.execute("ALTER TABLE tx_registry DETACH PARTITION tx_registry_204501");
            Status blocked = maintain(c, LocalDate.parse("2045-02-10"));
            assertThat(blocked.failed()).isEqualTo(1);
            assertThat(blocked.problems()).contains("tx_registry 2045-01").contains("tx_registry_204501");
            assertThat(attached(c, YearMonth.of(2045, 1))).isFalse(); // không tạo lại tháng có thể đã lưu trữ
            assertThat(blocked.created()).isEqualTo(4 * TABLES.length); // 02 … 05/2045 vẫn được tạo
            assertThat(blocked.coveredUntil()).isEqualTo(Instant.parse("2045-06-01T00:00:00Z"));
            s.execute(attachSql("tx_registry", "tx_registry_204501", YearMonth.of(2045, 1)));
            Status reopened = maintain(c, LocalDate.parse("2045-02-10"));
            assertThat(reopened.created()).isZero();
            assertThat(reopened.failed()).isZero();
            assertThat(reopened.problems()).isNull();
            assertThat(attached(c, YearMonth.of(2045, 1))).isTrue();
        }
    }

    @Test
    void oneBrokenTableMonthDoesNotStopTheCurrentMonth() throws SQLException {
        try (Connection c = connect(); Statement s = c.createStatement()) {
            s.execute("CREATE TABLE outbox_205504 (LIKE outbox)"); // bảng lạ trùng tên chuẩn, chưa gắn
            Status broken = maintain(c, LocalDate.parse("2055-03-10"));
            assertThat(broken.failed()).isEqualTo(1);
            assertThat(broken.problems()).contains("outbox 2055-04").contains("outbox_205504");
            assertThat(broken.created()).isEqualTo(5 * TABLES.length - 1); // 02 … 06/2055 trừ outbox 04/2055
            assertThat(broken.coveredUntil()).isEqualTo(Instant.parse("2055-04-01T00:00:00Z"));
            s.execute("DROP TABLE outbox_205504");
            Status fixed = maintain(c, LocalDate.parse("2055-03-10"));
            assertThat(fixed.failed()).isZero();
            assertThat(fixed.created()).isEqualTo(1);
            assertThat(fixed.coveredUntil()).isEqualTo(Instant.parse("2055-07-01T00:00:00Z"));
        }
    }

    @Test
    void archivedOldestMonthOfOneTableIsNeitherRecreatedNorAnError() throws SQLException {
        YearMonth prev = YearMonth.now(ZoneOffset.UTC).minusMonths(1);
        String name = "ledger_entry_" + prev.format(DateTimeFormatter.ofPattern("yyyyMM"));
        LocalDate today = LocalDate.now(ZoneOffset.UTC);
        try (Connection c = connect(); Statement s = c.createStatement()) {
            s.execute("ALTER TABLE ledger_entry DETACH PARTITION " + name); // lưu trữ lệch: tx_registry vẫn còn tháng này
            try {
                Status kept = maintain(c, today); // bảng đã tách còn giữ tên chuẩn
                assertThat(kept.failed()).isZero();
                assertThat(kept.created()).isZero();
                s.execute("ALTER TABLE " + name + " RENAME TO ledger_entry_archived");
                Status moved = maintain(c, today); // bảng đã chuyển đi nơi khác
                assertThat(moved.failed()).isZero();
                assertThat(moved.created()).isZero();
                assertThat(partitions(c, "ledger_entry", prev, prev)).isZero();
            } finally {
                s.execute("DO $$ BEGIN IF to_regclass('ledger_entry_archived') IS NOT NULL THEN"
                        + " ALTER TABLE ledger_entry_archived RENAME TO " + name + "; END IF; END $$");
                s.execute(attachSql("ledger_entry", name, prev));
            }
        }
    }

    @Test
    void oldestOnlineSkipsAPartitionBeingDetachedConcurrently() throws Exception {
        try (Connection c = connect(); Statement s = c.createStatement()) {
            s.execute("SELECT bzn_wallet_ensure_partitions('2020-01-01', 1)"); // tháng cũ nhất, chỉ cho ca này
            try {
                assertThat(oldestOnline(c)).isEqualTo(UUID.fromString(bound(YearMonth.of(2020, 1))));
                UUID next;
                try (Connection reader = connect(); Connection detacher = connect()) {
                    reader.setAutoCommit(false);
                    try (Statement r = reader.createStatement()) {
                        r.executeQuery("SELECT count(*) FROM tx_registry").close(); // giữ snapshot cũ: tách phải chờ
                    }
                    CompletableFuture<Void> detach = CompletableFuture.runAsync(() -> {
                        try (Statement d = detacher.createStatement()) {
                            d.execute("ALTER TABLE tx_registry DETACH PARTITION tx_registry_202001 CONCURRENTLY");
                        } catch (SQLException e) {
                            throw new IllegalStateException(e);
                        }
                    });
                    try {
                        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
                        while (!detachPending(c, "tx_registry_202001")) {
                            assertThat(System.nanoTime()).as("chờ cờ tách dở").isLessThan(deadline);
                            Thread.sleep(20);
                        }
                        assertThat(detach).isNotDone();
                        next = oldestOnline(c);
                    } finally {
                        reader.commit();
                    }
                    detach.get(10, TimeUnit.SECONDS);
                }
                assertThat(next).isNotNull().isGreaterThan(UUID.fromString(bound(YearMonth.of(2020, 2))));
            } finally {
                s.execute("DO $$ BEGIN IF to_regclass('tx_registry_202001') IS NOT NULL THEN"
                        + " DROP TABLE tx_registry_202001; END IF; END $$");
                for (String table : new String[] {"ledger_entry", "action_registry", "outbox"}) {
                    s.execute("DROP TABLE " + table + "_202001");
                }
            }
        }
    }

    private static boolean detachPending(Connection c, String partition) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT inhdetachpending FROM pg_inherits WHERE inhrelid = to_regclass(?)")) {
            ps.setString(1, partition);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && rs.getBoolean(1);
            }
        }
    }

    @Test
    void attachDoesNotWaitForOpenMoneyWrites() throws Exception {
        try (Connection writer = connect(); Connection maintainer = connect(); Connection blocked = connect()) {
            writer.setAutoCommit(false);
            insertTx(writer, Uuid7Generator.system().next()); // giữ ROW EXCLUSIVE trên tx_registry, chưa commit
            CompletableFuture<Status> run = CompletableFuture.supplyAsync(() -> {
                try {
                    return maintain(maintainer, LocalDate.parse("2050-03-10"));
                } catch (SQLException e) {
                    throw new IllegalStateException(e);
                }
            });
            assertThat(run.get(3, TimeUnit.SECONDS).created()).isEqualTo(5 * TABLES.length);
            // Cách cũ (CREATE TABLE ... PARTITION OF) phải chờ mọi transaction đang ghi.
            try (Statement s = blocked.createStatement()) {
                s.execute("SET lock_timeout = '300ms'");
                assertThatThrownBy(() -> s.execute("CREATE TABLE tx_registry_old_way PARTITION OF tx_registry FOR VALUES"
                        + " FROM ('" + Uuid7.lowerBound(monthStart(YearMonth.of(2051, 1)).toEpochMilli()) + "') TO ('"
                        + Uuid7.lowerBound(monthStart(YearMonth.of(2051, 2)).toEpochMilli()) + "')"))
                        .isInstanceOf(PSQLException.class)
                        .extracting(e -> ((PSQLException) e).getSQLState()).isEqualTo("55P03");
            }
            writer.rollback();
        }
    }
}
