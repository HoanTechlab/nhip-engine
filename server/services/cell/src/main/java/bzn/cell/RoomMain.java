package bzn.cell;

import bzn.cluster.node.NodeAgent;
import bzn.core.id.Uuid7;
import bzn.gateway.bus.RegionalProbe;
import bzn.journal.JdbcJournalStore;
import bzn.journal.JournalSchema;
import bzn.runtime.RuntimeNode;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import io.nats.client.Nats;
import io.nats.client.Options;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Chạy các phòng cược mẫu của cùng một nhóm phân công, với journal dùng chung qua các ô. */
final class RoomMain {

    private static final System.Logger LOG = System.getLogger(RoomMain.class.getName());
    private static final Duration IO_TIMEOUT = Duration.ofSeconds(3);

    private RoomMain() {
    }

    static void run(boolean migrate) throws Exception {
        var source = WalletMain.database("BZN_ROOM_");
        List<Long> rooms = Arrays.stream(WalletMain.require("BZN_ROOM_IDS").split(",", -1))
                .map(String::strip).map(Long::parseLong).distinct().toList();
        if (rooms.stream().anyMatch(room -> room <= 0)) {
            throw new IllegalArgumentException("Mã phòng thử phải dương");
        }
        if (migrate) {
            JournalSchema.migrate(source);
            var journal = new JdbcJournalStore(source);
            rooms.forEach(journal::createRoom);
            return;
        }

        var poolConfig = new HikariConfig();
        poolConfig.setDataSource(source);
        poolConfig.setPoolName("room");
        poolConfig.setMinimumIdle(0);
        poolConfig.setMaximumPoolSize(12);
        poolConfig.setConnectionTimeout(2_000);
        String node = WalletMain.require("BZN_ROOM_NODE") + "-" + UUID.randomUUID();
        String cell = WalletMain.require("BZN_ROOM_CELL");
        long game = Long.parseLong(WalletMain.require("BZN_ROOM_GAME"));
        var nats = Nats.connect(new Options.Builder()
                .servers(WalletMain.require("BZN_ROOM_NATS_URLS").split(","))
                .connectionName("bzn-room-" + node).maxReconnects(-1).connectionTimeout(IO_TIMEOUT).build());
        String walletRegion = WalletMain.require("BZN_ROOM_WALLET_REGION");
        try (var pool = new HikariDataSource(poolConfig); var region = new RegionalProbe(nats, walletRegion)) {
            var journal = new JdbcJournalStore(pool);
            var commands = new WalletCommandClient(nats, walletRegion, IO_TIMEOUT);
            var port = new RoundWallet(commands, game,
                    bet -> Uuid7.timestampMillis(bet.transferId()) + Duration.ofDays(1).toMillis());
            var stop = new CountDownLatch(1);
            var closed = new CountDownLatch(1);
            Runtime.getRuntime().addShutdownHook(Thread.ofPlatform().name("room-stop").unstarted(() -> {
                stop.countDown();
                try {
                    closed.await(8, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }));
            try (var runtime = new RuntimeNode(new NodeAgent.Config(node, 8_000, 200), cell, journal, port,
                    RoundRoomRoutes::reply, (from, room, reason) -> LOG.log(System.Logger.Level.INFO,
                    "Phòng {0} dừng trên {1} với trạng thái {2}", room, from, reason),
                    error -> LOG.log(System.Logger.Level.WARNING, "Lỗi runtime phòng", error), region)) {
                var routes = new ArrayList<AutoCloseable>();
                try {
                    for (long room : rooms) {
                        routes.add(new RoundRoomRouter(nats, journal, room, region));
                        routes.add(RoundRoomRoutes.forNode(nats, journal, room, runtime));
                    }
                    nats.flush(IO_TIMEOUT);
                    runtime.start();
                    System.out.printf("ROOM_NODE_READY rooms=%d%n", rooms.size());
                    stop.await();
                } finally {
                    for (var route : routes.reversed()) {
                        route.close();
                    }
                }
            } finally {
                closed.countDown();
            }
        } finally {
            nats.close();
        }
    }
}
