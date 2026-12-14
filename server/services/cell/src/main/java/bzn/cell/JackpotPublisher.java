package bzn.cell;

import bzn.gateway.bus.Subjects;
import bzn.protocol.client.v1alpha1.JackpotBalance;
import bzn.protocol.client.v1alpha1.JackpotSnapshot;
import io.nats.client.Connection;
import java.sql.SQLException;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;

/** Chỉ lấy số dư đã áp dụng. Mỗi ảnh thay thế toàn bộ ảnh trước. */
public final class JackpotPublisher implements AutoCloseable {
    private static final System.Logger LOG = System.getLogger(JackpotPublisher.class.getName());
    private static final String SAMPLE = """
            WITH tick AS (
                INSERT INTO jackpot_sample(region, sampled_at) VALUES (?, statement_timestamp())
                ON CONFLICT(region) DO UPDATE SET sampled_at=EXCLUDED.sampled_at
                 WHERE jackpot_sample.sampled_at <= EXCLUDED.sampled_at - interval '900 milliseconds'
                RETURNING (extract(epoch FROM sampled_at)*1000)::bigint AS ms
            )
            SELECT ms,game_id,stake,pot_id,currency,available,epoch,version FROM tick
            CROSS JOIN wallet_jackpot_balance ORDER BY game_id,stake,currency LIMIT 513
            """;

    private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().daemon().name("wallet-pots").factory());

    public JackpotPublisher(Connection nats, String region, DataSource pool) {
        String subject = Subjects.jackpots(region);
        timer.scheduleAtFixedRate(() -> {
            if (nats.getStatus() != Connection.Status.CONNECTED) return;
            try {
                var snapshot = read(pool, region);
                if (snapshot.getPotsCount() != 0) nats.publish(subject, snapshot.toByteArray());
            } catch (SQLException | RuntimeException e) {
                if (!timer.isShutdown()) LOG.log(System.Logger.Level.WARNING, "Không phát được số hũ", e);
            }
        }, 0, 1, TimeUnit.SECONDS);
    }

    static JackpotSnapshot read(DataSource pool, String region) throws SQLException {
        var snapshot = JackpotSnapshot.newBuilder();
        try (var conn = pool.getConnection(); var sample = conn.prepareStatement(SAMPLE)) {
            sample.setString(1, region);
            sample.setQueryTimeout(2);
            try (var rs = sample.executeQuery()) {
                while (rs.next()) {
                    if (snapshot.getPotsCount() >= 512) throw new SQLException("Vượt giới hạn 512 hũ mỗi ảnh");
                    snapshot.setServerTimeMs(rs.getLong(1)).addPots(JackpotBalance.newBuilder()
                            .setGameId(rs.getLong(2)).setStake(rs.getLong(3)).setJackpotId(rs.getLong(4))
                            .setCurrencyValue(rs.getInt(5)).setAmount(rs.getLong(6))
                            .setEpoch(rs.getLong(7)).setVersion(rs.getLong(8)));
                }
            }
        }
        return snapshot.build();
    }

    @Override
    public void close() {
        timer.shutdownNow();
    }
}
