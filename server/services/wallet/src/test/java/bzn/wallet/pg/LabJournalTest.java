package bzn.wallet.pg;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import bzn.core.id.Uuid7Generator;
import bzn.core.time.Clock;
import bzn.testkit.containers.BznContainers;
import bzn.wallet.api.TxState;
import bzn.wallet.api.WalletRequest;
import bzn.wallet.api.WalletResult;
import bzn.wallet.api.WalletStatus;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.testcontainers.postgresql.PostgreSQLContainer;

class LabJournalTest {
    private static final Uuid7Generator IDS = Uuid7Generator.system();
    private static final PostgreSQLContainer PG = BznContainers.postgres()
            .withDatabaseName("bzn_wallet_lab").withCommand("postgres", "-c", "fsync=on",
                    "-c", "synchronous_commit=on", "-c", "full_page_writes=on");
    private static WalletDb db;

    @BeforeAll static void setup() {
        PG.start();
        db = new WalletDb(PG);
    }

    @AfterAll static void stop() { PG.stop(); }

    @BeforeEach void fresh() throws SQLException {
        db.exec("DROP SCHEMA IF EXISTS wallet_lab CASCADE");
        LabJournal.initialize(db, 100, 2, 500);
    }

    private static WalletRequest.Spin spin() {
        return new WalletRequest.Spin(IDS.next(), IDS.next(), 100, 1, 1, 1, 100, 40, 3);
    }

    private static WalletResult call(LabJournal journal, WalletRequest request) throws Exception {
        return journal.submit(request).get(5, TimeUnit.SECONDS);
    }

    @Test void restartAfterCommitWithoutReply() throws Exception {
        var s = spin();
        try (var old = LabJournal.recover(db, 1)) {
            old.start(64, 0, () -> { throw new IllegalStateException("Mất phản hồi"); });
            assertThat(call(old, s).status()).isEqualTo(WalletStatus.OUTCOME_UNKNOWN);
            assertThat(call(old, spin()).status()).isEqualTo(WalletStatus.NOT_OWNER);
            assertThatThrownBy(old::checkWriter).isInstanceOf(IllegalStateException.class);
        }
        try (var next = LabJournal.recover(db, 1)) {
            assertThat(next.recovered().pot(0)).isEqualTo(3);
            assertThat(next.recovered().house(0)).isEqualTo(57);
            next.start(64, 0, () -> {});
            assertThat(call(next, s)).isEqualTo(new WalletResult(WalletStatus.DUPLICATE, TxState.COMMITTED, 440, 0, 2));
            assertThat(call(next, new WalletRequest.Spin(s.actionId(), IDS.next(), 100, 1, 1, 1, 100, 40, 3))
                    .status()).isEqualTo(WalletStatus.MISMATCH);
            assertThat(call(next, new WalletRequest.Spin(s.actionId(), s.txId(), 100, 1, 1, 1, 100, 41, 3))
                    .status()).isEqualTo(WalletStatus.MISMATCH);
        }
        try (var read = LabJournal.recover(db, 1)) {
            assertThat(read.recovered().available(0)).isEqualTo(440);
            assertThat(read.recovered().size()).isOne();
        }
    }

    @Test void ownerFenceAndCorruption() throws Exception {
        try (var old = LabJournal.recover(db, 1); var next = LabJournal.recover(db, 1)) {
            old.start(1, 0, () -> {});
            next.start(1, 0, () -> {});
            assertThat(call(old, spin()).status()).isEqualTo(WalletStatus.NOT_OWNER);
            assertThat(call(next, spin()).ok()).isTrue();
        }
        assertThat(db.count("SELECT count(*) FROM wallet_lab.batches")).isOne();
        db.exec("UPDATE wallet_lab.batches SET body=set_byte(body,0,0)");
        assertThatThrownBy(() -> LabJournal.recover(db, 1)).hasMessageContaining("Sai nội dung");
        db.exec("DELETE FROM wallet_lab.batches");
        assertThatThrownBy(() -> LabJournal.recover(db, 1)).hasMessageContaining("Thiếu lô");
    }

    @Test void retryHoldAndSettleAcrossOwners() throws Exception {
        var h = new WalletRequest.Hold(IDS.next(), 101, 2, 1, 400, 100_000);
        var s = new WalletRequest.Settle(h.txId(), 101, 120);
        var large = new WalletRequest.Hold(IDS.next(), 101, 2, 1, 150, 100_000);
        try (var first = LabJournal.recover(db, 1)) {
            first.start(64, 0, () -> {});
            assertThat(call(first, h)).isEqualTo(new WalletResult(WalletStatus.OK, TxState.PENDING, 100, 400, 2));
            assertThat(call(first, large).status()).isEqualTo(WalletStatus.INSUFFICIENT_FUNDS);
        }
        try (var next = LabJournal.recover(db, 1)) {
            next.start(64, 0, () -> {});
            assertThat(call(next, h).status()).isEqualTo(WalletStatus.DUPLICATE);
            assertThat(call(next, new WalletRequest.Settle(h.txId(), 100, 120)).status()).isEqualTo(WalletStatus.MISMATCH);
            assertThat(call(next, s)).isEqualTo(new WalletResult(WalletStatus.OK, TxState.POSTED, 220, 0, 3));
            assertThat(call(next, large).state()).isEqualTo(TxState.REJECTED);
            assertThat(call(next, s).status()).isEqualTo(WalletStatus.DUPLICATE);
            assertThat(call(next, new WalletRequest.Settle(h.txId(), 101, 121)).status()).isEqualTo(WalletStatus.MISMATCH);
            assertThat(call(next, new WalletRequest.Cancel(h.txId(), 101)).status()).isEqualTo(WalletStatus.INVALID);
        }
        try (var read = LabJournal.recover(db, 1)) {
            assertThat(read.recovered().held(3)).isZero();
            assertThat(read.recovered().available(3)).isEqualTo(220);
            assertThat(read.recovered().house(1)).isEqualTo(280);
        }
    }

    @Test void refusesAsyncCommitAndReinitialization() {
        var unsafe = new WalletDb(PG);
        unsafe.ds.setOptions("-c synchronous_commit=off");
        assertThatThrownBy(() -> LabJournal.recover(unsafe, 1)).hasMessageContaining("ghi bền");
        assertThatThrownBy(() -> LabJournal.initialize(db, 100, 2, 500)).isInstanceOf(SQLException.class);
    }

    @Test void oneBrokenCommandAbortsTheEntireBatch() throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try (var journal = LabJournal.recover(db, 2)) {
            journal.start(8, 0, () -> {
                entered.countDown();
                try {
                    if (!release.await(5, TimeUnit.SECONDS)) throw new IllegalStateException("Quá hạn");
                } catch (InterruptedException e) {
                    throw new IllegalStateException(e);
                }
            });
            var committed = journal.submit(spin());
            assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
            assertThat(committed).isNotDone();
            var good = journal.submit(spin());
            var bad = journal.submit(new WalletRequest.Spin(IDS.next(), IDS.next(), 100, 1, 1, 1, 1, Long.MAX_VALUE, 0));
            release.countDown();
            assertThat(committed.get(5, TimeUnit.SECONDS).ok()).isTrue();
            assertThat(good.get(5, TimeUnit.SECONDS).status()).isEqualTo(WalletStatus.OUTCOME_UNKNOWN);
            assertThat(bad.get(5, TimeUnit.SECONDS).status()).isEqualTo(WalletStatus.OUTCOME_UNKNOWN);
        }
        try (var read = LabJournal.recover(db, 2)) {
            assertThat(read.recovered().available(0)).isEqualTo(440);
            assertThat(read.recovered().size()).isOne();
            assertThat(read.batches()).isOne();
        }
    }

    @Test void crossCheckServiceBalancesAndStates() throws Exception {
        db.migrate();
        for (int cur = 1; cur <= 2; cur++) db.openPlayers(100, 101, cur, 500);
        var inputs = new ArrayList<WalletRequest>();
        for (int i = 0; i < 100; i++) {
            var kind = DrillMix.balanced(i);
            int user = 100 + i % 2;
            if (kind.spin) {
                inputs.add(new WalletRequest.Spin(IDS.next(), IDS.next(), user, kind.currency, 1, 1, 7, i % 12, 1));
            } else {
                var h = new WalletRequest.Hold(IDS.next(), user, kind.currency, 1, 5, Clock.system().millis() + 600_000);
                inputs.add(h);
                inputs.add(new WalletRequest.Settle(h.txId(), user, i % 10));
            }
        }
        try (var journal = LabJournal.recover(db, 1);
             var svc = new PgWalletService(db.ds, PgWalletService.Config.defaults("control").withLanes(1),
                     Clock.system(), null).start()) {
            journal.start(64, 0, () -> {});
            for (var request : inputs) {
                WalletResult expected = svc.submit(request).get(5, TimeUnit.SECONDS);
                assertThat(expected.ok()).isTrue();
                assertThat(call(journal, request)).isEqualTo(expected);
            }
        }
        try (var reader = LabJournal.recover(db, 1)) {
            LabLedger ledger = reader.recovered();
            for (int i = 0; i < 4; i++) {
                assertThat(db.balance(100 + i / 2, 1 + i % 2)).containsExactly(ledger.available(i), ledger.held(i));
            }
            for (var r : inputs) assertThat(ledger.state(r.txId())).isEqualTo(db.state(r.txId()));
            assertThat(db.violations()).isEmpty();
        }
    }
}
