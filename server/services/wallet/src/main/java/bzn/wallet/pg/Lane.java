package bzn.wallet.pg;

import bzn.core.id.Uuid7;
import bzn.wallet.api.AccountIds;
import bzn.wallet.api.TxState;
import bzn.wallet.api.WalletRequest;
import bzn.wallet.api.WalletResult;
import bzn.wallet.api.WalletStatus;
import java.sql.Array;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.postgresql.util.PSQLException;

/**
 * Một làn của chủ phân vùng: một kết nối, xử lý TUẦN TỰ các lệnh của các phân vùng thuộc làn, nên mỗi tài khoản người
 * chơi có tối đa một transaction đang chạy (kế hoạch 5.3). Gom commit: lấy mọi lệnh đang chờ (tới {@code maxBatch}),
 * chạy trong một transaction, commit một lần. Đầu mỗi transaction kiểm {@code partition_head.owner_epoch} (FOR SHARE):
 * chủ đã bị rào thì không ghi được gì.
 */
final class Lane implements Runnable {

    private static final Logger LOG = Logger.getLogger(Lane.class.getName());
    static final String CHECK_VIOLATION = "23514";
    static final String UNIQUE_VIOLATION = "23505";
    private static final long OLDEST_REFRESH_NANOS = 1_000_000_000L;
    private static final long WARN_EVERY_NANOS = 10_000_000_000L;

    private final PgWalletService service;
    private final int index;
    private final int[] partitions;
    final BlockingQueue<Op> queue;
    private final int reserved;

    /** Chỉ tuần tự hoá bên đưa vào. Bên lấy ra chỉ có thể tăng chỗ trống giữa lúc kiểm và offer. */
    synchronized boolean offer(Op op) {
        boolean completion = switch (op.request()) {
            case WalletRequest.Settle s -> true;
            case WalletRequest.Cancel c -> true;
            case WalletRequest.Credit c -> true;
            default -> false;
        };
        return (completion || queue.remainingCapacity() > reserved) && queue.offer(op);
    }
    private volatile boolean running = true;
    private Connection conn;
    private final Map<String, PreparedStatement> statements = new HashMap<>();
    private long nextExpiryMillis;
    private boolean oldestRead;
    private long oldestReadAt;
    private boolean warned;
    private long warnedAt;
    private long warningsSuppressed;

    Lane(PgWalletService service, int index, int[] partitions, int capacity, int reserved) {
        this.queue = new LinkedBlockingQueue<>(capacity);
        this.reserved = reserved;
        this.service = service;
        this.index = index;
        this.partitions = partitions;
    }

    void stop() {
        running = false;
    }

    /** Ngắt kết nối ngay, không commit (giả lập node chết giữa lô). */
    void abort() {
        running = false;
        Connection c = conn;
        if (c != null) {
            try {
                c.abort(Runnable::run);
            } catch (SQLException e) {
                LOG.log(Level.FINE, "abort", e);
            }
        }
    }

    @Override
    public void run() {
        Thread.currentThread().setName("wallet-lane-" + index);
        List<Op> batch = new ArrayList<>(service.config().maxBatch());
        while (running) {
            try {
                Op first = queue.poll(service.config().expiryEveryMillis(), TimeUnit.MILLISECONDS);
                if (first != null) {
                    batch.add(first);
                    if (service.config().lingerMicros() > 0) {
                        LockSupport.parkNanos(service.config().lingerMicros() * 1_000);
                    }
                    queue.drainTo(batch, service.config().maxBatch() - 1);
                    execute(batch);
                    batch.clear();
                }
                long now = service.clock().millis();
                if (now >= nextExpiryMillis) {
                    nextExpiryMillis = now + service.config().expiryEveryMillis();
                    expireTick();
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            } catch (RuntimeException e) {
                LOG.log(Level.WARNING, "lane " + index, e);
                batch.forEach(o -> service.finish(o, WalletResult.of(WalletStatus.OUTCOME_UNKNOWN)));
                batch.clear();
            }
        }
        if (!running) {
            Op o;
            while ((o = queue.poll()) != null) {
                service.finish(o, WalletResult.of(WalletStatus.OUTCOME_UNKNOWN));
            }
        }
        closeQuietly();
    }

    private Connection conn() throws SQLException {
        if (conn == null || conn.isClosed()) {
            if (!running) {
                // Node đã dừng/chết: không mở kết nối mới để chạy nốt lệnh (bên gọi gửi lại tới chủ mới).
                throw new SQLException("lane stopped", "08003");
            }
            statements.clear();
            conn = service.dataSource().getConnection();
            conn.setAutoCommit(false);
        }
        return conn;
    }

    private PreparedStatement ps(String sql) throws SQLException {
        PreparedStatement p = statements.get(sql);
        if (p == null) {
            p = conn().prepareStatement(sql);
            statements.put(sql, p);
        }
        return p;
    }

    private void closeQuietly() {
        try {
            if (conn != null) {
                conn.close();
            }
        } catch (SQLException e) {
            LOG.log(Level.FINE, "close", e);
        }
        conn = null;
        statements.clear();
    }

    /** Lỗi ở bước commit: transaction có thể đã commit hoặc chưa. */
    static final class CommitUnknown extends Exception {
        private static final long serialVersionUID = 1L;

        CommitUnknown(SQLException cause) {
            super(cause);
        }
    }

    private void execute(List<Op> batch) {
        long started = service.clock().nanos();
        for (Op op : batch) {
            if (op.sample() != null) {
                op.sample().started = started;
            }
        }
        List<WalletResult> results;
        try {
            results = runInTransaction(batch);
        } catch (CommitUnknown e) {
            // Có thể đã commit: bên gọi gửi lại cùng mã để biết kết quả (mọi lệnh idempotent theo mã).
            batch.forEach(o -> service.finish(o, WalletResult.of(WalletStatus.OUTCOME_UNKNOWN)));
            closeQuietly();
            return;
        } catch (SQLException e) {
            // Lỗi khi chạy lệnh: transaction chưa commit (đã rollback hoặc kết nối mất). Chạy lại từng lệnh riêng để một
            // lệnh hỏng không làm hỏng cả lô.
            resetAfter(e);
            service.metrics().batchFallbacks.increment();
            for (Op op : batch) {
                try {
                    complete(op, runInTransaction(List.of(op)).getFirst());
                } catch (CommitUnknown single) {
                    service.finish(op, WalletResult.of(WalletStatus.OUTCOME_UNKNOWN));
                    closeQuietly();
                } catch (SQLException single) {
                    resetAfter(single);
                    service.finish(op, WalletResult.of(failure(op, single)));
                }
            }
            return;
        }
        service.metrics().batch(batch.size());
        for (int i = 0; i < batch.size(); i++) {
            complete(batch.get(i), results.get(i));
        }
    }

    private void complete(Op op, WalletResult r) {
        Fault fault = service.fault();
        if (fault != null && r.status() != WalletStatus.NOT_OWNER && fault.loseReply(op.request())) {
            service.finish(op, WalletResult.of(WalletStatus.OUTCOME_UNKNOWN)); // đã commit, mất phản hồi
        } else {
            service.finish(op, r);
        }
    }

    private void resetAfter(SQLException e) {
        rollbackQuietly();
        if (isConnectionFailure(e)) {
            closeQuietly();
        }
    }

    private List<WalletResult> runInTransaction(List<Op> batch) throws SQLException, CommitUnknown {
        Connection c = conn();
        long started = service.clock().nanos();
        TreeSet<Integer> parts = new TreeSet<>();
        batch.forEach(o -> parts.add(o.partition()));
        long locking = service.clock().nanos();
        Map<Integer, Long> epochs = lockEpochs(parts);
        long locked = service.clock().nanos();
        List<WalletResult> out = new ArrayList<>(batch.size());
        BalanceEvents events = new BalanceEvents(batch.size());
        for (Op op : batch) {
            Long e = epochs.get(op.partition());
            if (e == null || e != op.epoch() || e != service.epoch(op.partition())) {
                if (e == null || e != op.epoch()) {
                    service.lost(op.partition(), op.epoch());
                }
                service.metrics().notOwner.increment();
                out.add(WalletResult.of(WalletStatus.NOT_OWNER));
                continue;
            }
            out.add(run(op, events));
        }
        if (events.count() > 0) {
            // MỘT dòng outbox cho cả lô, cùng transaction: bộ chuyển tách thành từng sự kiện số dư.
            PreparedStatement p = ps("INSERT INTO outbox (event_id, partition_id, topic, payload) "
                    + "VALUES (uuidv7(), ?, '" + BalanceEvents.TOPIC + "', ?)");
            p.setInt(1, events.partition());
            p.setBytes(2, events.payload());
            p.executeUpdate();
        }
        long committing = service.clock().nanos();
        try {
            c.commit();
        } catch (SQLException e) {
            throw new CommitUnknown(e);
        }
        long done = service.clock().nanos();
        WalletMetrics.timing(service.metrics().batchMillis, (done - started) / 1_000_000);
        WalletMetrics.timing(service.metrics().commitMillis, (done - committing) / 1_000_000);
        for (Op op : batch) {
            WalletStages.Sample sample = op.sample();
            if (sample != null) {
                sample.locking = locking;
                sample.locked = locked;
                sample.committing = committing;
                sample.committed = done;
                sample.confirmed = true;
            }
        }
        return out;
    }

    /** Khoá chia sẻ các dòng partition_head tới hết transaction: lệnh rào (UPDATE) phải chờ lô này commit. */
    private Map<Integer, Long> lockEpochs(TreeSet<Integer> parts) throws SQLException {
        PreparedStatement p = ps("SELECT h.partition_id, h.owner_epoch FROM " + service.ownershipRows()
                + " WHERE h.partition_id = ANY(?) ORDER BY h.partition_id FOR SHARE OF h");
        Array arr = conn().createArrayOf("int4", parts.toArray());
        Map<Integer, Long> out = new HashMap<>();
        try {
            p.setArray(1, arr);
            try (ResultSet rs = p.executeQuery()) {
                while (rs.next()) {
                    out.put(rs.getInt(1), rs.getLong(2));
                }
            }
        } finally {
            arr.free();
        }
        return out;
    }

    private WalletResult run(Op op, BalanceEvents events) throws SQLException {
        PreparedStatement p;
        boolean jackpot = false;
        switch (op.request()) {
            case WalletRequest.Hold h -> {
                p = ps("SELECT * FROM bzn_wallet_hold(?, ?, ?, ?, ?, ?)");
                p.setObject(1, h.txId());
                p.setObject(2, AccountIds.player(h.userId(), h.currency()));
                p.setObject(3, AccountIds.house(h.game(), h.currency()));
                p.setLong(4, h.amount());
                p.setBytes(5, op.hash());
                p.setObject(6, OffsetDateTime.ofInstant(Instant.ofEpochMilli(h.expiresAtMillis()), ZoneOffset.UTC));
            }
            case WalletRequest.Settle s -> {
                p = ps("SELECT * FROM bzn_wallet_settle(?, ?, ?, ?)");
                p.setObject(1, s.txId());
                p.setObject(2, Uuid7.derive(s.txId(), "win"));
                p.setLong(3, s.payout());
                p.setLong(4, s.userId());
            }
            case WalletRequest.Cancel c -> {
                p = ps("SELECT * FROM bzn_wallet_cancel_for_player(?, ?)");
                p.setObject(1, c.txId());
                p.setLong(2, c.userId());
            }
            case WalletRequest.Credit c -> {
                p = ps("SELECT * FROM bzn_wallet_credit(?, ?, ?, ?, ?)");
                p.setObject(1, c.txId());
                p.setObject(2, c.fromAccount());
                p.setObject(3, AccountIds.player(c.userId(), c.currency()));
                p.setLong(4, c.amount());
                p.setBytes(5, op.hash());
            }
            case WalletRequest.Spin s -> {
                jackpot = s.jackpot();
                p = ps(jackpot ? "SELECT * FROM bzn_wallet_spin_jackpot(?, ?, ?, ?, ?, ?, ?, ?, ?)"
                        : "SELECT * FROM bzn_wallet_spin(?, ?, ?, ?, ?, ?, ?, ?, ?)");
                p.setObject(1, s.actionId());
                p.setObject(2, s.txId());
                p.setObject(3, AccountIds.player(s.userId(), s.currency()));
                p.setObject(4, AccountIds.house(s.game(), s.currency()));
                p.setObject(5, AccountIds.jackpot(s.pot(), s.currency()));
                p.setLong(6, s.bet());
                p.setLong(7, s.win());
                p.setLong(8, s.contribution());
                p.setBytes(9, op.hash());
            }
        }
        try (ResultSet rs = p.executeQuery()) {
            rs.next();
            int code = rs.getInt(1);
            int state = rs.getInt(2);
            TxState st = rs.wasNull() ? null : TxState.ofCode(state);
            WalletResult r = new WalletResult(status(code, op.request(), st), st, rs.getLong(3), rs.getLong(4),
                    rs.getLong(5), jackpot ? rs.getLong(8) : 0);
            if (code == 0 && st != TxState.CANCELLED) { // số dư người chơi đã đổi (bia mộ không đổi gì)
                events.add(op.partition(), op.request().userId(), rs.getInt(7), r.available(), r.held(),
                        rs.getLong(6), r.version());
            }
            return r;
        }
    }

    private static WalletStatus status(int code, WalletRequest r, TxState st) {
        return switch (code) {
            case 0 -> WalletStatus.OK;
            case 1 -> WalletStatus.DUPLICATE;
            case 2 -> WalletStatus.INSUFFICIENT_FUNDS;
            case 3 -> WalletStatus.MISMATCH;
            case 5 -> WalletStatus.NOT_FOUND;
            case 6 -> WalletStatus.ALREADY_POSTED;
            case 7 -> WalletStatus.NOT_PENDING;
            case 8 -> WalletStatus.NO_ACCOUNT;
            default -> throw new IllegalStateException("unknown result " + code + " for " + r + " state " + st);
        };
    }

    /** Quét khoản giữ hết hạn, tuần tự với post/void trong cùng làn: ai tới trước thắng. */
    private void expireTick() {
        if (partitions.length == 0) {
            return;
        }
        try {
            Map<Integer, Long> owned = new TreeMap<>();
            for (int p : partitions) {
                long epoch = service.epoch(p);
                if (epoch > 0) {
                    owned.put(p, epoch);
                }
            }
            if (owned.isEmpty()) {
                return;
            }
            TreeSet<Integer> candidates = expiryCandidates(owned);
            service.metrics().expiryProbes.increment();
            if (candidates.isEmpty()) {
                conn().commit(); // kiểm chỉ đọc: không ghi WAL khoá dòng hay chờ xác nhận bản sao
                return;
            }
            // Probe không giữ quyền ghi. Rào có thể đã đổi sau probe, nên khoá và kiểm lại trước khi sửa tiền.
            service.metrics().expiryLockBatches.increment();
            Map<Integer, Long> epochs = lockEpochs(candidates);
            List<Integer> mine = new ArrayList<>();
            for (int p : candidates) {
                Long e = epochs.get(p);
                long expected = owned.get(p);
                if (e == null || e != expected) {
                    service.lost(p, expected);
                } else if (e == service.epoch(p)) {
                    mine.add(p);
                }
            }
            if (mine.isEmpty()) {
                conn().rollback();
                return;
            }
            PreparedStatement p = ps("SELECT bzn_wallet_expire(?, ?)");
            p.setArray(1, conn().createArrayOf("int4", mine.toArray()));
            p.setInt(2, 500);
            int n;
            try (ResultSet rs = p.executeQuery()) {
                rs.next();
                n = rs.getInt(1);
            }
            conn().commit();
            service.metrics().expired.add(n);
        } catch (SQLException e) {
            resetAfter(e);
            if (CHECK_VIOLATION.equals(e.getSQLState())) {
                // Hết hạn ghi sự kiện số dư vào outbox theo thời điểm hiện tại: thường là thiếu phân vùng tháng này.
                service.metrics().checkViolations.increment();
                if (constraintOf(e) == null) {
                    service.requestMaintenance();
                } else {
                    service.metrics().constraintViolations.increment();
                    LOG.log(Level.SEVERE, "lane " + index + ": hết hạn khoản giữ vi phạm ràng buộc " + constraintOf(e), e);
                }
            }
            LOG.log(Level.FINE, "expire", e);
        }
    }

    /** Chỉ đọc: vừa nhận ra chủ mất quyền, vừa tìm phân vùng có khoản thật sự tới hạn. */
    private TreeSet<Integer> expiryCandidates(Map<Integer, Long> owned) throws SQLException {
        PreparedStatement p = ps("""
                SELECT h.partition_id, h.owner_epoch, d.partition_id IS NOT NULL
                FROM partition_head h
                LEFT JOIN (
                    SELECT DISTINCT partition_id FROM tx_registry
                    WHERE state = 1 AND expires_at <= statement_timestamp() AND partition_id = ANY(?)
                ) d ON d.partition_id = h.partition_id
                WHERE h.partition_id = ANY(?)
                """);
        Array parts = conn().createArrayOf("int4", owned.keySet().toArray());
        try {
            p.setArray(1, parts);
            p.setArray(2, parts);
            TreeSet<Integer> due = new TreeSet<>();
            try (ResultSet rs = p.executeQuery()) {
                while (rs.next()) {
                    int partition = rs.getInt(1);
                    long expected = owned.get(partition);
                    if (rs.getLong(2) != expected) {
                        service.lost(partition, expected);
                    } else if (rs.getBoolean(3)) {
                        due.add(partition);
                    }
                }
            }
            return due;
        } finally {
            parts.free();
        }
    }

    private void rollbackQuietly() {
        try {
            if (conn != null && !conn.isClosed()) {
                conn.rollback();
            }
        } catch (SQLException e) {
            closeQuietly();
        }
    }

    static boolean isConnectionFailure(SQLException e) {
        String s = e.getSQLState();
        return s == null || s.startsWith("08") || s.startsWith("57") || s.equals("XX000");
    }

    /**
     * Một lệnh chạy riêng bị lỗi: transaction đã rollback nên chưa ghi gì. Khi 23514 có thể do mốc trực tuyến trong bộ
     * nhớ đã cũ (phân vùng vừa chuyển ra kho), nên đọc lại mốc trước khi quyết định. Mọi trường hợp khác cần bên gọi
     * gửi lại cùng mã. Thiếu phân vùng thì gọi bảo trì ngay để lần gửi lại thành công; vi phạm một ràng buộc có tên
     * (dữ liệu sai) hoặc mã thuộc tháng chưa tạo trước thì gửi lại không tự khỏi, nên báo mức nghiêm trọng.
     */
    private WalletStatus failure(Op op, SQLException e) {
        String state = e.getSQLState();
        if (!CHECK_VIOLATION.equals(state)) {
            if (UNIQUE_VIOLATION.equals(state)) {
                service.metrics().uniqueViolations.increment();
                warn(Level.SEVERE, op, e, "trùng khoá ngoài hàm SQL");
            }
            return classify(state, op.request(), service.oldestOnline());
        }
        service.metrics().checkViolations.increment();
        readOldestOnline();
        WalletStatus status = classify(state, op.request(), service.oldestOnline());
        if (status != WalletStatus.OUTCOME_UNKNOWN) {
            return status;
        }
        String constraint = constraintOf(e);
        if (constraint != null) {
            service.metrics().constraintViolations.increment();
            warn(Level.SEVERE, op, e, "vi phạm ràng buộc " + constraint + ", cần người vận hành sửa dữ liệu");
        } else if (beyondPartitions(op.request())) {
            warn(Level.SEVERE, op, e, "mã thuộc tháng chưa có phân vùng tạo trước; kiểm đồng hồ nơi sinh mã");
        } else {
            service.requestMaintenance();
            warn(Level.WARNING, op, e, "thiếu phân vùng tháng, đã gọi bảo trì");
        }
        return status;
    }

    /** Tên ràng buộc bị vi phạm theo báo lỗi của PostgreSQL; {@code null} nếu lỗi không gắn với ràng buộc nào. */
    static String constraintOf(SQLException e) {
        return e instanceof PSQLException p && p.getServerErrorMessage() != null
                ? p.getServerErrorMessage().getConstraint() : null;
    }

    /** Mã mang thời điểm từ mốc hết phân vùng đã tạo trở đi: bảo trì không tạo xa như vậy. */
    private boolean beyondPartitions(WalletRequest request) {
        long coveredUntil = service.metrics().partitionsCoveredUntilMillis();
        return coveredUntil > 0 && Uuid7.isV7(request.txId()) && Uuid7.timestampMillis(request.txId()) >= coveredUntil;
    }

    /**
     * Phân loại lỗi của một lệnh đã rollback (W0b). Chỉ trả kết quả cuối khi chắc chắn: 23514 với mã cũ hơn phân vùng
     * trực tuyến cũ nhất là hết hạn, cùng quy tắc với kiểm tra đầu vào (ADR-0009). 23514 với mã còn trong cửa sổ có thể
     * là thiếu phân vùng tháng hoặc vi phạm CHECK khác; 23505 thô là hai lệnh cùng mã đua từ hai phân vùng. Cả hai trả
     * {@code OUTCOME_UNKNOWN}: gửi lại cùng mã sẽ chạy đúng một lần, hoặc nhận DUPLICATE/MISMATCH kèm trạng thái.
     */
    static WalletStatus classify(String sqlState, WalletRequest request, UUID oldestOnline) {
        if (CHECK_VIOLATION.equals(sqlState)) {
            WalletStatus expired = PgWalletService.expiredBefore(request, oldestOnline);
            if (expired != null) {
                return expired;
            }
        }
        return WalletStatus.OUTCOME_UNKNOWN;
    }

    /** Đọc mốc trực tuyến cũ nhất trên kết nối của làn, tối đa một lần mỗi giây. */
    private void readOldestOnline() {
        long now = service.clock().nanos();
        if (oldestRead && now - oldestReadAt < OLDEST_REFRESH_NANOS) {
            return;
        }
        try {
            try (ResultSet rs = ps("SELECT bzn_wallet_oldest_online()").executeQuery()) {
                if (rs.next() && rs.getObject(1) != null) {
                    service.noteOldestOnline(rs.getObject(1, UUID.class));
                }
            }
            conn().rollback();
            oldestRead = true; // chỉ tính lần đọc thành công, để lỗi kế tiếp còn đọc lại được
            oldestReadAt = now;
        } catch (SQLException e) {
            resetAfter(e);
            LOG.log(Level.FINE, "oldest online", e);
        }
    }

    private void warn(Level level, Op op, SQLException e, String reason) {
        long now = service.clock().nanos();
        if (warned && now - warnedAt < WARN_EVERY_NANOS) {
            warningsSuppressed++;
            return;
        }
        LOG.log(level, "lane " + index + ": lệnh " + op.request().txId() + " lỗi " + e.getSQLState() + " (" + reason
                + "), trả OUTCOME_UNKNOWN" + (warningsSuppressed > 0 ? "; bỏ qua " + warningsSuppressed
                + " lỗi trong 10 giây trước" : ""), e);
        warned = true;
        warnedAt = now;
        warningsSuppressed = 0;
    }
}
