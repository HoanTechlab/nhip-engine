package bzn.cell;

import bzn.cluster.node.NodeAgent;
import bzn.cluster.room.RoomHost;
import bzn.core.time.Clock;
import bzn.gateway.bus.RegionalProbe;
import bzn.journal.JdbcJournalStore;
import bzn.journal.JournalSchema;
import bzn.runtime.RuntimeNode;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import io.nats.client.Nats;
import io.nats.client.Options;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;

/** Chạy các phòng đã cấu hình, dùng journal chung qua các ô. */
final class RoomMain {

    private static final System.Logger LOG = System.getLogger(RoomMain.class.getName());
    private static final Duration IO_TIMEOUT = Duration.ofSeconds(3);

    private RoomMain() {
    }

    private static HikariDataSource pool(DataSource source, String name, int capacity) {
        var config = new HikariConfig();
        config.setDataSource(source);
        config.setPoolName(name);
        config.setMinimumIdle(0);
        config.setMaximumPoolSize(capacity);
        config.setConnectionTimeout(2_000);
        return new HikariDataSource(config);
    }

    static void run(boolean migrate) throws Exception {
        var source = WalletMain.database("BZN_ROOM_");
        var catalog = RoomCatalog.load(System.getenv());
        var rooms = catalog.rooms();
        if (migrate) {
            JournalSchema.migrate(source);
            ensurePartitions(source);
            if (System.getenv().containsKey("BZN_ROOM_BINDINGS")) {
                catalog.register(source);
            } else {
                rooms.forEach(new JdbcJournalStore(source)::createRoom);
            }
            return;
        }

        String node = WalletMain.require("BZN_ROOM_NODE") + "-" + UUID.randomUUID();
        String cell = WalletMain.require("BZN_ROOM_CELL");
        if (System.getenv().containsKey("BZN_ROOM_BINDINGS")) {
            catalog.verify(source);
        } else {
            WalletMain.require("BZN_ROOM_GAME");
            catalog.register(source);
        }
        String regionName = System.getenv().get("BZN_ROOM_REGION");
        if (regionName == null) {
            regionName = WalletMain.require("BZN_ROOM_WALLET_REGION");
        }
        var nats = Nats.connect(new Options.Builder()
                .servers(WalletMain.require("BZN_ROOM_NATS_URLS").split(","))
                .connectionName("bzn-room-" + node).maxReconnects(-1).connectionTimeout(IO_TIMEOUT).build());
        try (var pool = pool(source, "room", 12); var leases = pool(source, "room-lease", 1);
             var region = new RegionalProbe(nats, regionName)) {
            ensurePartitions(pool);
            var journal = new JdbcJournalStore(pool, catalog.pins(), leases);
            var commands = catalog.usesWallet() ? new WalletCommandClient(nats, regionName, IO_TIMEOUT) : null;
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
            try (var runtime = new RuntimeNode(new NodeAgent.Config(node, 8_000, 200), cell, journal,
                    id -> catalog.config(id, commands, host -> publish(nats, host)),
                    RoundRoomRoutes::reply, (from, room, reason) -> LOG.log(System.Logger.Level.INFO,
                    "Phòng {0} dừng trên {1} với trạng thái {2}", room, from, reason),
                    error -> LOG.log(System.Logger.Level.WARNING, "Lỗi runtime phòng", error), region, rooms)) {
                var routes = new ArrayList<AutoCloseable>();
                try {
                    var matches = catalog.matches();
                    routes.add(new LobbyRoutes(nats, pool, Clock.system(), matches));
                    var loop = new MatchLoop(pool, nats, matches, node, region, Clock.system());
                    routes.add(loop);
                    var tables = catalog.tables();
                    if (!tables.isEmpty()) routes.add(new DuelTable(pool, commands, tables));
                    routes.add(new RoomIngress(nats, journal, rooms, runtime, region, loop));
                    nats.flush(IO_TIMEOUT);
                    runtime.start();
                    System.out.printf("ROOM_NODE_READY rooms=%d%n", rooms.size());
                    while (!stop.await(1, TimeUnit.MINUTES)) {
                        try {
                            ensurePartitions(pool);
                        } catch (SQLException e) {
                            LOG.log(System.Logger.Level.WARNING, "Chưa tạo được phân vùng journal", e);
                        }
                    }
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

    private static void ensurePartitions(DataSource source) throws SQLException {
        try (var connection = source.getConnection(); var statement = connection.createStatement()) {
            statement.execute("SELECT bzn_journal_maintain()");
        }
    }

    private static void publish(io.nats.client.Connection nats, RoomHost host) {
        try {
            RoundRoomRoutes.publishState(nats, host);
        } catch (IllegalStateException e) {
            LOG.log(System.Logger.Level.WARNING, "Chưa gửi được trạng thái phòng", e);
        }
    }
}
