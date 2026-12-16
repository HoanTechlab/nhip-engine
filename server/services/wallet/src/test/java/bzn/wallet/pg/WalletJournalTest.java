package bzn.wallet.pg;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import bzn.core.id.Uuid7Generator;
import bzn.core.time.Clock;
import bzn.testkit.containers.BznContainers;
import bzn.wallet.api.AccountIds;
import bzn.wallet.api.TxState;
import bzn.wallet.api.WalletRequest;
import bzn.wallet.api.WalletStatus;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.testcontainers.postgresql.PostgreSQLContainer;

class WalletJournalTest {
    private static final PostgreSQLContainer PG = BznContainers.postgres().withCommand(
            "postgres", "-c", "fsync=on", "-c", "synchronous_commit=on", "-c", "full_page_writes=on");
    private static final Uuid7Generator IDS = Uuid7Generator.system();
    private WalletDb db;
    private WalletJournal journal;

    @BeforeAll
    static void start() { PG.start(); }

    @AfterAll
    static void stop() { PG.stop(); }

    @BeforeEach
    void init() throws SQLException {
        db = new WalletDb(PG);
        db.exec("DROP SCHEMA public CASCADE; CREATE SCHEMA public");
        db.migrate();
        db.openPlayers(100, 103, 1, 1_000);
        db.openPlayers(100, 103, 2, 100);
        journal = new WalletJournal(db.ds);
    }

    private PgWalletService owner() throws SQLException {
        return new PgWalletService(db.ds, PgWalletService.Config.defaults("journal-node").withLanes(1)
                .withPartitions(1, 100, 101, 102, 103, 120).withTiming(0, 0, 0).withBatching(64, 4000),
                Clock.system(), null, true).start();
    }

    @Test
    void replayWholeWalletAcrossRestartWithoutRepublishingOrMovingMoney() throws Exception {
        assertThatThrownBy(journal::progress).isInstanceOf(SQLException.class);
        journal.enable();
        assertThatThrownBy(journal::enable).isInstanceOf(SQLException.class);
        assertThat(journal.audit().progress().recorded()).isZero();
        try (var svc = owner()) {
            var spin = new WalletRequest.Spin(IDS.next(), IDS.next(), 100, 1, 1, 1, 10, 2, 1);
            var hold = new WalletRequest.Hold(IDS.next(), 101, 1, 1, 30, System.currentTimeMillis() + 60_000);
            var cancel = new WalletRequest.Hold(IDS.next(), 102, 1, 1, 10, System.currentTimeMillis() + 60_000);
            var first = svc.submit(spin);
            var second = svc.submit(hold);
            assertThat(first.get().status()).isEqualTo(WalletStatus.OK);
            assertThat(second.get().status()).isEqualTo(WalletStatus.OK);
            assertThat(svc.submit(spin).get().status()).isEqualTo(WalletStatus.DUPLICATE);
            for (var req : List.of(cancel, new WalletRequest.Cancel(cancel.txId(), 102),
                    new WalletRequest.Settle(hold.txId(), 101, 3),
                    new WalletRequest.Credit(IDS.next(), 103, 2, AccountIds.external(1, 2), 9))) {
                assertThat(svc.submit(req).get().status()).isEqualTo(WalletStatus.OK);
            }
            var transfers = new WalletTransfers(svc);
            var order = new WalletTransfers.Order(IDS.next(), 100, 103, 1, 30);
            transfers.submit(order);
            move(transfers, order.id());
            var table = new TableEscrow(svc);
            UUID a = IDS.next();
            UUID b = IDS.next();
            table.buyIn(a, 120, 1, 100, 2, 40);
            table.buyIn(b, 120, 2, 101, 2, 40);
            move(transfers, a);
            move(transfers, b);
            assertThat(table.settle(IDS.next(), 120, 1, Map.of(a, 8L, b, -10L), 2)).isTrue();
            UUID exit = IDS.next();
            table.cashOut(exit, 120, a, 100);
            move(transfers, exit);
        }
        assertThat(journal.progress().backlog()).isPositive();
        assertThatThrownBy(journal::checkpoint).isInstanceOf(SQLException.class);
        long events = db.count("SELECT count(*) FROM outbox");
        assertThat(journal.project(1)).isOne();
        journal = new WalletJournal(db.ds);
        while (journal.project(3) != 0) assertThat(journal.progress().backlog()).isNotNegative();
        var audit = journal.audit();
        assertThat(journal.projectedBalance(100, 1).available()).isEqualTo(962);
        assertThat(journal.projectedBalance(100, 2).available()).isEqualTo(108);
        assertThat(journal.projectedBalance(101, 1).available()).isEqualTo(973);
        assertThat(journal.projectedBalance(103, 2).available()).isEqualTo(109);
        journal.rewind();
        assertThat(journal.projectedBalance(100, 1).available()).isEqualTo(1_000);
        assertThat(journal.project(1000)).isEqualTo(audit.progress().recorded());
        assertThat(journal.audit()).isEqualTo(audit);
        assertThat(journal.checkpoint().progress().checkpoint()).isEqualTo(audit.progress().recorded());
        journal.rewind();
        assertThat(journal.project(1)).isZero();
        assertThat(db.count("SELECT count(*) FROM outbox")).isEqualTo(events).isPositive();
        assertThat(db.violations()).isEmpty();
    }

    @Test
    void lostReplyAfterJackpotAndExpirationDoNotDuplicatePayoutOnNewOwner() throws Exception {
        journal.enable();
        var win = new WalletRequest.Spin(IDS.next(), IDS.next(), 100, 1, 1, 1, 100, 5, 1, true);
        var hold = new WalletRequest.Hold(IDS.next(), 101, 1, 1, 20, System.currentTimeMillis() + 100);
        try (var first = owner()) {
            var contribution = new WalletRequest.Spin(IDS.next(), IDS.next(), 100, 1, 1, 1, 100, 0, 20);
            assertThat(first.submit(contribution).get().ok()).isTrue();
            db.exec("SELECT bzn_wallet_apply(bzn_wallet_account_id(3,1,1))");
            assertThat(first.submit(hold).get().ok()).isTrue();
            first.setFault(r -> r.txId().equals(win.txId()));
            assertThat(first.submit(win).get().status()).isEqualTo(WalletStatus.OUTCOME_UNKNOWN);
        }
        try (var replacement = new PgWalletService(db.ds, PgWalletService.Config.defaults("replacement")
                .withLanes(1).withPartitions(1, 100, 101).withTiming(40, 0, 0), Clock.system(), null, true).start()) {
            var old = replacement.submit(win).get();
            assertThat(old.status()).isEqualTo(WalletStatus.DUPLICATE);
            assertThat(old.jackpot()).isEqualTo(20);
            long limit = System.nanoTime() + 8_000_000_000L;
            while (db.state(hold.txId()) == TxState.PENDING && System.nanoTime() < limit) Thread.sleep(40);
            assertThat(replacement.submit(new WalletRequest.Settle(hold.txId(), 101, 100)).get().state())
                    .isEqualTo(TxState.EXPIRED);
        }
        journal.project(100);
        assertThat(journal.projectedBalance(100, 1).available()).isEqualTo(825);
        assertThat(journal.projectedBalance(101, 1).available()).isEqualTo(1_000);
        assertThat(journal.audit().progress().backlog()).isZero();
        assertThat(db.violations()).isEmpty();
    }

    @Test
    void cashierProtectsHeldMoneyRetriesAndOwnerFence() throws Exception {
        journal.enable();
        try (var svc = owner(); var tasks = Executors.newVirtualThreadPerTaskExecutor()) {
            var cashier = new WalletCashier(svc);
            var hold = new WalletRequest.Hold(IDS.next(), 100, 1, 1, 800, System.currentTimeMillis() + 60_000);
            assertThat(svc.submit(hold).get().ok()).isTrue();
            var refused = new WalletCashier.Order(IDS.next(), 100, 1, 1, 201);
            assertThat(cashier.withdraw(refused).status()).isEqualTo(WalletStatus.INSUFFICIENT_FUNDS);
            var deposit = new WalletCashier.Order(IDS.next(), 100, 1, 1, 50);
            assertThat(cashier.deposit(deposit).get().ok()).isTrue();
            assertThat(cashier.deposit(deposit).get().status()).isEqualTo(WalletStatus.DUPLICATE);
            assertThat(cashier.withdraw(deposit).status()).isEqualTo(WalletStatus.MISMATCH);
            assertThat(cashier.withdraw(refused).state()).isEqualTo(TxState.REJECTED);
            var pay = new WalletCashier.Order(IDS.next(), 100, 1, 1, 90);
            var first = tasks.submit(() -> cashier.withdraw(pay));
            var second = tasks.submit(() -> cashier.withdraw(pay));
            assertThat(List.of(first.get().status(), second.get().status()))
                    .containsExactlyInAnyOrder(WalletStatus.OK, WalletStatus.DUPLICATE);
            assertThat(cashier.deposit(pay).get().status()).isEqualTo(WalletStatus.MISMATCH);
            assertThat(cashier.withdraw(new WalletCashier.Order(pay.id(), 100, 1, 1, 91)).status())
                    .isEqualTo(WalletStatus.MISMATCH);
            assertThat(cashier.withdraw(new WalletCashier.Order(IDS.next(), 100, 1, 99, 90)).status())
                    .isEqualTo(WalletStatus.NO_ACCOUNT);
            assertThat(db.balance(100, 1)).containsExactly(160, 800);
            assertThat(svc.history(100, 1, null, pay.id()).get()).hasSize(1);
            var other = new WalletCashier.Order(IDS.next(), 101, 2, 1, 30);
            var race = new WalletCashier.Order(other.id(), 102, 2, 1, 30);
            var one = tasks.submit(() -> cashier.withdraw(other));
            var two = tasks.submit(() -> cashier.withdraw(race));
            assertThat(List.of(one.get().status(), two.get().status()))
                    .containsExactlyInAnyOrder(WalletStatus.OK, WalletStatus.MISMATCH);
            assertThat(db.balance(101, 2)[0] + db.balance(102, 2)[0]).isEqualTo(170);
            db.exec("UPDATE partition_head SET owner_epoch=owner_epoch+1 WHERE partition_id=100");
            assertThatThrownBy(() -> cashier.withdraw(pay)).isInstanceOf(java.sql.SQLTransientException.class);
        }
        journal.project(100);
        assertThat(journal.projectedBalance(100, 1).held()).isEqualTo(800);
        assertThat(journal.audit().progress().backlog()).isZero();
        assertThat(db.violations()).isEmpty();
    }

    @Test
    void checkpointDetectsTamperingAfterReplayAndIndependentImbalance() throws SQLException {
        journal.enable();
        db.exec("UPDATE account SET version=version+1");
        journal.project(1);
        journal.checkpoint();
        db.exec("UPDATE account SET available=available+1 WHERE kind=1");
        journal.project(1);
        assertThatThrownBy(journal::checkpoint).isInstanceOf(SQLException.class);
        db.exec("UPDATE account SET available=available-1 WHERE kind=1");
        journal.project(1);
        journal.audit();
        db.exec("DELETE FROM wallet_log_batch WHERE seq=1");
        assertThatThrownBy(journal::checkpoint).isInstanceOf(SQLException.class);
        assertThat(journal.progress().checkpoint()).isOne();
    }

    @Test
    void approvedReversalUsesRestrictedRolesAndIsReplayedOnce() throws Exception {
        journal.enable();
        db.exec("""
                CREATE ROLE journal_maker;
                CREATE ROLE journal_checker;
                GRANT USAGE ON SCHEMA public TO journal_maker,journal_checker;
                GRANT EXECUTE ON FUNCTION bzn_request_reversal(uuid,uuid,text) TO journal_maker;
                GRANT EXECUTE ON FUNCTION bzn_decide_reversal(uuid,text,text) TO journal_checker;
                INSERT INTO wallet_review_limit VALUES(1,50,50);
                """);
        try (var svc = owner(); var c = db.connect(); var sql = c.createStatement()) {
            var transfers = new WalletTransfers(svc);
            var original = new WalletTransfers.Order(IDS.next(), 100, 101, 1, 30);
            transfers.submit(original);
            move(transfers, original.id());
            UUID review = IDS.next();
            sql.execute("SET SESSION AUTHORIZATION journal_maker");
            assertThatThrownBy(() -> sql.execute("SELECT * FROM wallet_log_batch")).isInstanceOf(SQLException.class);
            sql.execute("SELECT bzn_request_reversal('" + review + "','" + original.id() + "','Chuyển nhầm')");
            sql.execute("RESET SESSION AUTHORIZATION");
            sql.execute("SET SESSION AUTHORIZATION journal_checker");
            UUID refund;
            try (var rows = sql.executeQuery("SELECT bzn_decide_reversal('" + review + "','APPROVE','Đã duyệt')")) {
                assertThat(rows.next()).isTrue();
                refund = rows.getObject(1, UUID.class);
            }
            assertThat(transfers.queueApproved()).isTrue();
            assertThat(transfers.queueApproved()).isFalse();
            move(transfers, refund);
        }
        journal.project(100);
        assertThat(journal.audit().progress().backlog()).isZero();
        assertThat(journal.projectedBalance(100, 1).available()).isEqualTo(1_000);
        assertThat(journal.projectedBalance(101, 1).available()).isEqualTo(1_000);
    }

    private static void move(WalletTransfers transfers, UUID id) throws SQLException {
        assertThat(transfers.advance(id)).isEqualTo(WalletTransfers.Stage.IN_TRANSIT);
        assertThat(transfers.advance(id)).isEqualTo(WalletTransfers.Stage.COMPLETED);
    }

    @Test
    void rejectUnsafeWriterAndRollBackWholeBlockIncludingFirstUseOfConnection() throws SQLException {
        db.ds.setOptions("-c synchronous_commit=off");
        assertThatThrownBy(journal::enable).isInstanceOf(SQLException.class).hasMessageContaining("durable");
        db.ds.setOptions("-c synchronous_commit=on");
        journal.enable();
        try (var c = db.connect(); var s = c.createStatement()) {
            c.setAutoCommit(false);
            s.execute("UPDATE account SET version=version+1");
            c.rollback();
            s.execute("SET LOCAL synchronous_commit=off");
            assertThatThrownBy(() -> s.execute("UPDATE account SET version=version+1"))
                    .isInstanceOf(SQLException.class).hasMessageContaining("durable");
            c.rollback();
            s.execute("UPDATE account SET version=version+1");
            s.execute("UPDATE account SET version=version+1");
            c.commit();
        }
        assertThat(journal.progress().recorded()).isOne();
        assertThat(journal.project(1)).isOne();
        assertThat(journal.audit().progress().backlog()).isZero();
    }

    @Test
    void failureAtDeferredCommitLeavesNoDebitEventOrReservationOfTheId() throws Exception {
        journal.enable();
        try (var owner = owner()) {
            var cashier = new WalletCashier(owner);
            var order = new WalletCashier.Order(IDS.next(), 103, 1, 1, 45);
            long before = journal.progress().recorded();
            long events = db.count("SELECT count(*) FROM outbox");
            db.exec("ALTER TABLE wallet_log_batch ADD CONSTRAINT reject_test_batch CHECK (false) NOT VALID");
            assertThat(cashier.withdraw(order).status()).isEqualTo(WalletStatus.OUTCOME_UNKNOWN);
            assertThat(db.state(order.id())).isNull();
            assertThat(db.balance(103, 1)).containsExactly(1_000, 0);
            assertThat(db.count("SELECT count(*) FROM outbox")).isEqualTo(events);
            assertThat(db.count("SELECT count(*) FROM wallet_log_buffer")).isZero();
            assertThat(journal.progress().recorded()).isEqualTo(before);
            db.exec("ALTER TABLE wallet_log_batch DROP CONSTRAINT reject_test_batch");
            assertThat(cashier.withdraw(order).status()).isEqualTo(WalletStatus.OK);
            assertThat(cashier.withdraw(order).status()).isEqualTo(WalletStatus.DUPLICATE);
            assertThat(journal.progress().recorded()).isEqualTo(before + 1);
        }
        journal.project(100);
        assertThat(journal.projectedBalance(103, 1).available()).isEqualTo(955);
        assertThat(journal.audit().progress().backlog()).isZero();
    }

    @Test
    void brokenPageOrSnapshotCannotAdvanceCursor() throws SQLException {
        journal.enable();
        db.exec("UPDATE account SET version=version+1");
        db.exec("UPDATE account SET version=version+1");
        db.exec("UPDATE wallet_log_batch SET changes='[[1]]' WHERE seq=2");
        assertThatThrownBy(() -> journal.project(10)).isInstanceOf(SQLException.class).hasMessageContaining("broken");
        assertThat(journal.progress().projected()).isZero();
        assertThat(journal.project(1)).isOne();
        db.exec("DELETE FROM wallet_log_snapshot WHERE entity='account'");
        assertThatThrownBy(journal::rewind).isInstanceOf(SQLException.class).hasMessageContaining("ảnh ví");
        assertThat(journal.progress().projected()).isOne();
    }
}
