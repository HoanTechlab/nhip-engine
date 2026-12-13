package bzn.wallet.pg;

import static bzn.wallet.pg.WalletDb.CHIP;
import static bzn.wallet.pg.WalletDb.GAME;
import static bzn.wallet.pg.WalletDb.POT;
import static bzn.wallet.pg.WalletDb.VND;
import static org.assertj.core.api.Assertions.assertThat;

import bzn.core.id.Uuid7Generator;
import bzn.core.time.Clock;
import bzn.testkit.containers.BznContainers;
import bzn.wallet.api.TxState;
import bzn.wallet.api.WalletRequest;
import bzn.wallet.api.WalletResult;
import bzn.wallet.api.WalletStatus;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.SplittableRandom;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicLongArray;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * T-S3-6: tải hỗn hợp qua API của Wallet Service trên PostgreSQL 18.7 ghi bền (fsync bật). Đo số lệnh/giây và độ trễ
 * p50/p99/p99.9 cùng lúc; giữa chừng giết node (ngắt mọi kết nối), node mới rào lại, khách gửi lại lệnh chưa rõ kết
 * quả. Cuối cùng kiểm bất biến của sổ và so từng tài khoản với mô hình phía khách.
 */
@Tag("load")
class WalletLoadTest {

    private static final Uuid7Generator IDS = Uuid7Generator.system();

    private static int intProp(String k, int def) {
        return Integer.parseInt(System.getProperty("load." + k, Integer.toString(def)));
    }

    private final int players = intProp("players", 100_000);
    private final int seconds = intProp("seconds", 60);
    private final int clients = intProp("clients", 512);
    private final int lanes = intProp("lanes", 16);
    private final int maxBatch = intProp("maxBatch", 64);
    private final int lingerMicros = intProp("lingerMicros", 0);
    private final int pgCpus = intProp("pgCpus", 4);
    private final boolean crash = Boolean.parseBoolean(System.getProperty("load.crash", "true"));
    /** 0: vòng kín (mỗi khách chờ kết quả rồi gửi tiếp). >0: vòng mở, số thao tác bắt đầu mỗi giây cố định. */
    private final int rate = intProp("rate", 0);
    /** false: đo đối chứng không flush WAL (không phải nghiệm thu). */
    private final boolean fsync = Boolean.parseBoolean(System.getProperty("load.fsync", "true"));
    private static final long INITIAL = 1_000_000;
    private static final long FIRST = 1_000_000;

    private volatile PgWalletService current;
    private volatile PgWalletService successor;
    private AtomicLongArray model;
    private final AtomicLong retries = new AtomicLong();
    private final AtomicLong rejected = new AtomicLong();
    private final AtomicLong mismatchesOrErrors = new AtomicLong();
    private volatile long crashAtMs = Long.MAX_VALUE;
    private volatile long takeoverDoneMs = Long.MAX_VALUE;
    private volatile long firstOkAfterCrashMs = Long.MAX_VALUE;
    private long startMs;

    /** Mẫu: (thời điểm xong, ms tương đối) << 24 | độ trễ µs (tối đa ~16,7 s). */
    private static final class Samples {
        long[] a = new long[1 << 14];
        int n;

        synchronized void add(long doneRelMs, long micros) {
            if (n == a.length) {
                a = Arrays.copyOf(a, n * 2);
            }
            a[n++] = (doneRelMs << 24) | Math.min(micros, (1 << 24) - 1);
        }
    }

    private int idx(long user, int currency) {
        return (int) (user - FIRST) * 2 + (currency - 1);
    }

    /** Gửi tới chủ hiện tại; OUTCOME_UNKNOWN/NOT_OWNER → gửi lại cùng mã (idempotent) tới khi rõ kết quả. */
    private WalletResult call(WalletRequest r, Samples s, long t0) throws Exception {
        while (true) {
            PgWalletService target = current;
            WalletResult res = target.submitScheduled(r, t0).get(60, TimeUnit.SECONDS);
            if (res.status() != WalletStatus.OUTCOME_UNKNOWN && res.status() != WalletStatus.NOT_OWNER
                    && res.status() != WalletStatus.OVERLOADED) {
                long now = System.nanoTime();
                long rel = (now / 1_000_000) - startMs;
                s.add(rel, (now - t0) / 1_000);
                if (target == successor && firstOkAfterCrashMs == Long.MAX_VALUE && res.status() == WalletStatus.OK) {
                    firstOkAfterCrashMs = rel;
                }
                return res;
            }
            retries.incrementAndGet();
            Thread.sleep(20);
        }
    }

    private static boolean committed(WalletResult r) {
        return (r.status() == WalletStatus.OK || r.status() == WalletStatus.DUPLICATE)
                && (r.state() == TxState.COMMITTED || r.state() == TxState.POSTED);
    }

    private void client(int id, AtomicBoolean stop, Samples s) throws Exception {
        SplittableRandom rnd = new SplittableRandom(id);
        while (!stop.get()) {
            action(rnd, s, System.nanoTime());
        }
    }

    /**
     * Vòng mở: bắt đầu {@code rate} thao tác mỗi giây theo lịch, không chờ thao tác trước. Độ trễ lệnh đầu tính từ thời
     * điểm theo lịch (tránh "coordinated omission": hệ chậm không làm bộ đo gửi chậm theo).
     */
    private void openLoop(AtomicBoolean stop, Samples[] stripes, ExecutorService pool, List<Future<?>> tasks) {
        long interval = 1_000_000_000L / rate;
        long next = System.nanoTime();
        long n = 0;
        while (!stop.get() && n < (long) rate * seconds) {
            long now = System.nanoTime();
            while (next <= now && n < (long) rate * seconds) {
                long t0 = next;
                long id = n++;
                Samples s = stripes[(int) (id % stripes.length)];
                tasks.add(pool.submit(() -> {
                    action(new SplittableRandom(id), s, t0);
                    return null;
                }));
                next += interval;
            }
            if (tasks.size() > 200_000) {
                tasks.removeIf(Future::isDone);
            }
            java.util.concurrent.locks.LockSupport.parkNanos(Math.max(0, next - System.nanoTime()));
        }
    }

    private void action(SplittableRandom rnd, Samples s, long t0) throws Exception {
        long user = FIRST + rnd.nextInt(players);
        int cur = rnd.nextInt(5) == 0 ? CHIP : VND;
        long bet = 100 + rnd.nextInt(901);
        int kind = rnd.nextInt(100);
        if (kind < 70) {
            long win = rnd.nextInt(4) == 0 ? bet * rnd.nextInt(5) : 0;
            WalletRequest.Spin spin = new WalletRequest.Spin(IDS.next(), IDS.next(), user, cur, GAME, POT, bet,
                    win, bet / 100);
            WalletResult r = call(spin, s, t0);
            if (committed(r)) {
                model.addAndGet(idx(user, cur), win - bet);
            } else {
                count(r);
            }
        } else {
            WalletRequest.Hold h = new WalletRequest.Hold(IDS.next(), user, cur, GAME, bet,
                    Clock.system().millis() + 600_000);
            WalletResult r = call(h, s, t0);
            if (!(r.status() == WalletStatus.OK
                    || r.status() == WalletStatus.DUPLICATE && r.state() == TxState.PENDING)) {
                count(r);
                return;
            }
            if (kind < 95) {
                long payout = rnd.nextBoolean() ? bet * 2 : 0;
                WalletResult st = call(new WalletRequest.Settle(h.txId(), user, payout), s, System.nanoTime());
                if (committed(st)) {
                    model.addAndGet(idx(user, cur), payout - bet);
                } else {
                    count(st);
                }
            } else {
                WalletResult c = call(new WalletRequest.Cancel(h.txId(), user), s, System.nanoTime());
                if (!(c.status() == WalletStatus.OK || c.status() == WalletStatus.DUPLICATE)
                        || c.state() != TxState.VOIDED) {
                    count(c);
                }
            }
        }
    }

    private void count(WalletResult r) {
        if (r.status() == WalletStatus.INSUFFICIENT_FUNDS || r.state() == TxState.REJECTED) {
            rejected.incrementAndGet();
        } else {
            mismatchesOrErrors.incrementAndGet();
        }
    }

    private PgWalletService service(WalletDb db, String node, CapturingPublisher publisher) throws SQLException {
        return new PgWalletService(db.ds, PgWalletService.Config.defaults(node).withLanes(lanes)
                .withBatching(maxBatch, lingerMicros).withTiming(100, 100, 20), Clock.system(), publisher)
                .measureEvery(intProp("measureEvery", 0)).start();
    }

    private static long cpuNanos() {
        return ((com.sun.management.OperatingSystemMXBean)
                java.lang.management.ManagementFactory.getOperatingSystemMXBean()).getProcessCpuTime();
    }

    private static long scalar(WalletDb db, String sql) throws SQLException {
        try (Connection c = db.connect(); Statement s = c.createStatement(); ResultSet rs = s.executeQuery(sql)) {
            rs.next();
            return rs.getLong(1);
        }
    }

    private static String setting(WalletDb db, String name) throws SQLException {
        try (Connection c = db.connect(); Statement s = c.createStatement();
             ResultSet rs = s.executeQuery("SHOW " + name)) {
            rs.next();
            return rs.getString(1);
        }
    }

    private static long pct(long[] sorted, double p) {
        if (sorted.length == 0) {
            return -1;
        }
        return sorted[Math.min(sorted.length - 1, (int) Math.ceil(p * sorted.length) - 1)];
    }

    private static String window(String name, List<Samples> all, long fromMs, long toMs) {
        int n = 0;
        for (Samples s : all) {
            n += s.n;
        }
        long[] lat = new long[n];
        int k = 0;
        for (Samples s : all) {
            for (int i = 0; i < s.n; i++) {
                long done = s.a[i] >>> 24;
                if (done >= fromMs && done < toMs) {
                    lat[k++] = s.a[i] & ((1 << 24) - 1);
                }
            }
        }
        lat = Arrays.copyOf(lat, k);
        Arrays.sort(lat);
        double secs = Math.max(1, toMs - fromMs) / 1000.0;
        return String.format(Locale.ROOT, "%-22s ops=%d  %.0f ops/s  p50=%.2f ms  p99=%.2f ms  p99.9=%.2f ms  max=%.1f ms",
                name, k, k / secs, pct(lat, 0.50) / 1000.0, pct(lat, 0.99) / 1000.0, pct(lat, 0.999) / 1000.0,
                k == 0 ? 0 : lat[k - 1] / 1000.0);
    }

    @Test
    void mixedLoadWithNodeCrash() throws Exception {
        String[] diag = Boolean.getBoolean("load.pglog")
                ? new String[] {"log_lock_waits=on", "deadlock_timeout=20ms", "log_min_duration_statement=50",
                    "log_autovacuum_min_duration=0", "log_checkpoints=on"}
                : new String[0];
        try (PostgreSQLContainer pg = BznContainers.postgresForLoad(pgCpus, "512MB", fsync, diag)) {
            pg.start();
            WalletDb db = new WalletDb(pg).migrate();
            assertThat(setting(db, "fsync")).isEqualTo(fsync ? "on" : "off");
            assertThat(setting(db, "synchronous_commit")).isEqualTo("on");
            long t = System.nanoTime();
            db.openPlayers(FIRST, FIRST + players - 1, VND, INITIAL);
            db.openPlayers(FIRST, FIRST + players - 1, CHIP, INITIAL);
            db.exec("VACUUM ANALYZE");
            long setupMs = (System.nanoTime() - t) / 1_000_000;
            model = new AtomicLongArray(players * 2);

            CapturingPublisher publisher = new CapturingPublisher();
            PgWalletService a = service(db, "node-a", publisher);
            current = a;
            long commits0 = scalar(db, "SELECT xact_commit FROM pg_stat_database WHERE datname = current_database()");
            long walFsync0 = scalar(db, "SELECT coalesce(sum(fsyncs), 0) FROM pg_stat_io WHERE object = 'wal'");
            long walFsyncMicros0 = scalar(db, "SELECT coalesce(sum(fsync_time), 0) * 1000 FROM pg_stat_io"
                    + " WHERE object = 'wal'");
            AtomicBoolean stop = new AtomicBoolean();
            List<Samples> samples = new ArrayList<>();
            long cpu0 = cpuNanos();
            long syncWaiters = 0;
            long ioWaiters = 0;
            long maxUnapplied = 0;
            long maxUnpublished = 0;
            String takeover = "không giết node";
            startMs = System.nanoTime() / 1_000_000;
            long crashAt = crash ? seconds * 1000L * 2 / 3 : Long.MAX_VALUE;
            try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
                List<Future<?>> running = new ArrayList<>();
                if (rate > 0) {
                    Samples[] stripes = new Samples[64];
                    for (int i = 0; i < stripes.length; i++) {
                        stripes[i] = new Samples();
                        samples.add(stripes[i]);
                    }
                    List<Future<?>> tasks = new ArrayList<>();
                    Thread dispatcher = Thread.ofPlatform().name("load-dispatch").start(
                            () -> openLoop(stop, stripes, pool, tasks));
                    running.add(pool.submit(() -> {
                        dispatcher.join();
                        for (Future<?> f : tasks) {
                            f.get();
                        }
                        return null;
                    }));
                } else {
                    for (int i = 0; i < clients; i++) {
                        Samples s = new Samples();
                        samples.add(s);
                        int id = i;
                        running.add(pool.submit(() -> {
                            client(id, stop, s);
                            return null;
                        }));
                    }
                }
                PgWalletService b = null;
                while (true) {
                    long rel = System.nanoTime() / 1_000_000 - startMs;
                    if (rel >= seconds * 1000L) {
                        break;
                    }
                    if (rel >= crashAt && b == null) {
                        crashAtMs = rel;
                        long m0 = System.nanoTime();
                        a.crash();
                        b = service(db, "node-b", publisher);
                        successor = b;
                        current = b;
                        takeoverDoneMs = System.nanoTime() / 1_000_000 - startMs;
                        takeover = String.format(Locale.ROOT, "giết node-a ở %.1f s; node-b rào 1.024 phân vùng và "
                                + "nhận lệnh sau %d ms", rel / 1000.0, (System.nanoTime() - m0) / 1_000_000);
                        continue;
                    }
                    Thread.sleep(1_000);
                    syncWaiters += scalar(db, "SELECT count(*) FROM pg_stat_activity WHERE wait_event='SyncRep'");
                    ioWaiters += scalar(db, "SELECT count(*) FROM pg_stat_activity WHERE wait_event_type='IO'");
                    maxUnapplied = Math.max(maxUnapplied, db.unapplied());
                    maxUnpublished = Math.max(maxUnpublished,
                            scalar(db, "SELECT count(*) FROM outbox WHERE published_at IS NULL"));
                }
                stop.set(true);
                for (Future<?> f : running) {
                    f.get(120, TimeUnit.SECONDS);
                }
                long endMs = System.nanoTime() / 1_000_000 - startMs;
                long cpuMs = (cpuNanos() - cpu0) / 1_000_000;
                long commits = scalar(db, "SELECT xact_commit FROM pg_stat_database WHERE datname = current_database()")
                        - commits0;
                long walFsync = scalar(db, "SELECT coalesce(sum(fsyncs), 0) FROM pg_stat_io WHERE object = 'wal'")
                        - walFsync0;
                long walFsyncMicros = scalar(db, "SELECT coalesce(sum(fsync_time), 0) * 1000 FROM pg_stat_io"
                        + " WHERE object = 'wal'") - walFsyncMicros0;
                PgWalletService last = current;
                long drain0 = System.nanoTime();
                while (db.unapplied() > 0 || scalar(db, "SELECT count(*) FROM outbox WHERE published_at IS NULL") > 0) {
                    Thread.sleep(50);
                    assertThat((System.nanoTime() - drain0) / 1_000_000).isLessThan(60_000);
                }
                long drainMs = (System.nanoTime() - drain0) / 1_000_000;
                last.close();

                String hot;
                try (Connection c = db.connect(); Statement st = c.createStatement();
                     ResultSet rs = st.executeQuery("SELECT n_tup_upd, n_tup_hot_upd FROM pg_stat_user_tables"
                             + " WHERE relname = 'account'")) {
                    rs.next();
                    hot = rs.getLong(2) + "/" + rs.getLong(1);
                }
                long verify0 = System.nanoTime();
                List<String> violations = db.violations();
                List<String> modelDiff = new ArrayList<>();
                try (Connection c = db.connect(); Statement st = c.createStatement();
                     ResultSet rs = st.executeQuery("SELECT owner_ref::bigint, currency, available + held FROM account"
                             + " WHERE kind = 1")) {
                    while (rs.next()) {
                        long user = rs.getLong(1);
                        int cur = rs.getInt(2);
                        long expect = INITIAL + model.get(idx(user, cur));
                        if (rs.getLong(3) != expect && modelDiff.size() < 5) {
                            modelDiff.add(user + "/" + cur + ": db=" + rs.getLong(3) + " model=" + expect);
                        }
                    }
                }
                long verifyMs = (System.nanoTime() - verify0) / 1_000_000;

                long warm = 5_000;
                StringBuilder out = new StringBuilder();
                out.append(String.format(Locale.ROOT, "T-S3-6 Wallet Service, PostgreSQL 18.7 (fsync=%s, "
                                + "synchronous_commit=on, %d CPU, shared_buffers=512MB), %d CPU máy, %d người chơi × 2 "
                                + "loại tiền, %s, %d làn, maxBatch=%d, linger=%d µs, %d s%n",
                        fsync ? "on" : "OFF — CHỈ ĐỐI CHỨNG", pgCpus, Runtime.getRuntime().availableProcessors(), players,
                        rate > 0 ? "vòng mở " + rate + " thao tác/giây" : clients + " khách vòng kín", lanes, maxBatch,
                        lingerMicros, seconds));
                out.append(String.format(Locale.ROOT, "dựng dữ liệu: %d ms (%d tài khoản + nạp ban đầu)%n", setupMs,
                        players * 2L));
                out.append("trộn lệnh: 70% spin (đóng góp hũ 1%), 25% hold→settle, 5% hold→cancel; 80% VND, 20% CHIP\n");
                long steadyEnd = Math.min(crashAtMs, endMs);
                out.append(window("ổn định (sau 5 s đầu)", samples, warm, steadyEnd)).append('\n');
                if (crash) {
                    out.append(window("cửa sổ chuyển chủ", samples, crashAtMs, takeoverDoneMs + 1_000)).append('\n');
                    out.append(window("sau chuyển chủ", samples, takeoverDoneMs + 1_000, endMs)).append('\n');
                    out.append(takeover).append(String.format(Locale.ROOT, "; lệnh OK đầu tiên trên node-b sau %d ms kể "
                            + "từ lúc giết%n",
                            firstOkAfterCrashMs - crashAtMs));
                }
                out.append(window("toàn bộ", samples, 0, endMs)).append('\n');
                out.append(String.format(Locale.ROOT, "commit CSDL: %d (%.0f/s); fsync WAL: %d, trung bình %.2f ms; "
                                + "node-a %s | node-b %s%n", commits, commits * 1000.0 / endMs, walFsync,
                        walFsync == 0 ? 0.0 : walFsyncMicros / 1000.0 / walFsync, a.metrics(),
                        b == null ? "-" : b.metrics()));
                out.append(String.format(Locale.ROOT, "gửi lại (OUTCOME_UNKNOWN/NOT_OWNER): %d; không đủ tiền: %d; kết "
                                + "quả lạ: %d; cập nhật HOT trên account: %s%n", retries.get(), rejected.get(),
                        mismatchesOrErrors.get(), hot));
                out.append(String.format(Locale.ROOT, "bút toán chưa áp dụng tối đa: %d; outbox chưa phát tối đa: %d; "
                        + "xả hết sau khi dừng tải: %d ms; sự kiện số dư nhận (đã chống trùng): %d, lượt giao: %d%n",
                        maxUnapplied, maxUnpublished, drainMs, publisher.byId.size(), publisher.deliveries));
                out.append(String.format(Locale.ROOT, "kiểm bất biến + so %d tài khoản với mô hình: %d ms; vi phạm: "
                        + "%s; lệch mô hình: %s%n", players * 2L, verifyMs, violations, modelDiff));
                out.append("generatorAndWalletCpuMs=").append(cpuMs).append(" syncWaiterSamples=")
                        .append(syncWaiters).append(" ioWaiterSamples=").append(ioWaiters).append('\n');
                out.append("stages-a ").append(a.metrics().stages()).append('\n');
                if (b != null) {
                    out.append("stages-b ").append(b.metrics().stages()).append('\n');
                }
                System.out.print(out);
                String report = System.getProperty("load.report");
                if (report != null) {
                    try {
                        Path p = Path.of(report);
                        Files.createDirectories(p.getParent());
                        Files.writeString(p, out);
                        if (diag.length > 0) {
                            Files.writeString(p.resolveSibling("postgres.log"), pg.getLogs());
                        }
                    } catch (IOException e) {
                        System.out.println("không ghi được báo cáo: " + e);
                    }
                }
                assertThat(violations).isEmpty();
                assertThat(modelDiff).isEmpty();
                assertThat(mismatchesOrErrors.get()).isZero();
            }
        }
    }
}
