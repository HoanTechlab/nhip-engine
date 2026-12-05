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

/**
 * Diễn tập S5 trên ô thử (CloudNativePG, {@code deploy/cell-local}): chạy Wallet Service thật trên DB của ô, ghi lại
 * <b>mọi</b> giao dịch đã báo thành công, rồi sau sự cố đối chiếu từng giao dịch và từng số dư trên DB chính hiện tại
 * (T-S5-1..3, T-S5-5).
 *
 * <pre>
 *   setup --players N                    migration, tài khoản cộng dồn, N người chơi × 2 loại tiền (bỏ qua nếu đã có)
 *   run --seconds S --clients C [--lanes L] [--verify-timeout-s T]
 * </pre>
 *
 * Kết nối: biến môi trường {@code BZN_JDBC_URL} (khoá {@code jdbc-uri} của secret {@code wallet-db-app} do
 * CloudNativePG tạo; URL đã chứa user/mật khẩu nên không in ra). Kết quả: một dòng {@code DRILL_RESULT {json}} và
 * dòng tiến độ {@code DRILL_TICK} mỗi giây (số lệnh xong, số lần gửi lại, mốc sự cố).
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

    private final WalletDb db;
    private int players;
    private AtomicLongArray model;
    private final ConcurrentLinkedQueue<UUID> acked = new ConcurrentLinkedQueue<>();
    private final Set<Integer> unresolved = ConcurrentHashMap.newKeySet();
    private final AtomicLong ok = new AtomicLong();
    private final AtomicLong retries = new AtomicLong();
    private final AtomicLong rejected = new AtomicLong();
    private final AtomicLong errors = new AtomicLong();
    private final AtomicLong lastOkNanos = new AtomicLong();
    private final ConcurrentLinkedQueue<long[]> latencyChunks = new ConcurrentLinkedQueue<>();
    private volatile PgWalletService service;
    private long startNanos;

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
                    Integer.parseInt(opt.getOrDefault("verify-timeout-s", "600")));
            default -> throw new IllegalArgumentException("usage: setup --players N | run --seconds S --clients C");
        }
        System.exit(0);
    }

    private static Map<String, String> options(String[] args) {
        Map<String, String> m = new HashMap<>();
        for (int i = 1; i + 1 < args.length; i += 2) {
            if (!args[i].startsWith("--")) {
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
    private WalletResult call(WalletRequest r, long deadlineNanos, long[] lat, int[] latN) throws Exception {
        long t0 = System.nanoTime();
        while (true) {
            WalletResult res;
            try {
                res = service.submit(r).get(30, TimeUnit.SECONDS);
            } catch (TimeoutException e) {
                res = WalletResult.of(WalletStatus.OUTCOME_UNKNOWN);
            }
            if (res.status() != WalletStatus.OUTCOME_UNKNOWN && res.status() != WalletStatus.NOT_OWNER) {
                long now = System.nanoTime();
                if (latN[0] < lat.length) {
                    lat[latN[0]++] = (now - t0) / 1_000;
                }
                return res;
            }
            retries.incrementAndGet();
            if (System.nanoTime() > deadlineNanos) {
                return null;
            }
            Thread.sleep(50);
        }
    }

    private void client(int id, AtomicBoolean stop, long hardDeadline) throws Exception {
        SplittableRandom rnd = new SplittableRandom(id);
        long[] lat = new long[1 << 16];
        int[] latN = {0};
        try {
            while (!stop.get()) {
                long user = FIRST + rnd.nextInt(players);
                int cur = rnd.nextInt(5) == 0 ? CHIP : VND;
                int i = idx(user, cur);
                long bet = 100 + rnd.nextInt(901);
                if (rnd.nextInt(100) < 70) {
                    long win = rnd.nextInt(4) == 0 ? bet * rnd.nextInt(5) : 0;
                    WalletRequest.Spin spin = new WalletRequest.Spin(IDS.next(), IDS.next(), user, cur, GAME, POT,
                            bet, win, bet / 100);
                    WalletResult r = call(spin, hardDeadline, lat, latN);
                    if (r == null) {
                        unresolved.add(i);
                        return;
                    }
                    if (committed(r)) {
                        model.addAndGet(i, win - bet);
                        acked.add(spin.txId());
                        okNow();
                    } else {
                        count(r);
                    }
                } else {
                    WalletRequest.Hold h = new WalletRequest.Hold(IDS.next(), user, cur, GAME, bet,
                            Clock.system().millis() + 600_000);
                    WalletResult r = call(h, hardDeadline, lat, latN);
                    if (r == null) {
                        unresolved.add(i);
                        return;
                    }
                    if (!(r.status() == WalletStatus.OK
                            || r.status() == WalletStatus.DUPLICATE && r.state() == TxState.PENDING)) {
                        count(r);
                        continue;
                    }
                    acked.add(h.txId()); // khoản giữ đã báo thành công: phải còn (PENDING hoặc đã chốt)
                    okNow();
                    long payout = rnd.nextBoolean() ? bet * 2 : 0;
                    WalletResult st = call(new WalletRequest.Settle(h.txId(), user, payout), hardDeadline, lat, latN);
                    if (st == null) {
                        unresolved.add(i);
                        return;
                    }
                    if (committed(st)) {
                        model.addAndGet(i, payout - bet);
                        okNow();
                    } else {
                        count(st);
                    }
                }
            }
        } finally {
            latencyChunks.add(Arrays.copyOf(lat, latN[0]));
        }
    }

    private void okNow() {
        ok.incrementAndGet();
        lastOkNanos.set(System.nanoTime());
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
                Clock.system(), null).start();
    }

    private void run(int seconds, int clients, int lanes, int verifyTimeoutS) throws Exception {
        loadModel();
        service = newService(lanes);
        startNanos = System.nanoTime();
        lastOkNanos.set(startNanos);
        AtomicBoolean stop = new AtomicBoolean();
        long runEnd = startNanos + TimeUnit.SECONDS.toNanos(seconds);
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
        double runSeconds = (System.nanoTime() - startNanos) / 1e9;
        service.close();
        out("DRILL_METRICS " + service.metrics());
        verify(seconds, clients, lanes, runSeconds, maxStallMs, stallStartMs, verifyTimeoutS);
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
                        int verifyTimeoutS) throws Exception {
        waitForPrimary(verifyTimeoutS);
        List<UUID> all = new ArrayList<>(acked);
        long missing = 0;
        List<String> missingExamples = new ArrayList<>();
        try (Connection c = db.connect()) {
            for (int from = 0; from < all.size(); from += 20_000) {
                UUID[] chunk = all.subList(from, Math.min(all.size(), from + 20_000)).toArray(new UUID[0]);
                Array arr = c.createArrayOf("uuid", chunk);
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT x FROM unnest(?::uuid[]) x WHERE NOT EXISTS (SELECT 1 FROM tx_registry t WHERE t.tx_id = x)")) {
                    ps.setArray(1, arr);
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            missing++;
                            if (missingExamples.size() < 5) {
                                missingExamples.add(rs.getString(1));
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
                        + "\"balanceMismatches\":%d,\"mismatchExamples\":%s,\"unresolvedAccounts\":%d,"
                        + "\"invariantViolations\":%d,\"violationExamples\":%s,"
                        + "\"maxStallMs\":%d,\"stallStartMs\":%d,"
                        + "\"latencyMs\":{\"p50\":%.1f,\"p99\":%.1f,\"p999\":%.1f,\"max\":%.1f}}",
                seconds, clients, lanes, players, runSeconds, ok.get(), ok.get() / runSeconds, retries.get(),
                rejected.get(), errors.get(), all.size(), missing, json(missingExamples), mismatched,
                json(mismatchExamples), unresolved.size(), violations.size(),
                json(violations.subList(0, Math.min(5, violations.size()))), maxStallMs, stallStartMs,
                pct(lat, 0.50), pct(lat, 0.99), pct(lat, 0.999), lat.length == 0 ? 0 : lat[lat.length - 1] / 1000.0);
        out("DRILL_RESULT " + result);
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
        return sorted[(int) Math.min(sorted.length - 1, Math.floor(q * sorted.length))] / 1000.0;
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
