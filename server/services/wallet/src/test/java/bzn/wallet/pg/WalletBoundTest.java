package bzn.wallet.pg;

import static org.assertj.core.api.Assertions.assertThat;

import bzn.core.id.Uuid7Generator;
import bzn.core.time.Clock;
import bzn.testkit.containers.BznContainers;
import bzn.wallet.api.WalletRequest;
import bzn.wallet.api.WalletResult;
import bzn.wallet.api.WalletStatus;
import java.util.ArrayList;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** So sánh tải cố định của một người với phép cố tình vượt sức phục vụ (T-BOUND). */
@Tag("bound")
class WalletBoundTest {
    private static final int CAPACITY = 32;
    private static final int RESERVED = 8;
    private static final long INITIAL = 1_000_000_000;
    private final Uuid7Generator ids = Uuid7Generator.system();

    private WalletRequest request() {
        return new WalletRequest.Spin(ids.next(), ids.next(), 17, 1, 1, 1, 1, 0, 0);
    }

    /** Đối chứng W2. Cùng một người, cùng 372 lệnh/giây trong 60 giây, không gửi lại. */
    @Test
    void sameHotAccountWithDefaultBatching() throws Exception {
        fixedRate(false);
    }

    /** Giữ nguyên một làn, trần 32 và 8 chỗ dự phòng của T-BOUND. Chỉ bật gom tối đa 64 lệnh. */
    @Test
    void sameSmallQueueWithOnlyBatchingChanged() throws Exception {
        fixedRate(true);
    }

    private void fixedRate(boolean smallQueue) throws Exception {
        final int rate = 372;
        int total = rate * 60;
        try (var postgres = BznContainers.postgresDurable(2, "128MB")) {
            postgres.start();
            var db = new WalletDb(postgres).migrate();
            db.openPlayers(17, 17, 1, INITIAL);
            var config = PgWalletService.Config.defaults("normal");
            if (smallQueue) {
                config = config.withLanes(1);
            }
            var service = new PgWalletService(db.ds, config, Clock.system(), new CapturingPublisher());
            if (smallQueue) {
                service.queueLimits(CAPACITY, RESERVED);
            }
            try (var wallet = service.start()) {
                int warm = 0;
                long before = System.nanoTime();
                do {
                    assertThat(wallet.submit(request()).get(5, TimeUnit.SECONDS).status()).isEqualTo(WalletStatus.OK);
                    warm++;
                } while (System.nanoTime() - before < TimeUnit.SECONDS.toNanos(8));
                long batches = wallet.metrics().batches();
                var sent = new ArrayList<CompletableFuture<WalletResult>>(total);
                var times = new long[total];
                int peak = 0;
                long start = System.nanoTime();
                for (int i = 0; i < total; i++) {
                    long due = start + i * 1_000_000_000L / rate;
                    while (System.nanoTime() < due) {
                        LockSupport.parkNanos(due - System.nanoTime());
                    }
                    int pos = i;
                    sent.add(wallet.submitScheduled(request(), due).whenComplete((r, e) -> times[pos] = System.nanoTime()));
                    peak = Math.max(peak, wallet.queueDepth(17 % config.lanes()));
                }
                long drain = System.nanoTime();
                CompletableFuture.allOf(sent.toArray(CompletableFuture[]::new)).get(10, TimeUnit.SECONDS);
                long drainMs = (System.nanoTime() - drain) / 1_000_000;
                int within = 0;
                for (int i = 0; i < total; i++) {
                    if (times[i] - start < TimeUnit.SECONDS.toNanos(60)) {
                        within++;
                    }
                    times[i] -= start + i * 1_000_000_000L / rate;
                }
                java.util.Arrays.sort(times);
                long accepted = sent.stream().filter(f -> f.join().status() == WalletStatus.OK).count();
                System.out.printf("%s rate=%d sent=%d ok=%d refused=%d within=%d peak=%d drainMs=%d "
                        + "p50us=%d p95us=%d p99us=%d maxUs=%d batches=%d%n",
                        smallQueue ? "T-SINGLE" : "T-NORMAL", rate, total, accepted, wallet.metrics().overloaded(),
                        within, peak, drainMs,
                        times[total / 2] / 1000, times[total * 95 / 100] / 1000, times[total * 99 / 100] / 1000,
                        times[total - 1] / 1000, wallet.metrics().batches() - batches);
                long refused = sent.stream().filter(f -> f.join().status() == WalletStatus.OVERLOADED).count();
                assertThat(accepted + refused).isEqualTo(total);
                assertThat(wallet.metrics().submitted()).isEqualTo(accepted + warm).isEqualTo(wallet.metrics().finished());
                assertThat(wallet.metrics().overloaded()).isEqualTo(refused);
                if (smallQueue) {
                    assertThat(peak).isLessThanOrEqualTo(CAPACITY - RESERVED);
                }
                assertThat(accepted).isEqualTo(total);
                assertThat(db.balance(17, 1)).containsExactly(INITIAL - warm - accepted, 0);
                assertThat(db.violations()).isEmpty();
            }
        }
    }

    @Test
    void drainsAfterTwiceMeasuredRate() throws Exception {
        try (var postgres = BznContainers.postgresDurable(2, "128MB")) {
            postgres.start();
            var db = new WalletDb(postgres).migrate();
            db.openPlayers(17, 17, 1, INITIAL);
            var config = PgWalletService.Config.defaults("bound").withLanes(1).withBatching(1, 0);
            try (var wallet = new PgWalletService(db.ds, config, Clock.system(), new CapturingPublisher())
                    .queueLimits(CAPACITY, RESERVED).start()) {
                int count = 0;
                long start = System.nanoTime();
                do {
                    assertThat(wallet.submit(request()).get(5, TimeUnit.SECONDS).status()).isEqualTo(WalletStatus.OK);
                    count++;
                } while (System.nanoTime() - start < TimeUnit.SECONDS.toNanos(8));
                int rate = (int) Math.ceil(count * 2e9 / (System.nanoTime() - start));
                var sent = new ArrayList<CompletableFuture<WalletResult>>();
                start = System.nanoTime();
                int peak = 0;
                for (int i = 0; i < rate * 60; i++) {
                    long due = start + i * 1_000_000_000L / rate;
                    while (System.nanoTime() < due) {
                        LockSupport.parkNanos(due - System.nanoTime());
                    }
                    sent.add(wallet.submitScheduled(request(), due));
                    peak = Math.max(peak, wallet.queueDepth(0));
                }
                long drain = System.nanoTime();
                CompletableFuture.allOf(sent.toArray(CompletableFuture[]::new)).get(10, TimeUnit.SECONDS);
                long drainMs = (System.nanoTime() - drain) / 1_000_000;
                long accepted = sent.stream().filter(f -> f.join().status() == WalletStatus.OK).count();
                long refused = sent.stream().filter(f -> f.join().status() == WalletStatus.OVERLOADED).count();
                System.out.printf("T-BOUND warm=%d rate=%d sent=%d accepted=%d refused=%d peak=%d drainMs=%d%n",
                        count, rate, sent.size(), accepted, refused, peak, drainMs);
                assertThat(peak).isLessThanOrEqualTo(CAPACITY - RESERVED);
                assertThat(refused).isPositive().isEqualTo(wallet.metrics().overloaded());
                assertThat(accepted + refused).isEqualTo(sent.size());
                assertThat(wallet.metrics().submitted()).isEqualTo(wallet.metrics().finished());
                assertThat(wallet.queueDepth(0)).isZero();
                assertThat(db.balance(17, 1)).containsExactly(INITIAL - count - accepted, 0);
                assertThat(db.violations()).isEmpty();
            }
        }
    }
}
