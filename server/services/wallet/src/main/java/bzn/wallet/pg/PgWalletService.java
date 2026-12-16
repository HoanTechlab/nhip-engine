package bzn.wallet.pg;

import bzn.core.id.Uuid7;
import bzn.core.time.Clock;
import bzn.wallet.api.AccountIds;
import bzn.wallet.api.Balance;
import bzn.wallet.api.WalletRequest;
import bzn.wallet.api.WalletResult;
import bzn.wallet.api.WalletService;
import bzn.wallet.api.WalletStatus;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLongArray;
import java.util.logging.Level;
import java.util.logging.Logger;
import javax.sql.DataSource;

/**
 * Wallet Service trên PostgreSQL 18.7 (nguyên mẫu S3; kế hoạch 5.1–5.3, 5.6).
 * <ul>
 *   <li>Chủ phân vùng: lúc khởi động rào các phân vùng được giao ({@code bzn_wallet_fence}); mỗi lô kiểm epoch.</li>
 *   <li>Làn: phân vùng {@code p} thuộc làn {@code p mod lanes}; mỗi làn một kết nối, xử lý tuần tự, gom commit.</li>
 *   <li>Bộ áp dụng tài khoản cộng dồn, quét hết hạn (trong làn), chuyển outbox: chạy nền trên luồng ảo.</li>
 * </ul>
 */
public final class PgWalletService implements WalletService {

    private static final Logger LOG = Logger.getLogger(PgWalletService.class.getName());

    /**
     * @param partitions      phân vùng node này nhận (rỗng = cả 1.024)
     * @param lingerMicros    chờ thêm sau lệnh đầu của lô để gom (0 = gom tự nhiên những gì đang chờ)
     * @param expiryEveryMillis chu kỳ quét khoản giữ. 0 dùng mặc định, không tắt hoàn tiền khi hết hạn.
     * @param applierEveryMillis chu kỳ bộ áp dụng tài khoản cộng dồn (0 = tắt)
     * @param outboxEveryMillis  chu kỳ chuyển outbox khi rỗng (0 = tắt)
     */
    public record Config(String node, int lanes, int maxBatch, long lingerMicros, int[] partitions,
                         long expiryEveryMillis, long applierEveryMillis, long outboxEveryMillis) {

        private static final long DEFAULT_EXPIRY_MS = 100;

        public Config {
            // Lane dùng cùng chu kỳ để ngủ khi rảnh. poll(0) chiếm luồng chạy sau khi mất phân vùng cuối.
            if (expiryEveryMillis < 0) throw new IllegalArgumentException("Chu kỳ quét hết hạn không được âm");
            if (expiryEveryMillis == 0) expiryEveryMillis = DEFAULT_EXPIRY_MS;
        }

        public static Config defaults(String node) {
            return new Config(node, 16, 64, 0, new int[0], DEFAULT_EXPIRY_MS, 100, 50);
        }

        public Config withLanes(int n) {
            return new Config(node, n, maxBatch, lingerMicros, partitions, expiryEveryMillis, applierEveryMillis,
                    outboxEveryMillis);
        }

        public Config withPartitions(int... p) {
            return new Config(node, lanes, maxBatch, lingerMicros, p, expiryEveryMillis, applierEveryMillis,
                    outboxEveryMillis);
        }

        public Config withTiming(long expiryMs, long applierMs, long outboxMs) {
            return new Config(node, lanes, maxBatch, lingerMicros, partitions, expiryMs, applierMs, outboxMs);
        }

        public Config withBatching(int max, long linger) {
            return new Config(node, lanes, max, linger, partitions, expiryEveryMillis, applierEveryMillis,
                    outboxEveryMillis);
        }
    }

    /**
     * Kết quả một lần bảo trì phân vùng tháng: số bảng vừa tạo, mốc hết phân vùng liên tục, số tháng cũ còn hổng, số
     * cặp bảng–tháng không gắn được và mô tả lỗi của chúng ({@code null} nếu không có).
     */
    public record PartitionStatus(int created, Instant coveredUntil, int gaps, int failed, String problems) {
    }

    /**
     * Bảo trì phân vùng (W0a) mỗi giờ; khi lệnh thiếu phân vùng thì chạy sớm nhưng không quá một lần mỗi 10 giây. Lỗi
     * liên tiếp (thường là thiếu quyền đổi cấu trúc bảng) giãn nhịp gấp đôi mỗi lần, tối đa một giờ.
     */
    static final long PARTITION_EVERY_MILLIS = TimeUnit.HOURS.toMillis(1);
    static final long PARTITION_RETRY_MILLIS = 10_000;
    /** Báo khi phân vùng đã tạo trước chỉ còn đủ dưới 45 ngày. */
    static final long PARTITION_RUNWAY_WARN_MILLIS = TimeUnit.DAYS.toMillis(45);

    private final DataSource ds;
    private final Config config;
    private final Clock clock;
    private final OutboxPublisher publisher;
    private final boolean retainEvents;
    private final WalletMetrics metrics = new WalletMetrics();
    private final WalletReadQueue<Long, List<Balance>> balanceReads;
    private final WalletReadQueue<History, List<Entry>> historyReads;
    private record History(long user, int currency, UUID before, UUID reference) {}
    private final AtomicLongArray epochs = new AtomicLongArray(AccountIds.PARTITIONS);
    private final ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor();
    private Lane[] lanes = new Lane[0];
    private final List<Future<?>> laneTasks = new ArrayList<>();
    private volatile boolean running;
    private int sampleEvery;
    private int queueCapacity = 1024;
    private int reserved = 128;

    public PgWalletService queueLimits(int capacity, int reservedForCompletion) {
        if (running || reservedForCompletion < 1 || reservedForCompletion >= capacity) {
            throw new IllegalArgumentException("Cần chừa từ 1 đến capacity - 1 chỗ trước khi chạy ví");
        }
        queueCapacity = capacity;
        reserved = reservedForCompletion;
        return this;
    }

    public int queueDepth(int lane) {
        return lanes[lane].queue.size();
    }

    /** 0 tắt, 1 đo hết, N lấy mẫu trung bình 1/N lệnh. Cấu hình trước khi khởi động. */
    public PgWalletService measureEvery(int n) {
        if (running || n < 0) {
            throw new IllegalArgumentException("Cần đặt tần suất không âm trước khi chạy ví");
        }
        sampleEvery = n;
        return this;
    }

    boolean sample() {
        return sampleEvery == 1 || sampleEvery > 1 && ThreadLocalRandom.current().nextInt(sampleEvery) == 0;
    }

    void finish(Op op, WalletResult result) {
        if (op.sample() != null) {
            op.sample().finish(metrics.stages(), clock.nanos());
        }
        metrics.finished.increment();
        op.future().complete(result);
    }
    private boolean managed;
    private volatile long leaseUntilNanos;
    private volatile UUID oldestOnline = new UUID(0, 0);
    private volatile Fault fault;
    private final BlockingQueue<Boolean> maintenanceWake = new ArrayBlockingQueue<>(1);
    private volatile long lastPartitionRun;
    private volatile long nextPartitionRun;
    private volatile int partitionFailuresInRow;

    public PgWalletService(DataSource ds, Config config, Clock clock, OutboxPublisher publisher) {
        this(ds, config, clock, publisher, false);
    }

    public PgWalletService(DataSource ds, Config config, Clock clock, OutboxPublisher publisher, boolean retainEvents) {
        this.retainEvents = retainEvents;
        this.ds = ds;
        this.config = config;
        this.clock = clock;
        this.publisher = publisher;
        balanceReads = new WalletReadQueue<>(threads, clock, 2, 256, 64, metrics.balanceBusy, this::readBalances);
        historyReads = new WalletReadQueue<>(threads, clock, 1, 64, 1, metrics.historyBusy,
                batch -> List.of(readHistory(batch.getFirst())));
    }

    /** Rào các phân vùng được giao và bắt đầu nhận lệnh. */
    public PgWalletService start() throws SQLException {
        int[] parts = config.partitions().length == 0 ? allPartitions() : config.partitions().clone();
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT partition_id, owner_epoch FROM bzn_wallet_fence(?, ?)")) {
            ps.setArray(1, c.createArrayOf("int4", box(parts)));
            ps.setString(2, config.node());
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    epochs.set(rs.getInt(1), rs.getLong(2));
                }
            }
        }
        return startLanes(parts);
    }

    /** Chuẩn bị các làn cho chế độ phân công qua PostgreSQL. Lệnh cần một quyền sở hữu đã được nạp. */
    public PgWalletService startManaged() throws SQLException {
        managed = true;
        return startLanes(allPartitions());
    }

    /** Cập nhật từ một lần đọc đã commit. Hạn cục bộ giá trị theo đồng hồ đơn điệu của tiến trình. */
    public void updatePlacement(long[] assigned, long deadlineNanos) {
        if (!managed || assigned.length != AccountIds.PARTITIONS) {
            throw new IllegalArgumentException("Bảng phân công ví không hợp lệ");
        }
        for (int partition = 0; partition < assigned.length; partition++) {
            epochs.set(partition, assigned[partition]);
        }
        leaseUntilNanos = deadlineNanos;
    }

    private PgWalletService startLanes(int[] parts) throws SQLException {
        maintainPartitionsQuietly();
        refreshOldestOnline();
        lanes = new Lane[config.lanes()];
        running = true;
        for (int i = 0; i < lanes.length; i++) {
            List<Integer> mine = new ArrayList<>();
            for (int p : parts) {
                if (p % lanes.length == i) {
                    mine.add(p);
                }
            }
            lanes[i] = new Lane(this, i, mine.stream().mapToInt(Integer::intValue).toArray(), queueCapacity, reserved);
            laneTasks.add(threads.submit(lanes[i]));
        }
        if (config.applierEveryMillis() > 0) {
            threads.execute(new Applier(this));
        }
        if (config.outboxEveryMillis() > 0 && publisher != null) {
            int relays = Math.max(1, config.lanes() / 4);
            for (int r = 0; r < relays; r++) {
                int relay = r;
                threads.execute(() -> outboxLoop(relay, relays));
            }
        }
        threads.execute(this::maintenanceLoop);
        return this;
    }

    private static int[] allPartitions() {
        int[] p = new int[AccountIds.PARTITIONS];
        for (int i = 0; i < p.length; i++) {
            p[i] = i;
        }
        return p;
    }

    static Integer[] box(int[] a) {
        Integer[] out = new Integer[a.length];
        for (int i = 0; i < a.length; i++) {
            out[i] = a[i];
        }
        return out;
    }

    Config config() {
        return config;
    }

    Clock clock() {
        return clock;
    }

    DataSource dataSource() {
        return ds;
    }

    public WalletMetrics metrics() {
        return metrics;
    }

    long epoch(int partition) {
        return leaseValid() ? epochs.get(partition) : 0;
    }

    private boolean leaseValid() {
        long deadline = leaseUntilNanos;
        return !managed || deadline != 0 && deadline - clock.nanos() > 0;
    }

    /** Cùng một điều kiện cho ghi lệnh, hết hạn và bộ áp dụng bút toán. */
    String ownershipRows() {
        return managed
                ? "partition_head h JOIN wallet_worker w ON w.node_id = h.owner_node AND w.expires_at > clock_timestamp()"
                : "partition_head h";
    }

    /** Phân vùng đã bị node khác rào: từ giờ trả NOT_OWNER ngay. */
    void lost(int partition, long expectedEpoch) {
        epochs.compareAndSet(partition, expectedEpoch, 0);
    }

    boolean running() {
        return running;
    }

    Fault fault() {
        return fault;
    }

    void setFault(Fault f) {
        this.fault = f;
    }

    /** Phân vùng node này đang giữ. */
    public int[] ownedPartitions() {
        if (!leaseValid()) {
            return new int[0];
        }
        List<Integer> out = new ArrayList<>();
        for (int p = 0; p < AccountIds.PARTITIONS; p++) {
            if (epochs.get(p) > 0) {
                out.add(p);
            }
        }
        return out.stream().mapToInt(Integer::intValue).toArray();
    }

    @Override
    public CompletableFuture<WalletResult> submit(WalletRequest r) {
        return submitScheduled(r, clock.nanos());
    }

    /** Mốc của bộ phát cùng tiến trình, không truyền mốc nano qua mạng. */
    public CompletableFuture<WalletResult> submitScheduled(WalletRequest r, long dueNanos) {
        metrics.submitted.increment();
        long start = clock.nanos();
        WalletStatus invalid = validate(r);
        if (invalid != null) {
            metrics.finished.increment();
            return CompletableFuture.completedFuture(WalletResult.of(invalid));
        }
        int p = AccountIds.partition(r.userId());
        long epoch = epoch(p);
        if (!running || epoch == 0) {
            metrics.notOwner.increment();
            metrics.finished.increment();
            return CompletableFuture.completedFuture(WalletResult.of(WalletStatus.NOT_OWNER));
        }
        CompletableFuture<WalletResult> f = new CompletableFuture<>();
        byte[] hash = RequestHash.of(r);
        WalletStages.Sample timing = null;
        if (sample()) {
            metrics.stages().record(WalletStages.Stage.SCHEDULE, start - dueNanos);
            timing = new WalletStages.Sample(dueNanos, clock.nanos());
            metrics.stages().record(WalletStages.Stage.ADMIT, timing.queued - start);
        }
        Op op = new Op(r, p, epoch, hash, f, timing);
        Lane lane = lanes[p % lanes.length];
        if (!lane.offer(op)) {
            metrics.overloaded.increment();
            finish(op, WalletResult.of(WalletStatus.OVERLOADED));
            return f;
        }
        if (!running && lane.queue.remove(op)) {
            // Dừng đúng lúc đang thêm: làn có thể đã thoát; lệnh chưa chạy, bên gọi gửi lại.
            finish(op, WalletResult.of(WalletStatus.OUTCOME_UNKNOWN));
        }
        return f;
    }

    private WalletStatus validate(WalletRequest r) {
        if (r.userId() <= 0 || r.txId() == null || !Uuid7.isV7(r.txId())) {
            return WalletStatus.INVALID;
        }
        if (r.txId().compareTo(oldestOnline) < 0) {
            return WalletStatus.TX_EXPIRED; // không bao giờ thực hiện như giao dịch mới (ADR-0009)
        }
        return switch (r) {
            case WalletRequest.Hold h -> h.amount() > 0 && h.currency() > 0 && h.currency() <= Short.MAX_VALUE
                    ? null : WalletStatus.INVALID;
            case WalletRequest.Settle s -> s.payout() >= 0 ? null : WalletStatus.INVALID;
            case WalletRequest.Cancel c -> null;
            case WalletRequest.Credit c -> {
                UUID from = c.fromAccount();
                if (c.amount() <= 0 || c.currency() <= 0 || c.currency() > Short.MAX_VALUE || from == null) {
                    yield WalletStatus.INVALID;
                }
                long ref = from.getLeastSignificantBits();
                boolean allowed = from.equals(AccountIds.house(ref, c.currency()))
                        || from.equals(AccountIds.external(ref, c.currency()));
                yield allowed ? null : WalletStatus.INVALID;
            }
            case WalletRequest.Spin s -> {
                if (s.currency() <= 0 || s.currency() > Short.MAX_VALUE || s.bet() <= 0 || s.win() < 0
                        || s.contribution() < 0 || s.contribution() > s.bet()) {
                    yield WalletStatus.INVALID;
                }
                if (s.actionId() != null && !Uuid7.isV7(s.actionId())) {
                    yield WalletStatus.INVALID;
                }
                yield s.actionId() != null && s.actionId().compareTo(oldestOnline) < 0
                        ? WalletStatus.ACTION_EXPIRED : null;
            }
        };
    }

    /** Mở hai tài khoản rỗng cùng lúc. Không bao giờ cập nhật số dư khi nhận lại yêu cầu mở ví. */
    public boolean ensurePlayer(long userId) throws SQLException {
        if (userId <= 0 || !running) {
            return false;
        }
        int part = AccountIds.partition(userId);
        long expected = epoch(part);
        if (expected == 0) {
            return false;
        }
        try (var c = ds.getConnection()) {
            c.setAutoCommit(false);
            try (var fence = c.prepareStatement("SELECT h.owner_epoch FROM " + ownershipRows()
                    + " WHERE h.partition_id=? AND h.owner_node=? FOR SHARE OF h");
                 var insert = c.prepareStatement("""
                        INSERT INTO account(account_id, kind, owner_ref, currency, partition_id, aggregate, version)
                        SELECT bzn_wallet_account_id(1, ?, currency), 1, ?, currency, ?, false, 1
                        FROM (VALUES (1),(2)) AS types(currency) ORDER BY currency
                        -- Hai tiến trình có thể đụng cả khoá chính và khoá (kind,owner_ref,currency).
                        -- Kiểm đủ hai định danh trong câu SELECT tiếp theo trước khi commit.
                        ON CONFLICT DO NOTHING
                        """);
                 var verify = c.prepareStatement("""
                        SELECT count(*) FROM account WHERE kind=1 AND owner_ref=? AND currency IN (1,2)
                        AND account_id=bzn_wallet_account_id(1, ?, currency) AND partition_id=?
                        AND NOT aggregate AND NOT allow_negative
                        """)) {
                fence.setQueryTimeout(2);
                fence.setInt(1, part);
                fence.setString(2, config.node());
                try (var row = fence.executeQuery()) {
                    if (!row.next() || row.getLong(1) != expected) {
                        c.rollback();
                        return false;
                    }
                }
                insert.setQueryTimeout(2);
                insert.setLong(1, userId);
                insert.setString(2, Long.toString(userId));
                insert.setInt(3, part);
                insert.executeUpdate();
                verify.setString(1, Long.toString(userId));
                verify.setLong(2, userId);
                verify.setInt(3, part);
                try (var row = verify.executeQuery()) {
                    if (!row.next() || row.getInt(1) != 2 || expected != epoch(part) || !running) {
                        c.rollback();
                        return false;
                    }
                }
                c.commit();
                return true;
            } catch (SQLException | RuntimeException e) {
                c.rollback();
                throw e;
            }
        }
    }

    static String historyQuery(boolean withReference) {
        // Khóa truy vấn luôn là tài khoản của người đã xác thực, kể cả khi tìm bằng mã người khác.
        String filter = !withReference ? "" : """
                AND tx_id IN (SELECT ?::uuid UNION ALL SELECT tx_id FROM action_registry WHERE action_id=?
                    UNION ALL SELECT debit_id FROM wallet_transfer WHERE request_id=?
                    UNION ALL SELECT credit_id FROM wallet_transfer WHERE request_id=?)
                """;
        return "SELECT tx_id,sum(amount),max(created_at) FROM ledger_entry WHERE account_id=? AND tx_id<? "
                // Đủ điều kiện dùng chỉ mục riêng cho người chơi cả khi PostgreSQL dùng kế hoạch chung.
                + "AND account_id < '00020000-0000-0000-0000-000000000000'::uuid "
                + filter + " GROUP BY tx_id ORDER BY tx_id DESC LIMIT 31";
    }

    @Override
    public CompletableFuture<List<Entry>> history(long userId, int currency, UUID before, UUID reference) {
        if (userId <= 0 || currency < 1 || currency > 2) throw new IllegalArgumentException();
        return historyReads.submit(new History(userId, currency, before, reference));
    }

    private List<Entry> readHistory(History h) throws SQLException {
        String sql = historyQuery(h.reference() != null);
        try (var c = ds.getConnection(); var q = c.prepareStatement(sql)) {
            q.setQueryTimeout(2);
            q.setObject(1, AccountIds.player(h.user(), h.currency()));
            q.setObject(2, h.before() == null ? new UUID(-1L, -1L) : h.before());
            if (h.reference() != null) for (int i = 3; i <= 6; i++) q.setObject(i, h.reference());
            List<Entry> result = new ArrayList<>();
            try (var r = q.executeQuery()) {
                while (r.next()) result.add(new Entry(r.getObject(1, UUID.class), r.getLong(2), r.getTimestamp(3).getTime()));
            }
            return List.copyOf(result);
        }
    }

    @Override
    public CompletableFuture<List<Balance>> balances(long userId) {
        return balanceReads.submit(userId);
    }

    private List<List<Balance>> readBalances(List<Long> users) throws SQLException {
        // owner_ref là text. Tra đúng chuỗi mã đã xác thực, không ép kiểu cột hay ghép theo thứ tự bản ghi.
        var keys = users.stream().map(String::valueOf).toList();
        var byUser = new HashMap<String, List<Balance>>();
        try (var c = ds.getConnection(); var q = c.prepareStatement("""
                SELECT owner_ref, currency, available, held, epoch, version
                FROM account WHERE kind = 1 AND owner_ref = ANY(?) ORDER BY owner_ref, currency
                """)) {
            q.setQueryTimeout(2);
            var owners = c.createArrayOf("text", keys.stream().distinct().toArray(String[]::new));
            try {
                q.setArray(1, owners);
                metrics.balanceQueries.increment();
                metrics.balanceRequests.add(users.size());
                try (var r = q.executeQuery()) {
                    while (r.next()) {
                        byUser.computeIfAbsent(r.getString(1), ignored -> new ArrayList<>()).add(
                                new Balance(r.getInt(2), r.getLong(3), r.getLong(4), r.getLong(5), r.getLong(6)));
                    }
                }
            } finally {
                owners.free();
            }
        }
        return keys.stream().map(key -> List.copyOf(byUser.getOrDefault(key, List.of()))).toList();
    }

    /**
     * Mã cũ hơn phân vùng trực tuyến cũ nhất không bao giờ được thực hiện như giao dịch mới (ADR-0009). Cùng thứ tự với
     * {@link #validate}: mã chuyển khoản trước, rồi {@code actionId} của lượt tức thời. Trả null nếu chưa hết hạn.
     */
    static WalletStatus expiredBefore(WalletRequest r, UUID oldest) {
        if (r.txId().compareTo(oldest) < 0) {
            return WalletStatus.TX_EXPIRED;
        }
        if (r instanceof WalletRequest.Spin s && s.actionId() != null && s.actionId().compareTo(oldest) < 0) {
            return WalletStatus.ACTION_EXPIRED;
        }
        return null;
    }

    UUID oldestOnline() {
        return oldestOnline;
    }

    /** Mốc vừa đọc trong một transaction của làn. */
    void noteOldestOnline(UUID oldest) {
        oldestOnline = oldest;
    }

    /** Mốc cũ nhất của phân vùng trực tuyến (sổ chống trùng); mã cũ hơn bị từ chối TX_EXPIRED. */
    void refreshOldestOnline() throws SQLException {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT bzn_wallet_oldest_online()");
             ResultSet rs = ps.executeQuery()) {
            if (rs.next() && rs.getObject(1) != null) {
                oldestOnline = rs.getObject(1, UUID.class);
            }
        }
    }

    /**
     * Tạo trước phân vùng tháng cho bốn bảng theo mã (W0a, migration V7), từ tháng trước tới hết tháng hiện tại + 3.
     * Dùng chung cho dịch vụ và lệnh {@code maintain} chạy bằng tài khoản có quyền đổi cấu trúc bảng.
     */
    public static PartitionStatus maintainPartitions(DataSource ds) throws SQLException {
        try (Connection c = ds.getConnection()) {
            c.setAutoCommit(true);
            try (PreparedStatement ps = c.prepareStatement(
                         "SELECT created, covered_until, gaps, failed, problems FROM bzn_wallet_maintain()");
                 ResultSet rs = ps.executeQuery()) {
                rs.next();
                return new PartitionStatus(rs.getInt(1), rs.getObject(2, OffsetDateTime.class).toInstant(), rs.getInt(3),
                        rs.getInt(4), rs.getString(5));
            }
        }
    }

    /** Bảo trì ngay và cập nhật số đo. Thiếu tháng hiện tại thì cơ sở dữ liệu từ chối mọi lệnh ghi tiền cho tới khi có. */
    public PartitionStatus maintainPartitions() throws SQLException {
        lastPartitionRun = clock.millis();
        PartitionStatus status = maintainPartitions(ds);
        metrics.partitionsCreated.add(status.created());
        metrics.partitionsCoveredUntilMillis = status.coveredUntil().toEpochMilli();
        metrics.partitionGaps = status.gaps();
        long runway = status.coveredUntil().toEpochMilli() - clock.millis();
        if (status.created() > 0) {
            LOG.log(Level.INFO, "Đã tạo {0} phân vùng ví, đủ tới {1}", new Object[] {status.created(), status.coveredUntil()});
        }
        if (runway <= 0) {
            LOG.log(Level.SEVERE, "Thiếu phân vùng ví của tháng hiện tại; lệnh ghi tiền sẽ bị từ chối");
        } else if (runway < PARTITION_RUNWAY_WARN_MILLIS) {
            LOG.log(Level.WARNING, "Phân vùng ví chỉ còn đủ tới {0}", status.coveredUntil());
        }
        if (status.gaps() > 0) {
            LOG.log(Level.WARNING, "Còn {0} tháng phân vùng ví bị hổng giữa mốc trực tuyến cũ nhất và tháng trước; "
                    + "chỉ tạo bù bằng bzn_wallet_ensure_partitions sau khi xác nhận tháng đó chưa chuyển ra kho",
                    status.gaps());
        }
        if (status.failed() > 0) {
            metrics.partitionMaintenanceFailures.increment();
            LOG.log(Level.SEVERE, "Không gắn được {0} phân vùng ví: {1}", new Object[] {status.failed(), status.problems()});
        }
        return status;
    }

    private boolean maintainPartitionsQuietly() {
        boolean ok;
        try {
            ok = maintainPartitions().failed() == 0;
        } catch (SQLException e) {
            metrics.partitionMaintenanceFailures.increment();
            LOG.log(Level.SEVERE, "Bảo trì phân vùng ví thất bại", e);
            ok = false;
        }
        partitionFailuresInRow = ok ? 0 : partitionFailuresInRow + 1;
        nextPartitionRun = lastPartitionRun + (ok ? PARTITION_EVERY_MILLIS : partitionRetryDelay());
        return ok;
    }

    /** 10 giây sau lần lỗi đầu, rồi gấp đôi mỗi lần lỗi liên tiếp, tối đa một giờ. */
    long partitionRetryDelay() {
        int failures = partitionFailuresInRow;
        return failures <= 1 ? PARTITION_RETRY_MILLIS
                : Math.min(PARTITION_EVERY_MILLIS, PARTITION_RETRY_MILLIS << Math.min(failures - 1, 16));
    }

    /** Một lệnh vừa gặp lỗi 23514: có thể đang thiếu phân vùng. Không chặn làn; vòng bảo trì tự giãn nhịp. */
    void requestMaintenance() {
        maintenanceWake.offer(Boolean.TRUE);
    }

    private void maintenanceLoop() {
        long nextOldest = clock.millis() + 60_000;
        while (running) {
            try {
                long wait = Math.max(1, Math.min(nextOldest, nextPartitionRun) - clock.millis());
                if (maintenanceWake.poll(wait, TimeUnit.MILLISECONDS) != null) {
                    nextPartitionRun = Math.min(nextPartitionRun, lastPartitionRun + partitionRetryDelay());
                }
                long now = clock.millis();
                if (now >= nextPartitionRun) {
                    maintainPartitionsQuietly();
                }
                if (now >= nextOldest) {
                    nextOldest = now + 60_000;
                    refreshOldestOnline();
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            } catch (SQLException e) {
                LOG.log(Level.WARNING, "refresh oldest online", e);
            }
        }
    }

    /** Một luồng chuyển outbox cho các phân vùng {@code p mod relays == relay}: thứ tự theo người chơi được giữ. */
    private void outboxLoop(int relay, int relays) {
        Thread.currentThread().setName("wallet-outbox-" + relay);
        Connection c = null;
        while (running) {
            try {
                if (c == null || c.isClosed()) {
                    c = ds.getConnection();
                    c.setAutoCommit(true);
                }
                int n = relayOnce(c, relay, relays);
                if (n == 0) {
                    Thread.sleep(config.outboxEveryMillis());
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            } catch (Exception e) {
                if (running) {
                    LOG.log(Level.WARNING, "outbox relay", e);
                }
                closeQuietly(c);
                c = null;
                sleepQuietly(config.outboxEveryMillis());
            }
        }
        closeQuietly(c);
    }

    /**
     * Phát ít nhất một lần. Khi giữ lịch sử, chỉ đánh dấu đã phát nếu thế hệ của lần phát vẫn còn hiệu lực.
     */
    int relayOnce(Connection c, int relay, int relays) throws Exception {
        List<Integer> mine = new ArrayList<>();
        for (int p : ownedPartitions()) {
            if (p % relays == relay) {
                mine.add(p);
            }
        }
        if (mine.isEmpty()) {
            return 0;
        }
        List<OutboxPublisher.Event> events = new ArrayList<>();
        List<UUID> rows = new ArrayList<>();
        List<Long> deliveryEpochs = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT event_id, partition_id, topic, payload, delivery_epoch FROM outbox "
                + "WHERE published_at IS NULL AND partition_id = ANY(?) ORDER BY event_id LIMIT 500")) {
            ps.setArray(1, c.createArrayOf("int4", mine.toArray()));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    UUID id = rs.getObject(1, UUID.class);
                    rows.add(id);
                    deliveryEpochs.add(rs.getLong(5));
                    if (BalanceEvents.TOPIC.equals(rs.getString(3))) {
                        events.addAll(BalanceEvents.split(id, rs.getInt(2), rs.getBytes(4)));
                    } else {
                        events.add(new OutboxPublisher.Event(id, rs.getInt(2), rs.getString(3), rs.getBytes(4)));
                    }
                }
            }
        }
        if (rows.isEmpty()) {
            return 0;
        }
        boolean measure = sample();
        long publishing = measure ? clock.nanos() : 0;
        publisher.publish(events);
        if (measure) {
            metrics.stages().record(WalletStages.Stage.PUBLISH, clock.nanos() - publishing);
        }
        String markPublished = """
                UPDATE outbox o SET published_at = clock_timestamp()
                FROM unnest(?::uuid[], ?::bigint[]) sent(id, epoch)
                WHERE o.event_id = sent.id AND o.delivery_epoch = sent.epoch AND o.published_at IS NULL
                """;
        String deletePublished = """
                DELETE FROM outbox o USING unnest(?::uuid[], ?::bigint[]) sent(id, epoch)
                WHERE o.event_id = sent.id AND o.delivery_epoch = sent.epoch AND o.published_at IS NULL
                """;
        try (PreparedStatement ps = c.prepareStatement(retainEvents ? markPublished : deletePublished)) {
            ps.setArray(1, c.createArrayOf("uuid", rows.toArray()));
            ps.setArray(2, c.createArrayOf("int8", deliveryEpochs.toArray()));
            ps.executeUpdate();
        }
        metrics.outboxPublished.add(events.size());
        return events.size();
    }

    static void closeQuietly(Connection c) {
        if (c != null) {
            try {
                c.close();
            } catch (SQLException e) {
                LOG.log(Level.FINE, "close", e);
            }
        }
    }

    static void sleepQuietly(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * Dừng êm: các làn xử lý nốt lô đang chạy rồi thoát; lệnh còn trong hàng đợi trả OUTCOME_UNKNOWN. Sau đó dừng các
     * vòng nền (bộ áp dụng, outbox: idempotent, ngắt giữa chừng không sao).
     */
    @Override
    public void close() {
        running = false;
        balanceReads.close();
        historyReads.close();
        for (Lane l : lanes) {
            l.stop();
        }
        try {
            for (Future<?> t : laneTasks) {
                t.get(10, TimeUnit.SECONDS);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (ExecutionException | TimeoutException e) {
            LOG.log(Level.WARNING, "lane stop", e);
        }
        threads.shutdownNow();
        try {
            if (!threads.awaitTermination(10, TimeUnit.SECONDS)) {
                LOG.warning("wallet background threads did not stop");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** Giả lập node chết: ngắt mọi kết nối của các làn ngay, không commit lô đang chạy. */
    public void crash() {
        running = false;
        balanceReads.close();
        historyReads.close();
        for (Lane l : lanes) {
            l.abort();
        }
        threads.shutdownNow();
    }
}
