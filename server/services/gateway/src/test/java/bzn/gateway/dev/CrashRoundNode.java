package bzn.gateway.dev;

import bzn.cell.RoundRoomRoutes;
import bzn.cluster.node.NodeAgent;
import bzn.cluster.room.BetIntent;
import bzn.cluster.room.BetRoomCodec;
import bzn.cluster.room.ExcludeDecision;
import bzn.cluster.room.HoldOutcome;
import bzn.cluster.room.Journaled;
import bzn.journal.JdbcJournalStore;
import bzn.runtime.RuntimeNode;
import bzn.runtime.WalletPort;
import io.nats.client.Connection;
import io.nats.client.Nats;
import io.nats.client.impl.Headers;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.postgresql.ds.PGSimpleDataSource;

/** Tiến trình thử nghiệm lấy ví từ bộ điều khiển để cắt chính xác ở điểm commit. */
public final class CrashRoundNode {

    public static final long LEASE_MS = 8_000;
    public static final String TEST_WALLET_HOLD = "test.crash-round.hold";
    public static final String NODE_HEADER = "node";

    private CrashRoundNode() { }

    @SuppressWarnings("try") // Giữ subscription sống cùng runtime trong JVM con.
    public static void main(String[] args) throws Exception {
        var ds = new PGSimpleDataSource();
        ds.setURL(System.getenv("BZN_DRILL_JOURNAL_URL"));
        ds.setUser(System.getenv("BZN_DRILL_JOURNAL_USER"));
        ds.setPassword(System.getenv("BZN_DRILL_JOURNAL_PASSWORD"));
        ds.setConnectTimeout(2);
        ds.setSocketTimeout(2);
        String nodeId = args[0];
        var journal = new JdbcJournalStore(ds);
        var nats = Nats.connect(args[1]);
        try (var runtime = new RuntimeNode(new NodeAgent.Config(nodeId, LEASE_MS, 150), "crash-test", journal,
                wallet(nats, nodeId), RoundRoomRoutes::reply, (node, room, phase) -> { }, Throwable::printStackTrace);
                var routes = RoundRoomRoutes.forNode(nats, journal, Long.parseLong(args[2]), runtime)) {
            nats.flush(Duration.ofSeconds(5));
            runtime.start();
            new CountDownLatch(1).await();
        } finally {
            nats.close();
        }
    }

    private static WalletPort wallet(Connection nats, String node) {
        return new WalletPort() {
            @Override
            public HoldOutcome hold(Journaled<BetIntent> intent) {
                var payload = BetRoomCodec.intent(intent.value().actionId(), intent.value()).payload();
                try {
                    var reply = nats.requestWithTimeout(TEST_WALLET_HOLD, new Headers().add(NODE_HEADER, node),
                            payload, Duration.ofSeconds(12)).get(13, TimeUnit.SECONDS);
                    return HoldOutcome.valueOf(new String(reply.getData(), StandardCharsets.US_ASCII));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return HoldOutcome.UNKNOWN;
                } catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException e) {
                    return HoldOutcome.UNKNOWN;
                }
            }

            @Override
            public boolean cancel(Journaled<ExcludeDecision> decision) {
                throw new IllegalStateException("Kịch bản chỉ giữ tiền ở ván còn mở");
            }
        };
    }
}
