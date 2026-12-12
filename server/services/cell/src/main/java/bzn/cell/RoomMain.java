package bzn.cell;

import bzn.cluster.node.NodeAgent;
import bzn.core.id.Uuid7;
import bzn.games.BauCua;
import bzn.games.MiniPoker;
import bzn.gateway.bus.RegionalProbe;
import bzn.journal.JdbcJournalStore;
import bzn.journal.JournalSchema;
import bzn.runtime.RuntimeNode;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import io.nats.client.Nats;
import io.nats.client.Options;
import java.security.SecureRandom;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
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

    static void run(boolean migrate) throws Exception {
        var source = WalletMain.database("BZN_ROOM_");
        List<Long> rooms = Arrays.stream(WalletMain.require("BZN_ROOM_IDS").split(",", -1))
                .map(String::strip).map(Long::parseLong).distinct().toList();
        if (rooms.stream().anyMatch(room -> room <= 0)) {
            throw new IllegalArgumentException("Mã phòng thử phải dương");
        }
        long bauCuaRoom = gameRoom("BAU_CUA_ID", rooms);
        long miniPokerRoom = gameRoom("MINI_POKER_ID", rooms);
        if (bauCuaRoom != 0 && bauCuaRoom == miniPokerRoom) {
            throw new IllegalArgumentException("Hai game cần mã phòng riêng");
        }
        if (migrate) {
            JournalSchema.migrate(source);
            ensurePartitions(source);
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
            ensurePartitions(pool);
            var journal = new JdbcJournalStore(pool);
            var commands = new WalletCommandClient(nats, walletRegion, IO_TIMEOUT);
            var sample = new RuntimeNode.RoomConfig(new RoundWallet(commands, game,
                    bet -> Uuid7.timestampMillis(bet.transferId()) + Duration.ofDays(1).toMillis()), null, null);
            SecureRandom random = new SecureRandom();
            var bauCua = new RuntimeNode.RoomConfig(new RoundWallet(commands, bauCuaRoom,
                    bet -> Math.addExact(bet.betClosesAt(), Duration.ofDays(1).plusSeconds(5).toMillis())),
                    new BauCua(Long.parseLong(System.getenv().getOrDefault("BZN_ROOM_BAU_CUA_BET_MS", "12000")),
                            random::nextInt), null, host -> {
                        try {
                            RoundRoomRoutes.publishRound(nats, host);
                        } catch (IllegalStateException e) {
                            // Gateway can read the committed room snapshot after reconnecting.
                            LOG.log(System.Logger.Level.WARNING, "Chưa gửi được trạng thái ván", e);
                        }
                    });
            var poker = new RuntimeNode.RoomConfig(new RoundWallet(commands, miniPokerRoom,
                    bet -> { throw new IllegalArgumentException("MiniPoker uses an atomic spin"); }),
                    null, new MiniPoker(random::nextInt));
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
                    id -> id == bauCuaRoom ? bauCua : id == miniPokerRoom ? poker : sample,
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

    private static long gameRoom(String name, List<Long> rooms) {
        long room = Long.parseLong(System.getenv().getOrDefault("BZN_ROOM_" + name, "0"));
        if (room != 0 && !rooms.contains(room)) {
            throw new IllegalArgumentException("Phòng game phải có trong BZN_ROOM_IDS");
        }
        return room;
    }
}
