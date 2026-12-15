package bzn.wallet.pg;

import static org.assertj.core.api.Assertions.assertThat;

import bzn.core.id.Uuid7Generator;
import bzn.core.time.Clock;
import bzn.testkit.containers.BznContainers;
import bzn.wallet.api.Balance;
import bzn.wallet.api.WalletRequest;
import bzn.wallet.api.WalletService.Entry;
import bzn.wallet.api.WalletStatus;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;

class WalletReadIsolationTest {
    @SuppressWarnings("serial")
    private static final class GatedSource extends PGSimpleDataSource {
        final CountDownLatch started = new CountDownLatch(1);
        final CountDownLatch entered = new CountDownLatch(3);
        final CountDownLatch resume = new CountDownLatch(1);
        final AtomicInteger attempts = new AtomicInteger();
        volatile boolean paused;

        @Override
        public Connection getConnection() throws SQLException {
            if (paused) {
                attempts.incrementAndGet();
                started.countDown();
                entered.countDown();
                try {
                    if (!resume.await(10, TimeUnit.SECONDS)) throw new SQLException("Quá hạn đợi mở kết nối");
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new SQLException(e);
                }
            }
            return super.getConnection();
        }
    }

    @Test
    void concurrentReconnectsReadOnlyTheirOwnCurrenciesAndLeaveWriterAvailable() throws Exception {
        try (var pg = BznContainers.postgres()) {
            pg.start();
            var db = new WalletDb(pg).migrate();
            db.openPlayers(17, 17, 1, 1_000);
            db.openPlayers(17, 17, 2, 200);
            db.openPlayers(18, 18, 1, 75);
            var ds = new GatedSource();
            ds.setUrl(pg.getJdbcUrl());
            ds.setUser(pg.getUsername());
            ds.setPassword(pg.getPassword());
            var config = PgWalletService.Config.defaults("reads").withPartitions(17).withLanes(1).withTiming(0, 0, 0);
            var ids = Uuid7Generator.system();
            long now = Clock.system().millis();
            try (var svc = new PgWalletService(ds, config, () -> now, null).start()) {
                var hold = new WalletRequest.Hold(ids.next(), 17, 1, 1, 100, now + 60_000);
                assertThat(svc.submit(hold).get(5, TimeUnit.SECONDS).status()).isEqualTo(WalletStatus.OK);
                ds.paused = true;
                var first = svc.balances(17);
                // Chờ lần đọc đầu vào nguồn kết nối trước khi thêm lần thứ hai.
                assertThat(ds.started.await(5, TimeUnit.SECONDS)).isTrue();
                var second = svc.balances(18);
                var history = svc.history(17, 2, null, null);
                var queued = new ArrayList<CompletableFuture<List<Balance>>>();
                var pages = new ArrayList<CompletableFuture<List<Entry>>>();
                try {
                    assertThat(ds.entered.await(5, TimeUnit.SECONDS)).isTrue();
                    for (int i = 0; i < 256; i++) queued.add(svc.balances(17 + i % 3));
                    for (int i = 0; i < 64; i++) pages.add(svc.history(18, 1, null, null));
                    assertThat(svc.balances(18).exceptionNow()).isInstanceOf(RejectedExecutionException.class);
                    assertThat(svc.history(17, 1, null, null).exceptionNow())
                            .isInstanceOf(RejectedExecutionException.class);
                    assertThat(ds.attempts.get()).isEqualTo(3);
                    var settle = new WalletRequest.Settle(hold.txId(), 17, 25);
                    assertThat(svc.submit(settle).get(5, TimeUnit.SECONDS).status()).isEqualTo(WalletStatus.OK);
                } finally {
                    ds.paused = false;
                    ds.resume.countDown();
                }
                var own = first.get(5, TimeUnit.SECONDS);
                assertThat(second.get(5, TimeUnit.SECONDS)).extracting(Balance::available).containsExactly(75L);
                assertThat(own).extracting(Balance::currency).containsExactly(1, 2);
                assertThat(own).extracting(Balance::available).containsExactly(925L, 200L);
                assertThat(own).extracting(Balance::held).containsOnly(0L);
                assertThat(history.get(5, TimeUnit.SECONDS)).extracting(Entry::amount).containsExactly(200L);
                for (int i = 0; i < queued.size(); i++) {
                    var result = queued.get(i).get(5, TimeUnit.SECONDS);
                    switch (i % 3) {
                        case 0 -> assertThat(result).isEqualTo(own);
                        case 1 -> assertThat(result).extracting(Balance::available).containsExactly(75L);
                        default -> assertThat(result).isEmpty();
                    }
                }
                for (var page : pages) assertThat(page.get(5, TimeUnit.SECONDS)).extracting(Entry::amount)
                        .containsExactly(75L);
                assertThat(svc.metrics().balanceRequests.sum()).isEqualTo(258);
                assertThat(svc.metrics().balanceQueries.sum()).isEqualTo(6);
                assertThat(svc.metrics().balanceBusy.sum()).isEqualTo(1);
                assertThat(svc.metrics().historyBusy.sum()).isEqualTo(1);
                assertThat(svc.metrics().overloaded()).isZero();
                assertThat(svc.balances(18).get(5, TimeUnit.SECONDS)).extracting(Balance::available).containsExactly(75L);
            }
            assertThat(db.violations()).isEmpty();
        }
    }
}
