package bzn.cell;

import bzn.core.time.Clock;
import bzn.wallet.WalletSchema;
import bzn.wallet.api.AccountIds;
import bzn.wallet.pg.PgWalletService;
import bzn.wallet.pg.WalletJournal;
import bzn.wallet.pg.WalletTransfers;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import io.nats.client.Connection;
import io.nats.client.Nats;
import io.nats.client.Options;
import io.nats.client.api.StorageType;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.Duration;
import java.util.SortedSet;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.postgresql.ds.PGSimpleDataSource;

/** Ví PostgreSQL chạy ở tiến trình riêng, hỗ trợ phân công tự động và cấu hình tĩnh. */
public final class WalletMain {

    private static final int PLACEMENT_LOCK_NAMESPACE = 0x425a4e57;
    private static final int NODE_LOCK_NAMESPACE = 0x425a4e4e;
    private static final Duration NATS_TIMEOUT = Duration.ofSeconds(5);

    private WalletMain() {
    }

    public static void main(String[] args) throws Exception {
        if (args.length == 4 && "room-upgrade".equals(args[0])) {
            var db = database("BZN_ROOM_");
            var catalog = RoomCatalog.load(System.getenv());
            catalog.upgrade(db, Long.parseLong(args[1]), Integer.parseInt(args[2]), Long.parseLong(args[3]));
            return;
        }
        if (args.length == 1 && ("room".equals(args[0]) || "room-migrate".equals(args[0]))) {
            RoomMain.run("room-migrate".equals(args[0]));
            return;
        }
        if (args.length == 1 && "migrate".equals(args[0])) {
            WalletSchema.migrate(database("BZN_WALLET_"));
            return;
        }
        if (args.length == 2 && "journal".equals(args[0])) {
            var log = new WalletJournal(database("BZN_WALLET_"));
            switch (args[1]) {
                case "enable" -> log.enable();
                case "progress" -> { }
                case "project" -> log.project(128);
                case "follow" -> log.follow(() -> true);
                case "audit" -> System.out.println(log.audit());
                case "checkpoint" -> System.out.println(log.checkpoint());
                case "rewind" -> log.rewind();
                default -> throw new IllegalArgumentException("Lệnh nhật ký ví không hợp lệ");
            }
            var progress = log.progress();
            System.out.printf("WALLET_JOURNAL recorded=%d projected=%d checkpoint=%d backlog=%d%n",
                    progress.recorded(), progress.projected(), progress.checkpoint(), progress.backlog());
            return;
        }
        if (args.length == 1 && "maintain".equals(args[0])) {
            // Cho bản triển khai mà tài khoản của dịch vụ ví không được đổi cấu trúc bảng: chạy định kỳ bằng tài khoản migrate.
            var status = PgWalletService.maintainPartitions(database("BZN_WALLET_"));
            System.out.printf("WALLET_PARTITIONS created=%d covered_until=%s gaps=%d failed=%d%n", status.created(),
                    status.coveredUntil(), status.gaps(), status.failed());
            if (status.failed() > 0) {
                System.err.println("WALLET_PARTITIONS_PROBLEMS " + status.problems());
                System.exit(2);
            }
            return;
        }
        if (args.length != 0) {
            throw new IllegalArgumentException("Tham số được hỗ trợ là migrate, maintain, journal, room, room-migrate và room-upgrade");
        }
        String region = required("REGION");
        String partitionConfig = required("PARTITIONS");
        boolean managed = "auto".equals(partitionConfig);
        String nodeId = required("NODE") + (managed ? "-" + UUID.randomUUID() : "");
        WalletCommandRoutes.subject(region, nodeId); // kiểm địa chỉ trước khi nhận quyền ghi
        int[] parts = managed ? new int[0] : partitions(partitionConfig);
        int lanes = Integer.parseInt(setting("LANES", "4"));
        if (lanes < 1 || lanes > 32) {
            throw new IllegalArgumentException("Số làn ví phải thuộc 1..32");
        }
        String stream = required("BALANCES_STREAM");
        PGSimpleDataSource database = database("BZN_WALLET_");
        var poolConfig = new HikariConfig();
        poolConfig.setDataSource(database);
        poolConfig.setPoolName("wallet");
        poolConfig.setMinimumIdle(0);
        // Giữ chỗ cho quét, duyệt và điều khiển khi cả bàn lẫn chuyển tiền cùng chờ khoá.
        poolConfig.setMaximumPoolSize(lanes + Math.max(1, lanes / 4) + 6
                + EscrowRoutes.MAX_IN_FLIGHT + WalletTransfers.RECOVERY_WORKERS);
        poolConfig.setConnectionTimeout(3_000);
        var nats = Nats.connect(natsOptions(nodeId));
        try (var placement = database.getConnection();
             var pool = new HikariDataSource(poolConfig)) {
            var info = nats.jetStreamManagement().getStreamInfo(stream).getConfiguration();
            if (!info.getSubjects().contains("user.*.out") || info.getStorageType() != StorageType.File) {
                throw new IllegalArgumentException("Stream số dư cần ghi tệp cho subject user.*.out");
            }
            WalletPlacement.requireMode(placement, managed);
            if (!managed) {
                lockPlacement(placement, nodeId, parts);
            }
            serve(placement, pool, nats, region, nodeId, parts, lanes, stream, managed);
        } finally {
            nats.close();
        }
    }

    @SuppressWarnings("try") // Các bộ nhận tự đăng ký và giải phóng subscription trong vòng đời của ví.
    private static void serve(java.sql.Connection placement, HikariDataSource pool, Connection nats, String region,
                              String nodeId, int[] parts, int lanes, String stream, boolean managed) throws Exception {
        var settings = PgWalletService.Config.defaults(nodeId).withPartitions(parts).withLanes(lanes);
        long outboxPoll = Long.parseLong(setting("OUTBOX_POLL_MS", Long.toString(settings.outboxEveryMillis())));
        if (outboxPoll <= 0) {
            throw new IllegalArgumentException("Chu kỳ phát outbox phải dương");
        }
        settings = settings.withTiming(settings.expiryEveryMillis(), settings.applierEveryMillis(), outboxPoll);
        // Hook SIGTERM chờ bộ nhận và làn ghi đóng trước khi JVM thoát.
        var stop = new CountDownLatch(1);
        var closed = new CountDownLatch(1);
        Thread shutdown = Thread.ofPlatform().name("wallet-stop").unstarted(() -> {
            stop.countDown();
            try {
                closed.await(15, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        Runtime.getRuntime().addShutdownHook(shutdown);
        var membership = managed ? new WalletPlacement(placement, nodeId) : null;
        try (var wallet = new PgWalletService(pool, settings, Clock.system(),
                WalletBalanceRoutes.publisher(nats.jetStream(), stream),
                Boolean.parseBoolean(setting("RETAIN_BALANCE_EVENTS", "false")))
                .queueLimits(Integer.parseInt(setting("QUEUE_CAPACITY", "1024")),
                        Integer.parseInt(setting("QUEUE_RESERVED", "128")))
                .measureEvery(Integer.parseInt(setting("MEASURE_EVERY", "0")))) {
            if (managed) {
                wallet.startManaged();
            } else {
                wallet.start();
            }
            try (var commands = new WalletCommandRoutes(nats, region, nodeId, wallet);
                 var directory = new WalletOwnerRoutes(nats, region, pool, managed);
                 var players = new PlayerWalletRoutes(nats, region, wallet);
                 var balances = new WalletBalanceRoutes(nats, wallet);
                 var tables = new EscrowRoutes(nats, region, nodeId, wallet);
                 var transfers = new WalletTransfers(wallet).startRecovery();
                 var jackpots = new JackpotPublisher(nats, region, pool)) {
                nats.flush(NATS_TIMEOUT);
                if (managed) {
                    membership.tick(wallet);
                }
                System.out.printf("WALLET_READY node=%s partitions=%d%n", nodeId, wallet.ownedPartitions().length);
                run(placement, nats, stop, membership, wallet);
            }
        } finally {
            try {
                if (membership != null && placement.isValid(2)) {
                    membership.leave();
                }
            } finally {
                closed.countDown();
            }
        }
    }

    private static void run(java.sql.Connection placement, Connection nats, CountDownLatch stop,
                            WalletPlacement membership, PgWalletService wallet) throws Exception {
        long interval = membership == null ? 1_000 : WalletPlacement.REFRESH_MS;
        long lastReport = Clock.system().nanos();
        while (!stop.await(interval, TimeUnit.MILLISECONDS)) {
            long now = Clock.system().nanos();
            if (now - lastReport >= TimeUnit.MINUTES.toNanos(1)) {
                lastReport = now;
                System.out.println("WALLET_METRICS " + wallet.metrics());
                if (wallet.metrics().stages().count(bzn.wallet.pg.WalletStages.Stage.TOTAL) > 0) {
                    System.out.println("WALLET_STAGES " + wallet.metrics().stages());
                }
            }
            if (!placement.isValid(2)) {
                throw new IllegalStateException("Mất kết nối giữ phân vùng, cần khởi động lại tiến trình ví");
            }
            if (membership != null && nats.getStatus() == Connection.Status.CONNECTED) {
                try {
                    nats.flush(Duration.ofMillis(400));
                    membership.tick(wallet);
                } catch (TimeoutException e) {
                    // Hết hạn lease nếu không còn đường đến NATS vùng.
                }
            }
        }
    }

    private static Options natsOptions(String nodeId) {
        var options = new Options.Builder().servers(required("NATS_URLS").split(","))
                .connectionName("bzn-wallet-" + nodeId).connectionTimeout(NATS_TIMEOUT).maxReconnects(-1);
        String credentials = setting("NATS_CREDENTIALS_FILE", "");
        if (!credentials.isBlank()) {
            options.authHandler(Nats.credentials(credentials));
        }
        return options.build();
    }

    static PGSimpleDataSource database(String prefix) throws IOException {
        var db = new PGSimpleDataSource();
        db.setURL(require(prefix + "DB_URL"));
        db.setUser(require(prefix + "DB_USER"));
        Path secret = Path.of(require(prefix + "DB_PASSWORD_FILE"));
        if (!Files.isRegularFile(secret) || !PosixFilePermissions.fromString("rw-------")
                .containsAll(Files.getPosixFilePermissions(secret))) {
            throw new IllegalArgumentException("Tệp mật khẩu PostgreSQL cần quyền riêng");
        }
        db.setPassword(Files.readString(secret).strip());
        db.setTargetServerType("primary");
        db.setConnectTimeout(Integer.parseInt(System.getenv().getOrDefault(prefix + "DB_CONNECT_TIMEOUT_SECONDS", "3")));
        db.setSocketTimeout(8);
        return db;
    }

    private static void lockPlacement(java.sql.Connection conn, String nodeId, int[] parts) throws SQLException {
        // Mỗi phân vùng giữ advisory lock trên cùng một kết nối vật lý, tách khỏi pool.
        // Khoá chặn boot chồng cấu hình. Mỗi giao dịch vẫn kiểm epoch trong PostgreSQL.
        try (var statement = conn.prepareStatement("SELECT pg_try_advisory_lock(?, hashtext(?))")) {
            statement.setInt(1, NODE_LOCK_NAMESPACE);
            statement.setString(2, nodeId);
            requireLock(statement, "Mã tiến trình ví đã được sử dụng");
        }
        try (var statement = conn.prepareStatement("SELECT pg_try_advisory_lock(?, ?)")) {
            statement.setInt(1, PLACEMENT_LOCK_NAMESPACE);
            for (int part : parts) {
                statement.setInt(2, part);
                requireLock(statement, "Phân vùng ví đang được tiến trình khác giữ: " + part);
            }
        }
    }

    private static void requireLock(PreparedStatement statement, String error) throws SQLException {
        try (var result = statement.executeQuery()) {
            if (!result.next() || !result.getBoolean(1)) {
                throw new IllegalStateException(error);
            }
        }
    }

    static int[] partitions(String text) {
        SortedSet<Integer> result = new TreeSet<>();
        for (String entry : text.split(",", -1)) {
            String[] range = entry.strip().split("-", -1);
            if (range.length > 2) {
                throw new IllegalArgumentException("Khoảng phân vùng không hợp lệ");
            }
            int first = Integer.parseInt(range[0]);
            int last = range.length == 2 ? Integer.parseInt(range[1]) : first;
            if (first < 0 || first > last || last >= AccountIds.PARTITIONS) {
                throw new IllegalArgumentException("Phân vùng phải thuộc 0.." + (AccountIds.PARTITIONS - 1));
            }
            for (int i = first; i <= last; i++) {
                if (!result.add(i)) {
                    throw new IllegalArgumentException("Phân vùng bị lặp: " + i);
                }
            }
        }
        return result.stream().mapToInt(Integer::intValue).toArray();
    }

    private static String required(String name) {
        return require("BZN_WALLET_" + name);
    }

    static String require(String key) {
        String value = System.getenv().getOrDefault(key, "");
        if (value.isBlank()) {
            throw new IllegalArgumentException("Thiếu cấu hình " + key);
        }
        return value;
    }

    private static String setting(String name, String defaultValue) {
        return System.getenv().getOrDefault("BZN_WALLET_" + name, defaultValue);
    }
}
