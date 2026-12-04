package bzn.journal;

import static org.assertj.core.api.Assertions.assertThat;

import bzn.testkit.containers.BznContainers;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** Schema journal trên PostgreSQL 18.7: rào ghi ở mức DB và journal qua nửa đêm (nền cho T-S1-1/2/5). */
class JournalSchemaTest {

    private static final PostgreSQLContainer PG = BznContainers.postgres();

    @BeforeAll
    static void start() {
        PG.start();
        PGSimpleDataSource ds = new PGSimpleDataSource();
        ds.setUrl(PG.getJdbcUrl());
        ds.setUser(PG.getUsername());
        ds.setPassword(PG.getPassword());
        JournalSchema.migrate(ds);
    }

    @AfterAll
    static void stop() {
        PG.stop();
    }

    private static Connection connect() throws SQLException {
        return DriverManager.getConnection(PG.getJdbcUrl(), PG.getUsername(), PG.getPassword());
    }

    private static Long fence(Connection c, long room, String node, long seen) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT bzn_room_fence(?, ?, ?)")) {
            ps.setLong(1, room);
            ps.setString(2, node);
            ps.setLong(3, seen);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                long v = rs.getLong(1);
                return rs.wasNull() ? null : v;
            }
        }
    }

    private static Long append(Connection c, long room, long epoch, long expectedSeq, String payload)
            throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT bzn_journal_append(?, ?, ?, gen_random_uuid(), 1::smallint, ?)")) {
            ps.setLong(1, room);
            ps.setLong(2, epoch);
            ps.setLong(3, expectedSeq);
            ps.setBytes(4, payload.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                long v = rs.getLong(1);
                return rs.wasNull() ? null : v;
            }
        }
    }

    @Test
    void migrationCreatesPartitionsAroundToday() throws SQLException {
        try (Connection c = connect(); Statement s = c.createStatement();
             ResultSet rs = s.executeQuery("SELECT count(*) FROM pg_inherits WHERE inhparent = 'room_journal'::regclass")) {
            rs.next();
            assertThat(rs.getInt(1)).isGreaterThanOrEqualTo(9);
        }
    }

    @Test
    void sequenceStaysContinuousAcrossMidnight() throws SQLException {
        long room = 5001;
        try (Connection c = connect(); Statement s = c.createStatement()) {
            s.execute("SELECT bzn_journal_ensure_partitions('2026-12-31', 2)");
            long epoch = fence(c, room, "node-a", 0);
            assertThat(epoch).isEqualTo(1);
            s.execute("SET bzn.today_override = '2026-12-31'");
            for (long seq = 0; seq < 5; seq++) {
                assertThat(append(c, room, epoch, seq, "e" + seq)).isEqualTo(seq + 1);
            }
            s.execute("SET bzn.today_override = '2027-01-01'");
            for (long seq = 5; seq < 10; seq++) {
                assertThat(append(c, room, epoch, seq, "e" + seq)).isEqualTo(seq + 1);
            }
            s.execute("RESET bzn.today_override");
            List<Long> seqs = new ArrayList<>();
            List<String> partitions = new ArrayList<>();
            try (ResultSet rs = s.executeQuery("SELECT seq, tableoid::regclass::text FROM room_journal WHERE room_id = "
                    + room + " ORDER BY seq")) {
                while (rs.next()) {
                    seqs.add(rs.getLong(1));
                    partitions.add(rs.getString(2));
                }
            }
            assertThat(seqs).containsExactly(1L, 2L, 3L, 4L, 5L, 6L, 7L, 8L, 9L, 10L);
            assertThat(partitions).containsOnly("room_journal_20261231", "room_journal_20270101");
            // Ghi lại một seq đã có (ví dụ chủ cũ thử lại) bị từ chối bởi room_head, không phụ thuộc ngày.
            assertThat(append(c, room, epoch, 4, "dup")).isNull();
        }
    }

    @Test
    void oldOwnerCannotWriteAfterFenceAndNewOwnerSeesEverythingCommittedBefore() throws Exception {
        long room = 5002;
        try (Connection a = connect(); Connection b = connect()) {
            long epochA = fence(a, room, "node-a", 0);
            assertThat(append(a, room, epochA, 0, "a1")).isEqualTo(1);

            // A đang ghi (giữ khoá dòng room_head) đúng lúc B rào: B phải chờ A commit, rồi thấy bản ghi của A.
            a.setAutoCommit(false);
            assertThat(append(a, room, epochA, 1, "a2-in-flight")).isEqualTo(2);
            CompletableFuture<Long> fenceB = CompletableFuture.supplyAsync(() -> {
                try {
                    return fence(b, room, "node-b", epochA);
                } catch (SQLException e) {
                    throw new IllegalStateException(e);
                }
            });
            Thread.sleep(300);
            assertThat(fenceB).isNotDone();
            a.commit();
            a.setAutoCommit(true);
            long epochB = fenceB.get(10, TimeUnit.SECONDS);
            assertThat(epochB).isEqualTo(epochA + 1);

            // Phục hồi SAU khi rào: thấy đủ cả bản ghi đang dở của A.
            try (Statement s = b.createStatement();
                 ResultSet rs = s.executeQuery("SELECT max(seq) FROM room_journal WHERE room_id = " + room)) {
                rs.next();
                assertThat(rs.getLong(1)).isEqualTo(2);
            }
            // Mọi lần ghi của chủ cũ sau rào đều bị từ chối, trước cả khi chủ mới ghi gì.
            assertThat(append(a, room, epochA, 2, "a3-stale")).isNull();
            // Rào lần hai với thế hệ cũ cũng không được.
            assertThat(fence(a, room, "node-a", epochA)).isNull();
            assertThat(append(b, room, epochB, 2, "b1")).isEqualTo(3);
        }
    }
}
