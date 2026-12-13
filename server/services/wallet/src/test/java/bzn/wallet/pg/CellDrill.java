package bzn.wallet.pg;

import static bzn.wallet.pg.WalletDb.CHIP;
import static bzn.wallet.pg.WalletDb.GAME;
import static bzn.wallet.pg.WalletDb.POT;
import static bzn.wallet.pg.WalletDb.VND;

import bzn.core.id.Uuid7Generator;
import bzn.core.time.Clock;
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
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.SplittableRandom;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicLongArray;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;
import java.util.function.LongConsumer;

/**
 * Diễn tập S5 trên ô thử (CloudNativePG, {@code deploy/cell-local}): chạy Wallet Service thật trên DB của ô, ghi lại
 * <b>mọi</b> giao dịch đã báo thành công, rồi sau sự cố đối chiếu từng giao dịch và từng số dư trên DB chính hiện tại
 * (T-S5-1..3, T-S5-5).
 *
 * <pre>
 *   setup --players N                    migration, tài khoản cộng dồn, N người chơi × 2 loại tiền (bỏ qua nếu đã có)
 *   run --seconds S --clients C [--lanes L] [--verify-timeout-s T]
 *   run --seconds S --rate R --max-inflight N [--lanes L] [--verify-timeout-s T]
 * </pre>
 *
 * Kết nối: biến môi trường {@code BZN_JDBC_URL} (khoá {@code jdbc-uri} của secret {@code wallet-db-app} do
 * CloudNativePG tạo; URL đã chứa user/mật khẩu nên không in ra). {@code BZN_JDBC_DATABASE} có thể chọn cơ sở dữ liệu
 * khác trên cùng dịch vụ. Kết quả: một dòng {@code DRILL_RESULT {json}} và dòng tiến độ {@code DRILL_TICK} mỗi giây
 * (số lệnh xong, số lần gửi lại, mốc sự cố).
 *
 * <p>Đối chiếu sau khi chạy:
 * <ul>
 *   <li>mỗi giao dịch đã báo thành công (OK/DUPLICATE ở trạng thái dứt khoát) phải có trong {@code tx_registry};
 *   <li>available + held của từng tài khoản người chơi = số đầu + mọi thay đổi đã báo thành công (trừ tài khoản có lệnh
 *       chưa rõ kết quả khi dừng, được đếm riêng);
 *   <li>bất biến của sổ ({@link WalletDb#violations()}).
 * </ul>
 */
public final class CellDrill {

    private static final Uuid7Generator IDS = Uuid7Generator.system();
    private static final long FIRST = 1_000_000;
    private static final long INITIAL = 1_000_000_000;
    private static final int MAX_SCHEDULED = 1_200_000;

    private final WalletDb db;
    private int players;
    private AtomicLongArray model;
    private final Map<UUID, TxState> acked = new ConcurrentHashMap<>();
    private final Set<Integer> unresolved = ConcurrentHashMap.newKeySet();
    private final AtomicLong ok = new AtomicLong();
    private final AtomicLong okInWindow = new AtomicLong();
    private final AtomicLong retries = new AtomicLong();
    private final AtomicLong rejected = new AtomicLong();
    private final AtomicLong errors = new AtomicLong();
    private final AtomicLong lastOkNanos = new AtomicLong();
    private final ConcurrentLinkedQueue<long[]> latencyChunks = new ConcurrentLinkedQueue<>();
    private volatile PgWalletService service;
    private long startNanos;
    private long runEnd;

    private record FixedRateResult(int rate, int maxInFlight, FixedRateLoad.Dispatches dispatches, long completedInWindow,
                                   long[] completionMicros, long[] dispatchMicros) {
        String json(int seconds, long walletInWindow) {
            return String.format(Locale.ROOT,
                    "{\"rate\":%d,\"maxInFlight\":%d,\"offered\":%d,\"started\":%d,\"capacityDrops\":%d,"
                            + "\"scheduleMisses\":%d,\"businessCompleted\":%d,\"businessInWindow\":%d,"
                            + "\"businessPerSec\":%.3f,\"walletInWindow\":%d,\"walletPerSec\":%.3f,"
                            + "\"businessLatencyMs\":%s,\"dispatchLatencyMs\":%s}",
                    rate, maxInFlight, dispatches.offered(), dispatches.started(), dispatches.capacityDrops(),
                    dispatches.scheduleMisses(), completionMicros.length, completedInWindow,
                    completedInWindow / (double) seconds, walletInWindow, walletInWindow / (double) seconds,
                    latencyJson(completionMicros), latencyJson(dispatchMicros));
        }
    }

    private CellDrill(WalletDb db) {
        this.db = db;
    }

    public static void main(String[] args) throws Exception {
        String url = System.getenv("BZN_JDBC_URL");
        if (url == null || url.isBlank()) {
            throw new IllegalArgumentException("thiếu BZN_JDBC_URL");
        }
        Map<String, String> opt = options(args);
        WalletDb db = new WalletDb(url, null, null);
        String database = System.getenv("BZN_JDBC_DATABASE");
        if (database != null) {
            if (!database.matches("[a-z][a-z0-9_]{0,62}")) {
                throw new IllegalArgumentException("BZN_JDBC_DATABASE không hợp lệ");
            }
            db.ds.setDatabaseName(database);
        }
        // Không treo vô hạn trên kết nối tới bản chính đã chết (node dừng: không có RST).
        db.ds.setConnectTimeout(5);
        db.ds.setSocketTimeout(15);
        db.ds.setTcpKeepAlive(true);
        CellDrill drill = new CellDrill(db);
        switch (args.length == 0 ? "" : args[0]) {
            case "setup" -> drill.setup(Integer.parseInt(opt.getOrDefault("players", "20000")));
            case "run" -> drill.run(Integer.parseInt(opt.getOrDefault("seconds", "60")),
                    Integer.parseInt(opt.getOrDefault("clients", "64")),
                    Integer.parseInt(opt.getOrDefault("lanes", "8")),
                    Integer.parseInt(opt.getOrDefault("verify-timeout-s", "600")),
                    Integer.parseInt(opt.getOrDefault("rate", "0")),
                    Integer.parseInt(opt.getOrDefault("max-inflight", "256")));
            default -> throw new IllegalArgumentException(
                    "usage: setup --players N | run --seconds S [--clients C | --rate R --max-inflight N]");
        }
        System.exit(0);
    }

    private static Map<String, String> options(String[] args) {
        Map<String, String> m = new HashMap<>();
        for (int i = 1; i < args.length; i += 2) {
            if (i + 1 >= args.length || !args[i].startsWith("--") || args[i + 1].startsWith("--")) {
                throw new IllegalArgumentException("tham số sai: " + args[i]);
            }
            m.put(args[i].substring(2), args[i + 1]);
        }
        return m;
    }

    private static void out(String line) {
        System.out.println(line);
        System.out.flush();
    }

    // ---------------------------------------------------------------- setup

    private void setup(int n) throws SQLException {
        try (Connection c = db.connect(); Statement s = c.createStatement();
             ResultSet rs = s.executeQuery("SELECT to_regclass('public.account') IS NOT NULL")) {
            rs.next();
            if (rs.getBoolean(1) && db.count("SELECT count(*) FROM account WHERE kind = 1") > 0) {
                out("DRILL_SETUP {\"skipped\":true,\"players\":" + db.count(
                        "SELECT count(*) FROM account WHERE kind = 1 AND currency = 1") + "}");
                return;
            }
        }
        long t = System.nanoTime();
        db.migrate();
        db.openPlayers(FIRST, FIRST + n - 1, VND, INITIAL);
        db.openPlayers(FIRST, FIRST + n - 1, CHIP, INITIAL);
        out("DRILL_SETUP {\"skipped\":false,\"players\":" + n + ",\"ms\":" + (System.nanoTime() - t) / 1_000_000 + "}");
    }

    // ---------------------------------------------------------------- run

    private int idx(long user, int currency) {
        return (int) (user - FIRST) * 2 + (currency - 1);
    }

    private void loadModel() throws SQLException {
        players = (int) db.count("SELECT count(*) FROM account WHERE kind = 1 AND currency = 1");
        model = new AtomicLongArray(players * 2);
        try (Connection c = db.connect()) {
            for (int cur : new int[] {VND, CHIP}) {
                for (long u = FIRST; u < FIRST + players; u += 10_000) {
                    long to = Math.min(FIRST + players, u + 10_000);
                    try (PreparedStatement ps = c.prepareStatement(
                            "SELECT account_id, available + held FROM account WHERE account_id = ANY(?)")) {
                        UUID[] ids = new UUID[(int) (to - u)];
                        Map<UUID, Long> back = new HashMap<>();
                        for (long x = u; x < to; x++) {
                            UUID id = AccountIds.player(x, cur);
                            ids[(int) (x - u)] = id;
                            back.put(id, x);
                        }
                        ps.setArray(1, c.createArrayOf("uuid", ids));
                        try (ResultSet rs = ps.executeQuery()) {
                            while (rs.next()) {
                                long user = back.get(rs.getObject(1, UUID.class));
                                model.set(idx(user, cur), rs.getLong(2));
                            }
                        }
                    }
                }
            }
        }
    }

    private static boolean committed(WalletResult r) {
        return (r.status() == WalletStatus.OK || r.status() == WalletStatus.DUPLICATE)
                && (r.state() == TxState.COMMITTED || r.state() == TxState.POSTED);
    }

    /** Gửi tới khi có kết quả dứt khoát; OUTCOME_UNKNOWN → gửi lại cùng mã (idempotent). Null nếu hết hạn mà chưa rõ. */
    private WalletResult call(WalletRequest r, long deadlineNanos, long t0, LongConsumer latency) throws Exception {
        while (true) {
            long timeLeft = deadlineNanos - System.nanoTime();
            if (timeLeft <= 0) {
                return null;
            }
            WalletResult res;
            try {
                res = service.submitScheduled(r, t0).get(Math.min(timeLeft, TimeUnit.SECONDS.toNanos(30)), TimeUnit.NANOSECONDS);
            } catch (TimeoutException e) {
                res = WalletResult.of(WalletStatus.OUTCOME_UNKNOWN);
            }
            if (res.status() != WalletStatus.OUTCOME_UNKNOWN && res.status() != WalletStatus.NOT_OWNER
                    && res.status() != WalletStatus.OVERLOADED) {
                latency.accept(Math.max(1, (System.nanoTime() - t0) / 1_000));
                return res;
            }
            retries.incrementAndGet();
            if (System.nanoTime() > deadlineNanos) {
                return null;
            }
            TimeUnit.NANOSECONDS.sleep(Math.max(0, Math.min(TimeUnit.MILLISECONDS.toNanos(50),
                    deadlineNanos - System.nanoTime())));
        }
    }

    private void client(int id, AtomicBoolean stop, long hardDeadline) throws Exception {
        SplittableRandom rnd = new SplittableRandom(id);
        long[] lat = new long[1 << 16];
        int[] latN = {0};
        LongConsumer sample = micros -> {
            if (latN[0] < lat.length) {
                lat[latN[0]++] = micros;
            }
        };
        try {
            while (!stop.get()) {
                action(rnd, hardDeadline, System.nanoTime(), sample);
                if (System.nanoTime() >= hardDeadline) {
                    return;
                }
            }
        } finally {
            latencyChunks.add(Arrays.copyOf(lat, latN[0]));
        }
    }

    private boolean action(SplittableRandom rnd, long deadline, long scheduled, LongConsumer sample) throws Exception {
        long user = FIRST + rnd.nextInt(players);
        int cur = rnd.nextInt(5) == 0 ? CHIP : VND;
        int i = idx(user, cur);
        long bet = 100 + rnd.nextInt(901);
        if (rnd.nextInt(100) < 70) {
            long win = rnd.nextInt(4) == 0 ? bet * rnd.nextInt(5) : 0;
            var spin = new WalletRequest.Spin(IDS.next(), IDS.next(), user, cur, GAME, POT, bet, win, bet / 100);
            WalletResult r = call(spin, deadline, scheduled, sample);
            if (r == null || !committed(r)) {
                trackFailure(r, i);
                return false;
            }
            model.addAndGet(i, win - bet);
            acked.put(spin.txId(), TxState.COMMITTED);
            okNow();
            return true;
        }
        var hold = new WalletRequest.Hold(IDS.next(), user, cur, GAME, bet, Clock.system().millis() + 600_000);
        WalletResult r = call(hold, deadline, scheduled, sample);
        if (r == null || r.state() != TxState.PENDING
                || r.status() != WalletStatus.OK && r.status() != WalletStatus.DUPLICATE) {
            trackFailure(r, i);
            return false;
        }
        acked.put(hold.txId(), TxState.PENDING);
        okNow();
        long payout = rnd.nextBoolean() ? bet * 2 : 0;
        WalletResult settled = call(new WalletRequest.Settle(hold.txId(), user, payout), deadline, System.nanoTime(),
                sample);
        if (settled == null || !committed(settled)) {
            trackFailure(settled, i);
            return false;
        }
        model.addAndGet(i, payout - bet);
        acked.put(hold.txId(), TxState.POSTED);
        okNow();
        return true;
    }

    private void trackFailure(WalletResult result, int account) {
        if (result == null) {
            unresolved.add(account);
        } else {
            count(result);
        }
    }

    private void okNow() {
        ok.incrementAndGet();
        long now = System.nanoTime();
        lastOkNanos.accumulateAndGet(now, Math::max);
        if (now - runEnd < 0) {
            okInWindow.incrementAndGet();
        }
    }

    private void count(WalletResult r) {
        if (r.status() == WalletStatus.INSUFFICIENT_FUNDS || r.state() == TxState.REJECTED) {
            rejected.incrementAndGet();
        } else {
            errors.incrementAndGet();
        }
    }

    private PgWalletService newService(int lanes) throws SQLException {
        // Không relay outbox (publisher null): diễn tập chỉ đo đường ghi tiền.
        return new PgWalletService(db.ds,
                PgWalletService.Config.defaults("cell-drill-" + ProcessHandle.current().pid()).withLanes(lanes),
                Clock.system(), null).measureEvery(Integer.getInteger("bzn.measureEvery", 0)).start();
    }

    private void run(int seconds, int clients, int lanes, int verifyTimeoutS, int rate, int maxInFlight)
            throws Exception {
        if (seconds <= 0 || clients <= 0 || lanes <= 0 || verifyTimeoutS <= 0 || rate < 0 || maxInFlight <= 0) {
            throw new IllegalArgumentException("tham số tải phải dương hoặc rate=0 cho vòng kín");
        }
        if ((long) seconds * rate > MAX_SCHEDULED) {
            throw new IllegalArgumentException("bộ đệm mẫu vòng mở tối đa " + MAX_SCHEDULED + " lượt đo");
        }
        loadModel();
        service = newService(lanes);
        FixedRateResult fixed = null;
        long[] stall = {-1, -1};
        double runSeconds;
        try {
            if (rate > 0) {
                fixed = runFixed(seconds, rate, maxInFlight);
            } else {
                stall = runClosed(seconds, clients);
            }
            runSeconds = Math.max(seconds, (System.nanoTime() - startNanos) / 1e9);
        } finally {
            service.close();
        }
        out("DRILL_METRICS " + service.metrics());
        out("DRILL_STAGES " + service.metrics().stages());
        verify(seconds, rate > 0 ? 0 : clients, lanes, runSeconds, stall[0], stall[1], verifyTimeoutS, fixed);
    }

    private void startWindow(int seconds) {
        startNanos = System.nanoTime();
        runEnd = startNanos + TimeUnit.SECONDS.toNanos(seconds);
        lastOkNanos.set(startNanos);
    }

    private FixedRateResult runFixed(int seconds, int rate, int maxInFlight) {
        int offered = seconds * rate;
        long[] dispatch = new long[offered];
        long[] completion = new long[offered];
        long[] api = new long[offered * 2]; // một lượt có nhiều nhất hai lệnh ví dứt khoát
        var within = new AtomicLong();
        var failed = new AtomicReference<Exception>();
        FixedRateLoad.Dispatches sent;
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            startWindow(seconds);
            long deadline = runEnd + TimeUnit.SECONDS.toNanos(60);
            sent = FixedRateLoad.dispatch(startNanos, seconds, rate, maxInFlight, pool, System::nanoTime,
                    LockSupport::parkNanos, (seq, target) -> {
                        int slot = (int) seq;
                        dispatch[slot] = Math.max(1, (System.nanoTime() - target) / 1_000);
                        if (failed.get() != null) {
                            return;
                        }
                        try {
                            LongConsumer samples = new LongConsumer() {
                                private int next = slot * 2;

                                @Override
                                public void accept(long micros) {
                                    api[next++] = micros;
                                }
                            };
                            if (action(new SplittableRandom(seq), deadline, target, samples)) {
                                long now = System.nanoTime();
                                completion[slot] = Math.max(1, (now - target) / 1_000);
                                if (now - runEnd < 0) {
                                    within.incrementAndGet();
                                }
                            }
                        } catch (Exception e) {
                            failed.compareAndSet(null, e);
                        }
                    });
        }
        if (failed.get() != null) {
            throw new IllegalStateException("lượt đo vòng mở thất bại", failed.get());
        }
        latencyChunks.add(Arrays.stream(api).filter(value -> value != 0).toArray());
        return new FixedRateResult(rate, maxInFlight, sent, within.get(), sortedMeasurements(completion),
                sortedMeasurements(dispatch));
    }

    private static long[] sortedMeasurements(long[] samples) {
        return Arrays.stream(samples).filter(value -> value != 0).sorted().toArray();
    }

    private long[] runClosed(int seconds, int clients) throws Exception {
        startWindow(seconds);
        AtomicBoolean stop = new AtomicBoolean();
        // Lệnh đang dở khi hết giờ được gửi lại thêm tối đa 60 giây; sau đó coi là chưa rõ.
        long hardDeadline = runEnd + TimeUnit.SECONDS.toNanos(60);
        List<Future<?>> tasks = new ArrayList<>();
        long maxStallMs = 0;
        long stallStartMs = -1;
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int c = 0; c < clients; c++) {
                int id = c;
                tasks.add(pool.submit(() -> {
                    client(id, stop, hardDeadline);
                    return null;
                }));
            }
            long prevOk = 0;
            long prevRetries = 0;
            for (int s = 1; System.nanoTime() < runEnd; s++) {
                Thread.sleep(1000);
                long nowOk = ok.get();
                long nowRetries = retries.get();
                long sinceOkMs = (System.nanoTime() - lastOkNanos.get()) / 1_000_000;
                long tMs = (System.nanoTime() - startNanos) / 1_000_000;
                if (sinceOkMs > maxStallMs) {
                    maxStallMs = sinceOkMs;
                    stallStartMs = tMs - sinceOkMs;
                }
                out(String.format(Locale.ROOT, "DRILL_TICK t=%d ok/s=%d retries/s=%d since_last_ok_ms=%d", s,
                        nowOk - prevOk, nowRetries - prevRetries, sinceOkMs));
                prevOk = nowOk;
                prevRetries = nowRetries;
            }
            stop.set(true);
            for (Future<?> f : tasks) {
                f.get();
            }
        }
        return new long[] {maxStallMs, stallStartMs};
    }

    // ---------------------------------------------------------------- verify

    private void waitForPrimary(int timeoutS) throws InterruptedException {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutS);
        while (true) {
            try (Connection c = db.connect(); Statement s = c.createStatement();
                 ResultSet rs = s.executeQuery("SELECT pg_is_in_recovery()")) {
                rs.next();
                if (!rs.getBoolean(1)) {
                    return;
                }
            } catch (SQLException e) {
                // chưa có bản chính
            }
            if (System.nanoTime() > end) {
                throw new IllegalStateException("không có bản chính sau " + timeoutS + " giây");
            }
            Thread.sleep(1000);
        }
    }

    private void verify(int seconds, int clients, int lanes, double runSeconds, long maxStallMs, long stallStartMs,
                        int verifyTimeoutS, FixedRateResult fixed) throws Exception {
        waitForPrimary(verifyTimeoutS);
        // Sau thời gian đo, đối soát quét toàn sổ nên dùng hạn đọc riêng với đường phục vụ.
        db.ds.setSocketTimeout(verifyTimeoutS);
        if (fixed != null) {
            // Chỉ làm trên cụm đo tải ổn định. Lượt diễn tập chuyển dự phòng giữ bước đối soát chỉ đọc.
            db.exec("ANALYZE account, tx_registry, ledger_entry, aggregate_pending");
        }
        List<Map.Entry<UUID, TxState>> all = new ArrayList<>(acked.entrySet());
        long missing = 0;
        long wrongState = 0;
        List<String> missingExamples = new ArrayList<>();
        List<String> stateExamples = new ArrayList<>();
        try (Connection c = db.connect()) {
            for (List<Map.Entry<UUID, TxState>> chunk : chunks(all)) {
                Array ids = c.createArrayOf("uuid", chunk.stream().map(Map.Entry::getKey).toArray(UUID[]::new));
                Array states = c.createArrayOf("int2",
                        chunk.stream().map(e -> (short) e.getValue().code()).toArray(Short[]::new));
                try (PreparedStatement ps = c.prepareStatement(
                        """
                        SELECT x.id, x.expected, t.state
                        FROM unnest(?::uuid[], ?::smallint[]) AS x(id, expected)
                        LEFT JOIN tx_registry t ON t.tx_id = x.id
                        WHERE t.tx_id IS NULL OR (t.state <> x.expected AND NOT (x.expected = 1 AND t.state IN (2, 5)))
                        """)) {
                    ps.setArray(1, ids);
                    ps.setArray(2, states);
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            int actual = rs.getInt(3);
                            if (rs.wasNull()) {
                                missing++;
                                if (missingExamples.size() < 5) {
                                    missingExamples.add(rs.getString(1));
                                }
                            } else {
                                wrongState++;
                                if (stateExamples.size() < 5) {
                                    stateExamples.add(rs.getString(1) + " expected=" + rs.getInt(2) + " db=" + actual);
                                }
                            }
                        }
                    }
                }
            }
        }
        long mismatched = 0;
        List<String> mismatchExamples = new ArrayList<>();
        try (Connection c = db.connect();
             PreparedStatement ps = c.prepareStatement("SELECT account_id, available + held FROM account WHERE kind = 1");
             ResultSet rs = ps.executeQuery()) {
            Map<UUID, Integer> index = new HashMap<>();
            for (long u = FIRST; u < FIRST + players; u++) {
                index.put(AccountIds.player(u, VND), idx(u, VND));
                index.put(AccountIds.player(u, CHIP), idx(u, CHIP));
            }
            while (rs.next()) {
                Integer i = index.get(rs.getObject(1, UUID.class));
                if (i == null || unresolved.contains(i)) {
                    continue;
                }
                if (rs.getLong(2) != model.get(i)) {
                    mismatched++;
                    if (mismatchExamples.size() < 5) {
                        mismatchExamples.add(rs.getString(1) + " db=" + rs.getLong(2) + " model=" + model.get(i));
                    }
                }
            }
        }
        List<String> violations = db.violations();
        long[] lat = latencies();
        String result = String.format(Locale.ROOT,
                "{\"seconds\":%d,\"clients\":%d,\"lanes\":%d,\"players\":%d,\"runSeconds\":%.1f,"
                        + "\"okOps\":%d,\"okPerSec\":%.0f,\"retries\":%d,\"rejected\":%d,\"errors\":%d,"
                        + "\"ackedTx\":%d,\"missingAckedTx\":%d,\"missingExamples\":%s,"
                        + "\"ackStateMismatches\":%d,\"ackStateExamples\":%s,"
                        + "\"balanceMismatches\":%d,\"mismatchExamples\":%s,\"unresolvedAccounts\":%d,"
                        + "\"invariantViolations\":%d,\"violationExamples\":%s,"
                        + "\"maxStallMs\":%d,\"stallStartMs\":%d,"
                        + "\"latencyMs\":%s,\"fixedRate\":%s}",
                seconds, clients, lanes, players, runSeconds, ok.get(),
                fixed == null ? ok.get() / runSeconds : okInWindow.get() / (double) seconds, retries.get(),
                rejected.get(), errors.get(), all.size(), missing, json(missingExamples), wrongState,
                json(stateExamples), mismatched,
                json(mismatchExamples), unresolved.size(), violations.size(),
                json(violations.subList(0, Math.min(5, violations.size()))), maxStallMs, stallStartMs,
                latencyJson(lat), fixed == null ? "null" : fixed.json(seconds, okInWindow.get()));
        out("DRILL_RESULT " + result);
    }

    private static <T> List<List<T>> chunks(List<T> entries) {
        var chunks = new ArrayList<List<T>>();
        for (int from = 0; from < entries.size(); from += 20_000) {
            chunks.add(entries.subList(from, Math.min(entries.size(), from + 20_000)));
        }
        return chunks;
    }

    private long[] latencies() {
        int n = 0;
        for (long[] c : latencyChunks) {
            n += c.length;
        }
        long[] all = new long[n];
        int i = 0;
        for (long[] c : latencyChunks) {
            System.arraycopy(c, 0, all, i, c.length);
            i += c.length;
        }
        Arrays.sort(all);
        return all;
    }

    private static double pct(long[] sorted, double q) {
        if (sorted.length == 0) {
            return 0;
        }
        return sorted[(int) Math.ceil(q * sorted.length) - 1] / 1000.0;
    }

    private static String latencyJson(long[] sorted) {
        return String.format(Locale.ROOT, "{\"p50\":%.3f,\"p99\":%.3f,\"p999\":%.3f,\"max\":%.3f}",
                pct(sorted, 0.50), pct(sorted, 0.99), pct(sorted, 0.999),
                sorted.length == 0 ? 0 : sorted[sorted.length - 1] / 1000.0);
    }

    private static String json(List<String> items) {
        StringBuilder b = new StringBuilder("[");
        for (int i = 0; i < items.size(); i++) {
            if (i > 0) {
                b.append(',');
            }
            b.append('"').append(items.get(i).replace("\\", "\\\\").replace("\"", "'")).append('"');
        }
        return b.append(']').toString();
    }
}
