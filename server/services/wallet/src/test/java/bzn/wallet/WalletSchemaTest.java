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
import java.util.Random;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;
import org.postgresql.util.PSQLException;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** Schema ví trên PostgreSQL 18.7: sổ chống trùng phân vùng theo UUIDv7 (nền cho T-S3-5), ràng buộc số dư. */
class WalletSchemaTest {

    private static final PostgreSQLContainer PG = BznContainers.postgres();

    @BeforeAll
    static void start() throws SQLException {
        PG.start();
        PGSimpleDataSource ds = new PGSimpleDataSource();
        ds.setUrl(PG.getJdbcUrl());
        ds.setUser(PG.getUsername());
        ds.setPassword(PG.getPassword());
        WalletSchema.migrate(ds);
        try (Connection c = connect(); Statement s = c.createStatement()) {
            s.execute("SELECT bzn_wallet_ensure_partitions('2026-11-01', 2)");
        }
    }

    @AfterAll
    static void stop() {
        PG.stop();
    }

    private static Connection connect() throws SQLException {
        return DriverManager.getConnection(PG.getJdbcUrl(), PG.getUsername(), PG.getPassword());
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

    @Test
    void createsAllLogicalPartitionHeads() throws SQLException {
        try (Connection c = connect(); Statement s = c.createStatement();
             ResultSet rs = s.executeQuery("SELECT count(*), min(partition_id), max(partition_id) FROM partition_head")) {
            rs.next();
            assertThat(rs.getInt(1)).isEqualTo(1024);
            assertThat(rs.getInt(2)).isZero();
            assertThat(rs.getInt(3)).isEqualTo(1023);
        }
    }

    @Test
    void retryInTheNextMonthIsStillADuplicate() throws SQLException {
        UUID lastMsOfNovember = idAt("2026-11-30T23:59:59.999Z");
        try (Connection c = connect()) {
            insertTx(c, lastMsOfNovember);
            assertThat(partitionOf(c, lastMsOfNovember)).isEqualTo("tx_registry_202611");
            // Gửi lại vào tháng 12: mã vẫn mang thời gian tháng 11, nên rơi đúng phân vùng cũ và vi phạm khoá chính.
            assertThatThrownBy(() -> insertTx(c, lastMsOfNovember))
                    .isInstanceOf(PSQLException.class)
                    .extracting(e -> ((PSQLException) e).getSQLState()).isEqualTo("23505");
            // Mã dẫn xuất (mã thưởng) nằm cùng phân vùng với mã gốc.
            UUID win = Uuid7.derive(lastMsOfNovember, "win");
            insertTx(c, win);
            assertThat(partitionOf(c, win)).isEqualTo("tx_registry_202611");
            UUID firstMsOfDecember = idAt("2026-12-01T00:00:00.000Z");
            insertTx(c, firstMsOfDecember);
            assertThat(partitionOf(c, firstMsOfDecember)).isEqualTo("tx_registry_202612");
        }
    }

    @Test
    void idsOlderThanTheOnlineWindowAreRejectedNotExecuted() throws SQLException {
        UUID ancient = idAt("2020-01-15T00:00:00Z");
        try (Connection c = connect()) {
            assertThatThrownBy(() -> insertTx(c, ancient))
                    .isInstanceOf(PSQLException.class)
                    .extracting(e -> ((PSQLException) e).getSQLState()).isEqualTo("23514");
            try (Statement s = c.createStatement();
                 ResultSet rs = s.executeQuery("SELECT bzn_wallet_oldest_online()")) {
                rs.next();
                // Phân vùng cũ nhất là tháng 11/2026 (test tạo); dịch vụ ví so mã với mốc này để trả TX_EXPIRED.
                UUID oldest = (UUID) rs.getObject(1);
                assertThat(oldest).isEqualTo(Uuid7.lowerBound(Instant.parse("2026-11-01T00:00:00Z").toEpochMilli()));
                assertThat(ancient.compareTo(oldest)).isNegative();
            }
        }
    }

    @Test
    void lowerBoundMatchesJava() throws SQLException {
        long ms = Instant.parse("2026-12-01T00:00:00Z").toEpochMilli();
        try (Connection c = connect(); Statement s = c.createStatement();
             ResultSet rs = s.executeQuery("SELECT bzn_uuid7_lower_bound('2026-12-01T00:00:00Z')")) {
            rs.next();
            assertThat(rs.getObject(1)).isEqualTo(Uuid7.lowerBound(ms));
        }
    }

    @Test
    void playerBalanceCannotGoNegativeButHouseAggregateCan() throws SQLException {
        try (Connection c = connect(); Statement s = c.createStatement()) {
            s.execute("INSERT INTO account (account_id, kind, owner_ref, currency, partition_id, aggregate) VALUES "
                    + "('" + idAt("2026-12-01T00:00:01Z") + "', 1, 'player:1', 1, 1, false)");
            assertThatThrownBy(() -> s.execute("UPDATE account SET available = -1 WHERE owner_ref = 'player:1'"))
                    .isInstanceOf(PSQLException.class)
                    .extracting(e -> ((PSQLException) e).getSQLState()).isEqualTo("23514");
            s.execute("INSERT INTO account (account_id, kind, owner_ref, currency, partition_id, aggregate, "
                    + "allow_negative) VALUES ('" + idAt("2026-12-01T00:00:02Z") + "', 2, 'house:baucua', 1, 2, true, true)");
            s.execute("UPDATE account SET available = -500 WHERE owner_ref = 'house:baucua'");
            // Tài khoản người chơi không được là tài khoản cộng dồn.
            assertThatThrownBy(() -> s.execute("INSERT INTO account (account_id, kind, owner_ref, currency, "
                    + "partition_id, aggregate) VALUES ('" + idAt("2026-12-01T00:00:03Z") + "', 1, 'player:2', 1, 3, true)"))
                    .isInstanceOf(PSQLException.class);
        }
    }
}
