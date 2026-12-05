package bzn.wallet.tb;

import static bzn.wallet.tb.TbEnv.CHIP;
import static bzn.wallet.tb.TbEnv.GAME;
import static bzn.wallet.tb.TbEnv.POT;
import static bzn.wallet.tb.TbEnv.VND;
import static org.assertj.core.api.Assertions.assertThat;

import bzn.core.id.Uuid7Generator;
import bzn.core.time.Clock;
import bzn.wallet.api.AccountIds;
import bzn.wallet.api.TxState;
import bzn.wallet.api.WalletRequest;
import bzn.wallet.api.WalletResult;
import bzn.wallet.api.WalletStatus;
import com.tigerbeetle.CreateTransferResultBatch;
import com.tigerbeetle.CreateTransferStatus;
import com.tigerbeetle.TransferBatch;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.SplittableRandom;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicLongArray;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * T-S3-7: cùng tải hỗn hợp của T-S3-6 qua cùng API Wallet Service, trên TigerBeetle 0.17.9 (một replica, ghi bền).
 * Đo lệnh/giây và độ trễ p50/p99/p99.9 cùng lúc. Lỗi giữa tải ({@code -Pload.crash}): {@code client} = tiến trình client
 * chết (đóng mọi client, dịch vụ mới gửi lại lệnh chưa rõ cùng mã); {@code server} = kill -9 container TigerBeetle rồi
 * khởi động lại cùng tệp dữ liệu. Cuối cùng kiểm bất biến của sổ và so từng tài khoản với mô hình phía khách.
 */
@Tag("load")
class TbWalletLoadTest {

    private static final Uuid7Generator IDS = Uuid7Generator.system();

    private static int intProp(String k, int def) {
        return Integer.parseInt(System.getProperty("load." + k, Integer.toString(def)));
    }

    private final int players = intProp("players", 100_000);
    private final int seconds = intProp("seconds", 60);
    private final int clients = intProp("clients", 512);
    private final int tbClients = intProp("tbClients", 1);
    private final int readClients = intProp("readClients", 0);
    /** true: tệp dữ liệu trên tmpfs, --development: chỉ đo trần của TigerBeetle, KHÔNG ghi bền. */
    private final boolean memoryDisk = "tmpfs".equals(System.getProperty("load.tbDisk", "disk"));
    private final int tbCpus = intProp("tbCpus", 4);
    private final String cacheGrid = System.getProperty("load.cacheGrid", "512MiB");
    private final boolean balances = Boolean.parseBoolean(System.getProperty("load.balances", "true"));
    private final String crash = System.getProperty("load.crash", "none");
    /** 0: vòng kín (mỗi khách chờ kết quả rồi gửi tiếp). >0: vòng mở, số thao tác bắt đầu mỗi giây cố định. */
    private final int rate = intProp("rate", 0);
    private static final long INITIAL = 1_000_000;
    private static final long FIRST = 1_000_000;

    private volatile TbWalletService current;
    private volatile TbWalletService successor;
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

    /** Gửi tới dịch vụ hiện tại; OUTCOME_UNKNOWN → gửi lại cùng mã (idempotent) tới khi rõ kết quả. */
    private WalletResult call(WalletRequest r, Samples s, long t0) throws Exception {
        while (true) {
            TbWalletService target = current;
            WalletResult res = target.submit(r).get(120, TimeUnit.SECONDS);
            if (res.status() != WalletStatus.OUTCOME_UNKNOWN) {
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
        while (!stop.get()) {
            long now = System.nanoTime();
            while (next <= now) {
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

    private TbWalletService service(TbEnv env) {
        return new TbWalletService(env.addresses(), TbWalletService.Config.defaults().withClients(tbClients).withReadClients(readClients)
                .withReturnBalances(balances), Clock.system());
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

    /**
     * Sàn độ trễ của một yêu cầu tới TigerBeetle trên ổ đĩa này: 300 chuyển khoản đơn, tuần tự, một client, không có tải
     * khác (nhà cái → bên ngoài: tổng sổ không đổi).
     */
    private static String probeSingleRequestLatency(TbEnv env) throws InterruptedException {
        long[] lat = new long[300];
        UUID from = AccountIds.house(GAME, VND);
        UUID to = AccountIds.external(TbEnv.GATEWAY, VND);
        for (int i = -20; i < lat.length; i++) {
            UUID id = IDS.next();
            TransferBatch b = new TransferBatch(1);
            b.add();
            b.setId(id.getLeastSignificantBits(), id.getMostSignificantBits());
            b.setDebitAccountId(from.getLeastSignificantBits(), from.getMostSignificantBits());
            b.setCreditAccountId(to.getLeastSignificantBits(), to.getMostSignificantBits());
            b.setAmount(1, 0);
            b.setLedger(VND);
            b.setCode(TbIds.CODE_CREDIT);
            long t0 = System.nanoTime();
            CreateTransferResultBatch r = env.admin.createTransfers(b);
            long dt = (System.nanoTime() - t0) / 1_000;
            r.next();
            assertThat(r.getStatus()).isEqualTo(CreateTransferStatus.Created);
            if (i >= 0) {
                lat[i] = dt;
            }
        }
        Arrays.sort(lat);
        return String.format(Locale.ROOT, "độ trễ một yêu cầu đơn lẻ (1 chuyển khoản, tuần tự, không tải): p50=%.2f ms "
                + "p99=%.2f ms max=%.2f ms", pct(lat, 0.5) / 1000.0, pct(lat, 0.99) / 1000.0, lat[lat.length - 1] / 1000.0);
    }

    @Test
    void mixedLoadWithFailure() throws Exception {
        assertThat(crash).isIn("none", "client", "server");
        try (TbEnv env = new TbEnv(tbCpus, cacheGrid, "server".equals(crash), memoryDisk)) {
            long t = System.nanoTime();
            env.openPlayers(FIRST, FIRST + players - 1, VND, INITIAL);
            env.openPlayers(FIRST, FIRST + players - 1, CHIP, INITIAL);
            long setupMs = (System.nanoTime() - t) / 1_000_000;
            model = new AtomicLongArray(players * 2);
            String probe = probeSingleRequestLatency(env);

            TbWalletService a = service(env);
            current = a;
            AtomicBoolean stop = new AtomicBoolean();
            List<Samples> samples = new ArrayList<>();
            String takeover = "không có lỗi giữa tải";
            startMs = System.nanoTime() / 1_000_000;
            long crashAt = "none".equals(crash) ? Long.MAX_VALUE : seconds * 1000L * 2 / 3;
            TbWalletService b = null;
            boolean crashed = false;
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
                while (true) {
                    long rel = System.nanoTime() / 1_000_000 - startMs;
                    if (rel >= seconds * 1000L) {
                        break;
                    }
                    if (rel >= crashAt && !crashed) {
                        crashed = true;
                        crashAtMs = rel;
                        long m0 = System.nanoTime();
                        if ("client".equals(crash)) {
                            a.crash();
                            b = service(env);
                            successor = b;
                            current = b;
                            takeover = String.format(Locale.ROOT, "giết client ở %.1f s; dịch vụ mới (client mới) nhận "
                                    + "lệnh sau %d ms", rel / 1000.0, (System.nanoTime() - m0) / 1_000_000);
                        } else {
                            env.container.getDockerClient().killContainerCmd(env.container.getContainerId()).exec();
                            Thread.sleep(500);
                            env.container.getDockerClient().startContainerCmd(env.container.getContainerId()).exec();
                            successor = a; // cùng dịch vụ: client tự kết nối lại, đo lệnh OK đầu tiên sau lúc giết
                            takeover = String.format(Locale.ROOT, "kill -9 TigerBeetle ở %.1f s, khởi động lại cùng tệp "
                                    + "dữ liệu; client tự kết nối lại", rel / 1000.0);
                        }
                        takeoverDoneMs = System.nanoTime() / 1_000_000 - startMs;
                        continue;
                    }
                    Thread.sleep(500);
                }
                stop.set(true);
                for (Future<?> f : running) {
                    f.get(180, TimeUnit.SECONDS);
                }
                long endMs = System.nanoTime() / 1_000_000 - startMs;
                TbWalletService last = current;
                String metrics = last.metrics().toString();

                long verify0 = System.nanoTime();
                List<String> violations = env.violations();
                List<String> modelDiff = new ArrayList<>();
                for (int cur : new int[] {VND, CHIP}) {
                    TbEnv.Raw[] raws = env.players(FIRST, FIRST + players - 1, cur);
                    for (int i = 0; i < raws.length; i++) {
                        long expect = INITIAL + model.get(idx(FIRST + i, cur));
                        if ((raws[i].available() != expect || raws[i].held() != 0) && modelDiff.size() < 5) {
                            modelDiff.add((FIRST + i) + "/" + cur + ": db=" + raws[i].available() + "+"
                                    + raws[i].held() + " model=" + expect);
                        }
                    }
                }
                long verifyMs = (System.nanoTime() - verify0) / 1_000_000;
                last.close();
                if (b != null) {
                    a.close();
                }

                long warm = 5_000;
                StringBuilder out = new StringBuilder();
                out.append(String.format(Locale.ROOT, "T-S3-7 Wallet Service, TigerBeetle 0.17.9 (1 replica, %d CPU, "
                                + "cache-grid=%s, ổ=%s, %d client ghi + %d client đọc, số dư trong kết quả=%s), %d CPU máy, %d người chơi × 2 "
                                + "loại tiền, %s, %d s%n",
                        tbCpus, cacheGrid, memoryDisk ? "TMPFS (không bền)" : "đĩa, O_DIRECT", tbClients, readClients, balances, Runtime.getRuntime().availableProcessors(), players,
                        rate > 0 ? "vòng mở " + rate + " thao tác/giây" : clients + " khách vòng kín", seconds));
                out.append(probe).append('\n');
                out.append(String.format(Locale.ROOT, "dựng dữ liệu: %d ms (%d tài khoản + nạp ban đầu)%n", setupMs,
                        players * 2L));
                out.append("trộn lệnh: 70% spin (đóng góp hũ 1%), 25% hold→settle, 5% hold→cancel; 80% VND, 20% CHIP\n");
                long steadyEnd = Math.min(crashAtMs, endMs);
                out.append(window("ổn định (sau 5 s đầu)", samples, warm, steadyEnd)).append('\n');
                if (!"none".equals(crash)) {
                    out.append(window("cửa sổ lỗi", samples, crashAtMs, takeoverDoneMs + 1_000)).append('\n');
                    out.append(window("sau lỗi", samples, takeoverDoneMs + 1_000, endMs)).append('\n');
                    out.append(takeover).append(String.format(Locale.ROOT, "; lệnh OK đầu tiên sau lỗi: %d ms kể từ "
                            + "lúc giết%n", firstOkAfterCrashMs - crashAtMs));
                }
                out.append(window("toàn bộ", samples, 0, endMs)).append('\n');
                out.append(String.format(Locale.ROOT, "dịch vụ cuối: %s%n", metrics));
                out.append(String.format(Locale.ROOT, "gửi lại (OUTCOME_UNKNOWN): %d; không đủ tiền: %d; kết quả lạ: %d%n",
                        retries.get(), rejected.get(), mismatchesOrErrors.get()));
                out.append(String.format(Locale.ROOT, "kiểm bất biến + so %d tài khoản với mô hình: %d ms; vi phạm: "
                        + "%s; lệch mô hình: %s%n", players * 2L, verifyMs, violations, modelDiff));
                System.out.print(out);
                String report = System.getProperty("load.report");
                if (report != null) {
                    try {
                        Path p = Path.of(report);
                        Files.createDirectories(p.getParent());
                        Files.writeString(p, out);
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
