package bzn.wallet.pg;

import static bzn.wallet.pg.WalletDb.CHIP;
import static bzn.wallet.pg.WalletDb.GAME;
import static bzn.wallet.pg.WalletDb.GATEWAY;
import static bzn.wallet.pg.WalletDb.POT;
import static bzn.wallet.pg.WalletDb.VND;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import bzn.core.id.Uuid7;
import bzn.core.id.Uuid7Generator;
import bzn.core.time.Clock;
import bzn.testkit.containers.BznContainers;
import bzn.wallet.api.AccountIds;
import bzn.wallet.api.TxState;
import bzn.wallet.api.WalletRequest;
import bzn.wallet.api.WalletResult;
import bzn.wallet.api.WalletStatus;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** Wallet Service trên PostgreSQL 18.7: T-S3-1..5, rào chủ phân vùng, gom commit, outbox, node chết giữa tải. */
class WalletServiceTest {

    private static final PostgreSQLContainer PG = BznContainers.postgres();
    private static final Uuid7Generator IDS = Uuid7Generator.system();
    private static final AtomicLong NEXT_USER = new AtomicLong(10_000);
    private static final UUID HOUSE = AccountIds.house(GAME, VND);
    private static WalletDb db;

    private final CapturingPublisher publisher = new CapturingPublisher();
    private PgWalletService svc;

    @BeforeAll
    static void startDb() throws SQLException {
        PG.start();
        db = new WalletDb(PG).migrate();
    }

    @AfterAll
    static void stopDb() {
        PG.stop();
    }

    @BeforeEach
    void startService() throws SQLException {
        svc = service("node-a", 4).start();
    }

    @AfterEach
    void stopServiceAndCheckLedger() throws SQLException {
        svc.close();
        assertThat(db.violations()).isEmpty();
    }

    @Test
    void openTwoCurrenciesOnceWithoutResetAndRefuseFencedCreator() throws Exception {
        long user = newPlayer(129);
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < 8; i++) {
                long id = i == 0 ? user : NEXT_USER.getAndIncrement();
                var start = new java.util.concurrent.CyclicBarrier(8);
                var results = new java.util.ArrayList<java.util.concurrent.Future<Boolean>>();
                for (int caller = 0; caller < 8; caller++) {
                    results.add(pool.submit(() -> {
                        start.await(5, TimeUnit.SECONDS);
                        return svc.ensurePlayer(id);
                    }));
                }
                for (var result : results) {
                    assertThat(result.get(5, TimeUnit.SECONDS)).isTrue();
                }
                assertThat(svc.balances(id).get()).hasSize(2);
            }
        }
        assertBalance(user, 129, 0);
        assertThat(db.balance(user, CHIP)).containsExactly(0, 0);
        assertThat(svc.balances(user).get()).hasSize(2);
        assertThat(svc.ensurePlayer(-1)).isFalse();
        long fresh = NEXT_USER.getAndIncrement();
        try (var replacement = service("next", 1, AccountIds.partition(fresh)).start()) {
            assertThat(svc.ensurePlayer(fresh)).isFalse();
            assertThat(svc.balances(fresh).get()).isEmpty();
            assertThat(replacement.ensurePlayer(fresh)).isTrue();
            assertThat(replacement.balances(fresh).get()).hasSize(2);
        }
    }

    @Test
    void conflictingPlayerKeyWithoutMatchingOwnerRollsBackBothCurrencies() throws Exception {
        long user = NEXT_USER.getAndIncrement();
        try (var c = db.connect(); var add = c.prepareStatement("""
                INSERT INTO account(account_id,kind,owner_ref,currency,partition_id,aggregate)
                VALUES (?,1,'incorrect-owner',?,?,false)
                """); var remove = c.prepareStatement("DELETE FROM account WHERE account_id=?")) {
            add.setObject(1, AccountIds.player(user, CHIP));
            add.setInt(2, CHIP);
            add.setInt(3, AccountIds.partition(user));
            add.executeUpdate();
            try {
                assertThat(svc.ensurePlayer(user)).isFalse();
                assertThat(svc.balances(user).get()).isEmpty();
            } finally {
                remove.setObject(1, AccountIds.player(user, CHIP));
                remove.executeUpdate();
            }
            assertThat(svc.ensurePlayer(user)).isTrue();
        }
    }

    @Test
    void mixedGroupsReturnInOrderAndAnErrorInTheMiddleRollsBackBeforeRetry() throws Exception {
        long u = newPlayer(1000);
        int part = AccountIds.partition(u);
        svc.close();
        svc = service("mixed-groups", 1, part).start();
        UUID held = IDS.next();
        var initial = spin(IDS.next(), u, 10, 0, 0);
        var action = new WalletRequest.Spin(IDS.next(), IDS.next(), u, VND, GAME, POT, 20, 0, 1);
        var list = new ArrayList<CompletableFuture<WalletResult>>();
        var mixed = List.of(hold(held, u, 200), action, new WalletRequest.Settle(held, u, 100),
                action, spin(IDS.next(), u, 1100, 0, 0), spin(IDS.next(), u, 20, 0, 0),
                new WalletRequest.Settle(held, u, 10), spin(IDS.next(), u, 15, 0, 0));
        try (var locker = db.connect(); var lock = locker.createStatement()) {
            locker.setAutoCommit(false);
            lock.execute("SELECT 1 FROM partition_head WHERE partition_id=" + part + " FOR UPDATE");
            var gate = svc.submit(initial);
            waitUntil(() -> svc.queueDepth(0) == 0, 5_000);
            mixed.forEach(op -> list.add(svc.submit(op)));
            assertThat(svc.queueDepth(0)).isEqualTo(mixed.size());
            locker.rollback();
            assertThat(await(gate).status()).isEqualTo(WalletStatus.OK);
        }
        for (var f : list) await(f);
        assertThat(list).extracting(f -> f.join().status()).containsExactly(WalletStatus.OK, WalletStatus.OK,
                WalletStatus.OK, WalletStatus.DUPLICATE, WalletStatus.INSUFFICIENT_FUNDS, WalletStatus.OK,
                WalletStatus.MISMATCH, WalletStatus.OK);
        assertThat(list).extracting(f -> f.join().available()).containsExactly(790L, 770L, 870L, 870L, 870L, 850L, 850L, 835L);
        assertThat(svc.metrics().grouped.sum()).isEqualTo(8);
        assertThat(svc.metrics().batchFallbacks()).isZero();
        assertBalance(u, 835, 0);

        // Một yêu cầu ở giữa nhóm bị lỗi SQL. Các lệnh xung quanh vẫn chỉ có một hiệu lực.
        UUID fail = IDS.next();
        db.exec("""
                CREATE FUNCTION fail_one_op() RETURNS trigger LANGUAGE plpgsql AS $$
                BEGIN
                    IF NEW.tx_id='%s'::uuid THEN RAISE EXCEPTION 'injected batch failure'; END IF;
                    RETURN NEW;
                END
                $$;
                CREATE TRIGGER fail_one_op BEFORE INSERT ON tx_registry FOR EACH ROW EXECUTE FUNCTION fail_one_op()
                """.formatted(fail));
        list.clear();
        try {
            try (var locker = db.connect(); var lock = locker.createStatement()) {
                locker.setAutoCommit(false);
                lock.execute("SELECT 1 FROM partition_head WHERE partition_id=" + part + " FOR UPDATE");
                var gate = svc.submit(initial);
                waitUntil(() -> svc.queueDepth(0) == 0, 5_000);
                for (int i = 0; i < 9; i++) list.add(svc.submit(spin(i == 4 ? fail : IDS.next(), u, 10, 0, 0)));
                locker.rollback();
                assertThat(await(gate).status()).isEqualTo(WalletStatus.DUPLICATE);
            }
            for (int i = 0; i < 9; i++) {
                assertThat(await(list.get(i)).status()).isEqualTo(i == 4 ? WalletStatus.OUTCOME_UNKNOWN : WalletStatus.OK);
            }
            assertThat(svc.metrics().batchFallbacks()).isOne();
            assertBalance(u, 755, 0);
            assertThat(db.state(fail)).isNull();
        } finally {
            db.exec("DROP TRIGGER fail_one_op ON tx_registry; DROP FUNCTION fail_one_op()");
        }
        var retry = spin(fail, u, 10, 0, 0);
        assertThat(await(svc.submit(retry)).status()).isEqualTo(WalletStatus.OK);
        assertThat(await(svc.submit(retry)).status()).isEqualTo(WalletStatus.DUPLICATE);
        assertBalance(u, 745, 0);
        waitUntil(() -> publisher.topic("balance:" + u).size() == 15, 5_000);
        assertThat(publisher.topic("balance:" + u)).extracting(e -> e.available()).containsExactly(
                990L, 790L, 770L, 870L, 850L, 835L, 825L, 815L, 805L, 795L, 785L, 775L, 765L, 755L, 745L);
    }

    @Test
    void admissionReservesCompletionCapacityWithoutReordering() throws Exception {
        long user = newPlayer(1000);
        int partition = AccountIds.partition(user);
        svc.close();
        svc = service("bound", 1, partition).queueLimits(3, 1).start();
        UUID a = IDS.next();
        UUID b = IDS.next();
        var rejected = hold(IDS.next(), user, 100);
        try (Connection locker = db.connect(); var lock = locker.prepareStatement(
                "SELECT owner_epoch FROM partition_head WHERE partition_id = ? FOR UPDATE")) {
            locker.setAutoCommit(false);
            lock.setInt(1, partition);
            lock.executeQuery().close();
            var first = svc.submit(hold(a, user, 200));
            waitUntil(() -> svc.queueDepth(0) == 0, 5_000);
            var second = svc.submit(hold(b, user, 300));
            var third = svc.submit(hold(IDS.next(), user, 400));
            assertThat(await(svc.submit(rejected)).status()).isEqualTo(WalletStatus.OVERLOADED);
            var cancel = svc.submit(new WalletRequest.Cancel(b, user));
            var settle = new WalletRequest.Settle(a, user, 100);
            assertThat(await(svc.submit(settle)).status()).isEqualTo(WalletStatus.OVERLOADED);
            assertThat(svc.queueDepth(0)).isEqualTo(3);
            locker.rollback();
            assertResult(await(first), WalletStatus.OK, TxState.PENDING);
            assertResult(await(second), WalletStatus.OK, TxState.PENDING);
            assertResult(await(third), WalletStatus.OK, TxState.PENDING);
            assertResult(await(cancel), WalletStatus.OK, TxState.VOIDED);
            assertThat(db.state(rejected.txId())).isNull();
            assertResult(await(svc.submit(settle)), WalletStatus.OK, TxState.POSTED);
            assertResult(await(svc.submit(rejected)), WalletStatus.OK, TxState.PENDING);
            assertBalance(user, 400, 500);
            assertThat(svc.metrics().overloaded()).isEqualTo(2);
            assertThat(svc.metrics().finished()).isEqualTo(svc.metrics().submitted());
        }
    }

    @Test
    void measuredRetryKeepsOneEffectAndCountsBothAttempts() throws Exception {
        long user = newPlayer(1000);
        svc.close();
        svc = service("measure", 1).measureEvery(1).start();
        UUID tx = IDS.next();
        var request = hold(tx, user, 100);
        loseFirstReplyOf(tx);
        long due = Clock.system().nanos() - 5_000_000;
        assertThat(await(svc.submitScheduled(request, due)).status()).isEqualTo(WalletStatus.OUTCOME_UNKNOWN);
        assertResult(await(svc.submit(request)), WalletStatus.DUPLICATE, TxState.PENDING);
        assertBalance(user, 900, 100);
        var timing = svc.metrics().stages();
        for (var stage : WalletStages.Stage.values()) {
            if (stage != WalletStages.Stage.PUBLISH) {
                assertThat(timing.count(stage)).as(stage.name()).isEqualTo(2);
            }
        }
        assertThat(timing.nanos(WalletStages.Stage.SCHEDULE, 990)).isGreaterThanOrEqualTo(5_000_000);
        assertThat(timing.nanos(WalletStages.Stage.TOTAL, 990)).isGreaterThanOrEqualTo(5_000_000);
        assertThat(svc.metrics().submitted()).isEqualTo(2);
        assertThat(svc.metrics().finished()).isEqualTo(2);
    }

    @Test
    void cellDrillConnectionUsesDataSourceTimeout() throws SQLException {
        String url = PG.getJdbcUrl();
        url += (url.contains("?") ? "&" : "?") + "user=" + PG.getUsername() + "&password=" + PG.getPassword();
        WalletDb cell = new WalletDb(url, null, null);
        cell.ds.setSocketTimeout(15);
        try (Connection c = cell.connect()) {
            assertThat(c.getNetworkTimeout()).isEqualTo(15_000);
        }
    }

    private PgWalletService service(String node, int lanes, int... partitions) {
        return new PgWalletService(db.ds, PgWalletService.Config.defaults(node).withLanes(lanes)
                .withPartitions(partitions).withTiming(20, 20, 10), Clock.system(), publisher);
    }

    private static long newPlayer(long initial) throws SQLException {
        long u = NEXT_USER.getAndIncrement();
        db.openPlayers(u, u, VND, initial);
        return u;
    }

    private static WalletResult await(CompletableFuture<WalletResult> f) throws Exception {
        return f.get(15, TimeUnit.SECONDS);
    }

    private static WalletRequest.Hold hold(UUID tx, long user, long amount) {
        return new WalletRequest.Hold(tx, user, VND, GAME, amount, Clock.system().millis() + 60_000);
    }

    private static WalletRequest.Spin spin(UUID tx, long user, long bet, long win, long contribution) {
        return new WalletRequest.Spin(null, tx, user, VND, GAME, POT, bet, win, contribution);
    }

    /** Lần trả lời đầu tiên cho mã này bị mất (sau khi đã commit). */
    private void loseFirstReplyOf(UUID tx) {
        AtomicBoolean lost = new AtomicBoolean();
        svc.setFault(r -> r.txId().equals(tx) && lost.compareAndSet(false, true));
    }

    private static void assertResult(WalletResult r, WalletStatus status, TxState state) {
        assertThat(r.status()).as("status of %s", r).isEqualTo(status);
        assertThat(r.state()).as("state of %s", r).isEqualTo(state);
    }

    private static void assertBalance(long user, long available, long held) throws SQLException {
        assertThat(db.balance(user, VND)).containsExactly(available, held);
    }

    private static void waitUntil(BooleanSupplier cond, long timeoutMs) throws InterruptedException {
        long deadline = Clock.system().millis() + timeoutMs;
        while (!cond.getAsBoolean()) {
            assertThat(Clock.system().millis()).as("timed out").isLessThan(deadline);
            Thread.sleep(10);
        }
    }

    private static long unappliedQuiet() {
        try {
            return db.unapplied();
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    // T-S3-1: hold đã commit nhưng mất phản hồi; phòng chốt ván, loại cược chưa xác nhận bằng cancel(mã gốc); gửi lại
    // hold đua với cancel. Mọi thứ tự: tiền người chơi không đổi, không còn khoản giữ.

    @Test
    void lostHoldReplyThenCancelThenRetry() throws Exception {
        long u = newPlayer(1_000);
        UUID tx = IDS.next();
        loseFirstReplyOf(tx);
        assertThat(await(svc.submit(hold(tx, u, 300))).status()).isEqualTo(WalletStatus.OUTCOME_UNKNOWN);
        assertBalance(u, 700, 300); // đã commit dù phòng không biết

        assertResult(await(svc.submit(new WalletRequest.Cancel(tx, u))), WalletStatus.OK, TxState.VOIDED);
        assertResult(await(svc.submit(hold(tx, u, 300))), WalletStatus.DUPLICATE, TxState.VOIDED);
        assertBalance(u, 1_000, 0);
    }

    @Test
    void cancelArrivesBeforeDelayedHold() throws Exception {
        long u = newPlayer(1_000);
        UUID tx = IDS.next();
        assertResult(await(svc.submit(new WalletRequest.Cancel(tx, u))), WalletStatus.OK, TxState.CANCELLED);
        assertResult(await(svc.submit(hold(tx, u, 300))), WalletStatus.DUPLICATE, TxState.CANCELLED);
        assertResult(await(svc.submit(hold(tx, u, 300))), WalletStatus.DUPLICATE, TxState.CANCELLED);
        assertBalance(u, 1_000, 0);
    }

    @Test
    void retryConfirmsHoldThenCancelVoids() throws Exception {
        long u = newPlayer(1_000);
        UUID tx = IDS.next();
        loseFirstReplyOf(tx);
        assertThat(await(svc.submit(hold(tx, u, 300))).status()).isEqualTo(WalletStatus.OUTCOME_UNKNOWN);
        assertResult(await(svc.submit(hold(tx, u, 300))), WalletStatus.DUPLICATE, TxState.PENDING);
        assertResult(await(svc.submit(new WalletRequest.Cancel(tx, u))), WalletStatus.OK, TxState.VOIDED);
        assertBalance(u, 1_000, 0);
    }

    @Test
    void retryAndCancelRaceAfterLostReply() throws Exception {
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<long[]>> runs = new ArrayList<>();
            for (int i = 0; i < 200; i++) {
                long u = newPlayer(1_000);
                boolean lose = i % 2 == 0; // nửa số lần: hold gốc commit mà mất phản hồi; nửa kia: hold gốc đua với cancel
                runs.add(pool.submit(() -> {
                    UUID tx = IDS.next();
                    CompletableFuture<WalletResult> original;
                    if (lose) {
                        // phòng nhận OUTCOME_UNKNOWN; ở ví hold đã commit
                        original = CompletableFuture.completedFuture(WalletResult.of(WalletStatus.OUTCOME_UNKNOWN));
                        assertThat(svc.submit(hold(tx, u, 300)).get().status()).isEqualTo(WalletStatus.OK);
                    } else {
                        original = svc.submit(hold(tx, u, 300));
                    }
                    Future<WalletResult> retry = pool.submit(() -> svc.submit(hold(tx, u, 300)).get());
                    Future<WalletResult> cancel = pool.submit(() -> svc.submit(new WalletRequest.Cancel(tx, u)).get());
                    original.get();
                    retry.get();
                    WalletResult c = cancel.get();
                    assertThat(c.status()).isIn(WalletStatus.OK, WalletStatus.DUPLICATE);
                    TxState end = db.state(tx);
                    assertThat(end).isIn(TxState.VOIDED, TxState.CANCELLED);
                    if (lose) {
                        assertThat(end).isEqualTo(TxState.VOIDED);
                    }
                    return db.balance(u, VND);
                }));
            }
            for (Future<long[]> r : runs) {
                assertThat(r.get(30, TimeUnit.SECONDS)).containsExactly(1_000L, 0L);
            }
        }
    }

    @Test
    void onlyTheDebitedUserCanSettleOrCancelEvenOnTheSamePartition() throws Exception {
        long owner = newPlayer(1_000);
        long neighbor = newPlayer(800);
        long samePart = owner + AccountIds.PARTITIONS * 100L;
        db.openPlayers(samePart, samePart, VND, 900);
        UUID tx = IDS.next();
        assertResult(await(svc.submit(hold(tx, owner, 300))), WalletStatus.OK, TxState.PENDING);
        var mismatch = WalletResult.of(WalletStatus.MISMATCH);
        for (long other : new long[]{neighbor, samePart}) {
            assertThat(await(svc.submit(new WalletRequest.Settle(tx, other, 100)))).isEqualTo(mismatch);
            assertThat(await(svc.submit(new WalletRequest.Cancel(tx, other)))).isEqualTo(mismatch);
        }
        assertBalance(owner, 700, 300);
        assertBalance(neighbor, 800, 0);
        assertBalance(samePart, 900, 0);
        assertResult(await(svc.submit(new WalletRequest.Settle(tx, owner, 100))), WalletStatus.OK, TxState.POSTED);
        assertThat(await(svc.submit(new WalletRequest.Settle(tx, neighbor, 100)))).isEqualTo(mismatch);
        assertThat(await(svc.submit(new WalletRequest.Cancel(tx, samePart)))).isEqualTo(mismatch);
        assertBalance(owner, 800, 0);

        var cancelled = IDS.next();
        assertResult(await(svc.submit(new WalletRequest.Cancel(cancelled, owner))), WalletStatus.OK, TxState.CANCELLED);
        assertThat(await(svc.submit(new WalletRequest.Cancel(cancelled, samePart)))).isEqualTo(mismatch);
        assertThat(await(svc.submit(hold(cancelled, samePart, 100)))).isEqualTo(mismatch);
        assertResult(await(svc.submit(hold(cancelled, owner, 100))), WalletStatus.DUPLICATE, TxState.CANCELLED);
        assertThat(await(svc.submit(new WalletRequest.Settle(cancelled, neighbor, 100)))).isEqualTo(mismatch);

        // Biên nhận trước V13 chỉ có thông tin phân vùng, phải tiếp tục chặn khoản giữ đến muộn.
        var legacy = IDS.next();
        db.exec("INSERT INTO tx_registry(tx_id,partition_id,kind,state,finished_at) VALUES('"
                + legacy + "'," + AccountIds.partition(owner) + ",1,6,clock_timestamp())");
        assertResult(await(svc.submit(hold(legacy, owner, 300))), WalletStatus.DUPLICATE, TxState.CANCELLED);
        assertThat(await(svc.submit(new WalletRequest.Cancel(legacy, neighbor)))).isEqualTo(mismatch);
        assertBalance(owner, 800, 0);
        assertBalance(samePart, 900, 0);
    }

    @Test
    void currencyOutsideAccountEncodingCannotAliasRealMoney() throws Exception {
        long user = newPlayer(1_000);
        for (int currency : new int[]{VND + 65_536, VND - 65_536, 0}) {
            var hold = new WalletRequest.Hold(IDS.next(), user, currency, GAME, 20, Clock.system().millis() + 60_000);
            var spin = new WalletRequest.Spin(null, IDS.next(), user, currency, GAME, POT, 20, 0, 0);
            assertThat(await(svc.submit(hold)).status()).isEqualTo(WalletStatus.INVALID);
            assertThat(await(svc.submit(spin)).status()).isEqualTo(WalletStatus.INVALID);
        }
        assertBalance(user, 1_000, 0);
    }

    // T-S3-2: cancel có một nghĩa duy nhất ở mọi thứ tự.

    @Test
    void cancelInEveryOrder() throws Exception {
        long u = newPlayer(1_000);

        UUID early = IDS.next(); // tới trước hold: bia mộ chặn hold muộn
        assertResult(await(svc.submit(new WalletRequest.Cancel(early, u))), WalletStatus.OK, TxState.CANCELLED);
        assertResult(await(svc.submit(hold(early, u, 100))), WalletStatus.DUPLICATE, TxState.CANCELLED);
        assertResult(await(svc.submit(new WalletRequest.Cancel(early, u))), WalletStatus.DUPLICATE,
                TxState.CANCELLED);

        UUID pending = IDS.next(); // đang giữ: huỷ, trả tiền; huỷ lần hai không làm gì
        assertResult(await(svc.submit(hold(pending, u, 200))), WalletStatus.OK, TxState.PENDING);
        assertBalance(u, 800, 200);
        assertResult(await(svc.submit(new WalletRequest.Cancel(pending, u))), WalletStatus.OK, TxState.VOIDED);
        assertResult(await(svc.submit(new WalletRequest.Cancel(pending, u))), WalletStatus.DUPLICATE, TxState.VOIDED);
        assertBalance(u, 1_000, 0);

        UUID posted = IDS.next(); // đã chốt: ALREADY_POSTED, không đổi tiền (phải báo động ở phòng)
        assertResult(await(svc.submit(hold(posted, u, 300))), WalletStatus.OK, TxState.PENDING);
        assertResult(await(svc.submit(new WalletRequest.Settle(posted, u, 500))), WalletStatus.OK, TxState.POSTED);
        assertBalance(u, 1_200, 0);
        assertResult(await(svc.submit(new WalletRequest.Cancel(posted, u))), WalletStatus.ALREADY_POSTED,
                TxState.POSTED);
        assertBalance(u, 1_200, 0);

        UUID rejected = IDS.next(); // không đủ tiền: REJECTED, gửi lại cùng kết quả; cancel không làm gì
        assertResult(await(svc.submit(hold(rejected, u, 5_000))), WalletStatus.INSUFFICIENT_FUNDS, TxState.REJECTED);
        assertResult(await(svc.submit(hold(rejected, u, 5_000))), WalletStatus.DUPLICATE, TxState.REJECTED);
        assertResult(await(svc.submit(new WalletRequest.Cancel(rejected, u))), WalletStatus.DUPLICATE,
                TxState.REJECTED);
        assertBalance(u, 1_200, 0);
    }

    // T-S3-3: chốt và hết hạn đua nhau; ai tới trước thắng. Hết hạn thì phòng trả phần thắng ròng bằng chuyển khoản
    // một pha với mã dẫn xuất "expiry-comp".

    @Test
    void settleBeforeExpiryWins() throws Exception {
        long u = newPlayer(1_000);
        UUID tx = IDS.next();
        UUID pending = IDS.next();
        assertResult(await(svc.submit(hold(tx, u, 100))), WalletStatus.OK, TxState.PENDING);
        assertResult(await(svc.submit(hold(pending, u, 100))), WalletStatus.OK, TxState.PENDING);
        assertResult(await(svc.submit(new WalletRequest.Settle(tx, u, 250))), WalletStatus.OK, TxState.POSTED);

        // Đưa cả hai tới hạn sau khi đã chốt. Khoản còn chờ chứng minh đúng phân vùng đã được quét.
        try (Connection c = db.connect(); var due = c.prepareStatement(
                "UPDATE tx_registry SET expires_at = statement_timestamp() - interval '1 second' WHERE tx_id IN (?,?)")) {
            due.setObject(1, tx);
            due.setObject(2, pending);
            assertThat(due.executeUpdate()).isEqualTo(2);
        }
        awaitExpiry(pending);
        assertThat(db.state(tx)).isEqualTo(TxState.POSTED);
        assertResult(await(svc.submit(new WalletRequest.Settle(tx, u, 250))), WalletStatus.DUPLICATE, TxState.POSTED);
        assertThat(await(svc.submit(new WalletRequest.Settle(tx, u, 999))).status()).isEqualTo(WalletStatus.MISMATCH);
        assertBalance(u, 1_150, 0);
    }

    @Test
    void zeroTimingWaitsWhenIdleAndStillReleasesExpiredHolds() throws Exception {
        long user = newPlayer(1_000);
        svc.close();
        var defaults = PgWalletService.Config.defaults("expiry-default");
        var config = defaults.withLanes(1).withPartitions(AccountIds.partition(user)).withTiming(0, 0, 0);
        assertThat(config.expiryEveryMillis()).isPositive().isEqualTo(defaults.expiryEveryMillis());
        assertThat(config.withTiming(17, 0, 0).expiryEveryMillis()).isEqualTo(17);
        assertThatThrownBy(() -> config.withTiming(-1, 0, 0)).isInstanceOf(IllegalArgumentException.class);
        svc = new PgWalletService(db.ds, config, Clock.system(), null).start();
        UUID tx = IDS.next();
        var h = new WalletRequest.Hold(tx, user, VND, GAME, 100, Clock.system().millis() + 50);
        assertResult(await(svc.submit(h)), WalletStatus.OK, TxState.PENDING);
        awaitExpiry(tx);
        assertBalance(user, 1_000, 0);
    }

    @Test
    void expiryBeforeSettleThenRoomPaysNetWin() throws Exception {
        long u = newPlayer(1_000);
        UUID tx = IDS.next();
        WalletRequest.Hold h = new WalletRequest.Hold(tx, u, VND, GAME, 100, Clock.system().millis() + 50);
        assertResult(await(svc.submit(h)), WalletStatus.OK, TxState.PENDING);
        awaitExpiry(tx);
        assertBalance(u, 1_000, 0);
        WalletResult late = await(svc.submit(new WalletRequest.Settle(tx, u, 250)));
        assertResult(late, WalletStatus.NOT_PENDING, TxState.EXPIRED);

        WalletRequest.Credit comp = new WalletRequest.Credit(Uuid7.derive(tx, "expiry-comp"), u, VND, HOUSE, 150);
        assertResult(await(svc.submit(comp)), WalletStatus.OK, TxState.COMMITTED);
        assertResult(await(svc.submit(comp)), WalletStatus.DUPLICATE, TxState.COMMITTED);
        assertBalance(u, 1_150, 0); // như khi chốt đúng hạn
    }

    @Test
    void expiryProbeDoesNotWaitForEpochLockWithoutAnExpiredHold() throws Exception {
        long user = newPlayer(1_000);
        int partition = AccountIds.partition(user);
        svc.close();
        svc = service("expiry-single", 1, partition).start();
        UUID tx = IDS.next();
        assertResult(await(svc.submit(hold(tx, user, 100))), WalletStatus.OK, TxState.PENDING);

        try (Connection locker = db.connect(); var ps = locker.prepareStatement(
                "SELECT owner_epoch FROM partition_head WHERE partition_id = ? FOR UPDATE")) {
            locker.setAutoCommit(false);
            ps.setInt(1, partition);
            ps.executeQuery().close();
            long probes = svc.metrics().expiryProbes.sum();
            long lockedBatches = svc.metrics().expiryLockBatches.sum();
            waitUntil(() -> svc.metrics().expiryProbes.sum() >= probes + 2, 5_000);
            assertThat(svc.metrics().expiryLockBatches.sum()).isEqualTo(lockedBatches);
            assertThat(db.state(tx)).isEqualTo(TxState.PENDING);
            locker.rollback();
        }
    }

    @Test
    void expiryRechecksOwnershipIfFencedBetweenProbeAndWrite() throws Exception {
        long user = newPlayer(1_000);
        int partition = AccountIds.partition(user);
        svc.close();
        svc = service("expiry-old", 1, partition).start();
        UUID tx = IDS.next();
        assertResult(await(svc.submit(hold(tx, user, 100))), WalletStatus.OK, TxState.PENDING);

        try (Connection fence = db.connect(); var update = fence.prepareStatement(
                "UPDATE partition_head SET owner_epoch = owner_epoch + 1, owner_node = 'expiry-new' "
                        + "WHERE partition_id = ?")) {
            fence.setAutoCommit(false);
            update.setInt(1, partition);
            assertThat(update.executeUpdate()).isEqualTo(1); // chưa công bố epoch mới, nhưng đang giữ khoá ghi
            long before = svc.metrics().expiryLockBatches.sum();
            try (Connection c = db.connect(); var due = c.prepareStatement(
                    "UPDATE tx_registry SET expires_at = statement_timestamp() - interval '1 second' WHERE tx_id = ?")) {
                due.setObject(1, tx);
                assertThat(due.executeUpdate()).isEqualTo(1); // khoản tới hạn thấy được trước khi công bố rào
            }
            waitUntil(() -> svc.metrics().expiryLockBatches.sum() > before, 5_000);
            fence.commit();
        }
        waitUntil(() -> svc.ownedPartitions().length == 0, 5_000);
        assertThat(db.state(tx)).isEqualTo(TxState.PENDING);
        assertBalance(user, 900, 100);
        assertThat(svc.metrics().expired()).isZero();
    }

    @Test
    void settleAndExpiryRace() throws Exception {
        int n = 200;
        long first = NEXT_USER.getAndAdd(n);
        db.openPlayers(first, first + n - 1, VND, 1_000);
        Random rnd = new Random(33);
        int[] expiryIn = new int[n];
        int[] settleAfter = new int[n];
        long[] payout = new long[n];
        for (int i = 0; i < n; i++) {
            expiryIn[i] = rnd.nextInt(40);
            settleAfter[i] = rnd.nextInt(40);
            payout[i] = rnd.nextBoolean() ? 0 : 100 + rnd.nextInt(300);
        }
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<Void>> runs = new ArrayList<>();
            for (int i = 0; i < n; i++) {
                int k = i;
                runs.add(pool.submit(() -> {
                    long u = first + k;
                    UUID tx = IDS.next();
                    // Hai ca kiểm soát bắt buộc: chốt trước hạn và chờ hết hạn rồi mới chốt.
                    // Với 198 ca còn lại, thứ tự có thể nghiêng hết về một phía nếu máy bận.
                    long expiryDelay = k == 0 ? 60_000 : k == 1 ? 0 : expiryIn[k];
                    WalletRequest.Hold h = new WalletRequest.Hold(tx, u, VND, GAME, 100,
                            Clock.system().millis() + expiryDelay);
                    assertResult(await(svc.submit(h)), WalletStatus.OK, TxState.PENDING);
                    if (k == 1) {
                        awaitExpiry(tx);
                    } else if (k >= 2) {
                        Thread.sleep(settleAfter[k]);
                    }
                    WalletResult s = await(svc.submit(new WalletRequest.Settle(tx, u, payout[k])));
                    if (k == 0) {
                        assertResult(s, WalletStatus.OK, TxState.POSTED);
                    } else if (k == 1) {
                        assertResult(s, WalletStatus.NOT_PENDING, TxState.EXPIRED);
                    }
                    if (s.status() == WalletStatus.OK) {
                        assertResult(s, WalletStatus.OK, TxState.POSTED);
                        assertThat(db.balance(u, VND)).containsExactly(900 + payout[k], 0L);
                    } else {
                        assertResult(s, WalletStatus.NOT_PENDING, TxState.EXPIRED);
                        long net = payout[k] - 100;
                        if (net > 0) {
                            WalletRequest.Credit comp = new WalletRequest.Credit(Uuid7.derive(tx, "expiry-comp"), u, VND,
                                    HOUSE, net);
                            assertThat(await(svc.submit(comp)).status()).isEqualTo(WalletStatus.OK);
                        }
                        assertThat(db.balance(u, VND)).containsExactly(1_000 + Math.max(0, net), 0L);
                    }
                    return null;
                }));
            }
            for (Future<Void> r : runs) {
                r.get(30, TimeUnit.SECONDS);
            }
        }
    }

    private static void awaitExpiry(UUID tx) throws InterruptedException {
        waitUntil(() -> {
            try {
                return db.state(tx) == TxState.EXPIRED;
            } catch (SQLException e) {
                throw new IllegalStateException(e);
            }
        }, 5_000);
    }

    // T-S3-4: hai lần đóng góp hũ commit đảo thứ tự; bộ áp dụng chạy giữa hai lần commit; mỗi bút toán được cộng đúng
    // một lần.

    @Test
    void outOfOrderContributionsAreAppliedExactlyOnce() throws Exception {
        svc.close(); // làm tay bộ áp dụng, không để bộ áp dụng nền chen vào
        long u1 = newPlayer(1_000);
        long u2 = newPlayer(1_000);
        db.openAggregate(AccountIds.HOUSE, 77, VND, true);
        UUID pot = db.openAggregate(AccountIds.JACKPOT, 77, VND, false);
        try (Connection a = db.connect(); Connection b = db.connect(); Connection applier = db.connect()) {
            a.setAutoCommit(false);
            b.setAutoCommit(false);
            applier.setAutoCommit(false);
            UUID txA = IDS.next();
            UUID txB = IDS.next(); // B có mã lớn hơn nhưng commit trước
            assertThat(rawSpin(a, txA, u1, pot, 7)).isZero();
            assertThat(rawSpin(b, txB, u2, pot, 5)).isZero();
            b.commit();
            assertThat(apply(applier, pot)).containsExactly(1, 5);
            a.commit();
            assertThat(apply(applier, pot)).containsExactly(1, 12);
            assertThat(apply(applier, pot)).containsExactly(0, 12);
        }
        assertThat(db.count("SELECT count(*) FROM aggregate_pending WHERE account_id = ?", pot)).isZero();
        assertThat(db.violations()).isEmpty();
    }

    @Test
    void indexedPotSelectionMatchesOriginalForSharedDedicatedAndMissingAccounts() throws Exception {
        long player = newPlayer(1000);
        int game = 7310;
        for (int currency : new int[]{VND, CHIP}) {
            db.openAggregate(AccountIds.HOUSE, game, currency, true);
            db.openAggregate(AccountIds.JACKPOT, game, currency, false);
            db.openAggregate(AccountIds.HOUSE, game + 1, currency, true);
        }
        try (var c = db.connect(); var q = c.createStatement();
                var file = WalletServiceTest.class.getResourceAsStream("/db/wallet/V8__jackpot_tiers.sql")) {
            // Biên dịch hàm đối chứng nguyên gốc trong phiên thử, không sao chép luật sang mã Java.
            String migration = new String(java.util.Objects.requireNonNull(file).readAllBytes(),
                    java.nio.charset.StandardCharsets.UTF_8);
            int start = migration.indexOf("CREATE FUNCTION bzn_wallet_target_pot");
            q.execute(migration.substring(start, migration.indexOf("$$;", start) + 3)
                    .replace("FUNCTION bzn_wallet_target_pot", "FUNCTION pg_temp.previous_pot"));
            q.execute("SELECT bzn_wallet_open_tier(7310,100,1,7311)");
            q.execute("SELECT bzn_wallet_open_tier(7310,200,1,7312)");
            q.execute("SELECT bzn_wallet_open_tier(7310,100,2,7313)");
            try (var compare = c.prepareStatement("""
                    WITH candidates AS (
                        SELECT bzn_wallet_account_id(1,?,pc) AS player, bzn_wallet_account_id(2,g,hc) AS house,
                            bzn_wallet_account_id(3,hint,cc) AS suggested, stake
                        FROM unnest(ARRAY[1,2,3]) pc,unnest(ARRAY[1,2]) hc,unnest(ARRAY[1,2]) cc,
                             unnest(ARRAY[7310,7311,7314]) g,unnest(ARRAY[7310,7311,7312,7313,7314,NULL]) hint,
                             unnest(ARRAY[100,200,300,NULL]) stake
                    ), results AS MATERIALIZED (
                        SELECT pg_temp.previous_pot(player,house,suggested,stake) AS previous,
                               bzn_wallet_target_pot(player,house,suggested,stake) AS current
                        FROM candidates
                    )
                    SELECT count(*),count(current),count(*) FILTER (WHERE previous IS DISTINCT FROM current) FROM results
                    """)) {
                compare.setLong(1, player);
                try (var result = compare.executeQuery()) {
                    assertThat(result.next()).isTrue();
                    assertThat(result.getInt(1)).isEqualTo(864);
                    assertThat(result.getInt(2)).isPositive();
                    assertThat(result.getInt(3)).isZero();
                }
            }
        }
    }

    @Test
    void dedicatedPotChecksHouseStakeCurrencyAndOnlyPublishesAppliedFunds() throws Exception {
        svc.close();
        svc = new PgWalletService(db.ds, PgWalletService.Config.defaults("tiers").withLanes(4)
                .withTiming(0, 0, 0), Clock.system(), publisher).start();
        long game = 1100;
        long pot = 1200;
        long u = newPlayer(1_000);
        db.openAggregate(AccountIds.HOUSE, game, VND, true);
        db.openAggregate(AccountIds.HOUSE, game, CHIP, true);
        try (var c = db.connect(); var s = c.createStatement()) {
            s.execute("SELECT bzn_wallet_open_tier(1100,100," + VND + ",1200)");
            s.execute("SELECT bzn_wallet_open_tier(1100,100," + VND + ",1200)");
            assertThatThrownBy(() -> s.execute("SELECT bzn_wallet_open_tier(1100,200," + VND + ",1200)"))
                    .isInstanceOf(SQLException.class);
        }
        var denied = new WalletRequest.Spin(IDS.next(), IDS.next(), u, VND, GAME, pot, 100, 0, 10);
        assertThat(await(svc.submit(denied)).status()).isEqualTo(WalletStatus.NO_ACCOUNT);
        var wrongStake = new WalletRequest.Spin(IDS.next(), IDS.next(), u, VND, game, pot, 101, 0, 0, true);
        assertThat(await(svc.submit(wrongStake)).status()).isEqualTo(WalletStatus.NO_ACCOUNT);
        var wrongCurrency = new WalletRequest.Spin(IDS.next(), IDS.next(), u, CHIP, game, pot, 100, 0, 0, true);
        assertThat(await(svc.submit(wrongCurrency)).status()).isEqualTo(WalletStatus.NO_ACCOUNT);
        assertThat(db.balance(u, VND)).containsExactly(1_000, 0);
        var ok = new WalletRequest.Spin(IDS.next(), IDS.next(), u, VND, game, game, 100, 0, 12);
        assertResult(await(svc.submit(ok)), WalletStatus.OK, TxState.COMMITTED);
        String visible = "SELECT available FROM wallet_jackpot_balance WHERE game_id=1100 AND stake=100 AND currency=?";
        assertThat(db.count(visible, VND)).isZero();
        try (var c = db.connect()) {
            c.setAutoCommit(false);
            assertThat(apply(c, AccountIds.jackpot(pot, VND))).containsExactly(1, 12);
        }
        assertThat(db.count(visible, VND)).isEqualTo(12);
        var viaCredit = new WalletRequest.Credit(IDS.next(), u, VND, AccountIds.jackpot(pot, VND), 12);
        var otherCurrency = new WalletRequest.Credit(IDS.next(), u, VND, AccountIds.house(game, CHIP), 12);
        assertThat(await(svc.submit(viaCredit)).status()).isEqualTo(WalletStatus.INVALID);
        assertThat(await(svc.submit(otherCurrency)).status()).isEqualTo(WalletStatus.INVALID);
        assertThat(db.count(visible, VND)).isEqualTo(12);
        var theft = new WalletRequest.Spin(IDS.next(), IDS.next(), u, VND, GAME, pot, 100, 0, 0, true);
        assertThat(await(svc.submit(theft)).status()).isEqualTo(WalletStatus.NO_ACCOUNT);
        assertThat(db.count(visible, VND)).isEqualTo(12);
        var jackpot = new WalletRequest.Spin(IDS.next(), IDS.next(), u, VND, game, game, 100, 0, 0, true);
        assertThat(await(svc.submit(jackpot)).jackpot()).isEqualTo(12);
        assertThat(await(svc.submit(jackpot)).jackpot()).isEqualTo(12);
        assertThat(db.count(visible, VND)).isZero();
        assertThat(db.balance(u, VND)).containsExactly(812, 0);
    }

    @Test
    void jackpotPaysTheAppliedPotOnceAcrossLanesAndLostReply() throws Exception {
        svc.close();
        svc = new PgWalletService(db.ds, PgWalletService.Config.defaults("jackpot").withLanes(4)
                .withTiming(0, 0, 0), Clock.system(), publisher).start();
        long first = newPlayer(1_000);
        long second = newPlayer(1_000);
        long potId = 78;
        db.openAggregate(AccountIds.HOUSE, potId, VND, true);
        UUID pot = db.openAggregate(AccountIds.JACKPOT, potId, VND, false);
        var contribution = new WalletRequest.Spin(IDS.next(), IDS.next(), first, VND, potId, potId, 100, 0, 20);
        assertResult(await(svc.submit(contribution)), WalletStatus.OK, TxState.COMMITTED);
        try (Connection c = db.connect()) {
            c.setAutoCommit(false);
            assertThat(apply(c, pot)).containsExactly(1, 20);
        }

        var win = new WalletRequest.Spin(IDS.next(), IDS.next(), first, VND, potId, potId, 100, 5, 1, true);
        var other = new WalletRequest.Spin(IDS.next(), IDS.next(), second, VND, potId, potId, 100, 5, 1, true);
        loseFirstReplyOf(win.txId());
        var a = svc.submit(win);
        var b = svc.submit(other);
        assertThat(await(a).status()).isEqualTo(WalletStatus.OUTCOME_UNKNOWN);
        var bResult = await(b);
        var retry = await(svc.submit(win));
        assertResult(retry, WalletStatus.DUPLICATE, TxState.COMMITTED);
        assertThat(retry.jackpot() + bResult.jackpot()).isEqualTo(20);
        try (Connection c = db.connect()) {
            c.setAutoCommit(false);
            assertThat(apply(c, pot)).containsExactly(2, 2);
        }
        assertThat(await(svc.submit(win)).jackpot()).isEqualTo(retry.jackpot());
        assertThat(await(svc.submit(other)).jackpot()).isEqualTo(bResult.jackpot());
        assertThat(db.balance(first, VND)).containsExactly(805 + retry.jackpot(), 0);
        assertThat(db.balance(second, VND)).containsExactly(905 + bResult.jackpot(), 0);
        assertThat(db.balance(pot)).containsExactly(2, 0);
        assertThat(db.count("SELECT count(*) FROM ledger_entry WHERE account_id=? AND amount < 0", pot)).isOne();
    }

    private static int rawSpin(Connection c, UUID tx, long user, UUID pot, long contribution) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT result FROM bzn_wallet_spin(?, ?, ?, ?, ?, ?, ?, ?, ?)")) {
            ps.setObject(1, null);
            ps.setObject(2, tx);
            ps.setObject(3, AccountIds.player(user, VND));
            ps.setObject(4, AccountIds.house(77, VND));
            ps.setObject(5, pot);
            ps.setLong(6, 100);
            ps.setLong(7, 0);
            ps.setLong(8, contribution);
            ps.setBytes(9, new byte[16]);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getInt(1);
            }
        }
    }

    private static long[] apply(Connection c, UUID account) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT applied, base FROM bzn_wallet_apply(?)")) {
            ps.setObject(1, account);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                long[] out = {rs.getLong(1), rs.getLong(2)};
                c.commit();
                return out;
            }
        }
    }

    @Test
    void concurrentContributionsUnderBackgroundApplier() throws Exception {
        int users = 64;
        long first = NEXT_USER.getAndAdd(users);
        db.openPlayers(first, first + users - 1, VND, 1_000_000);
        UUID pot = AccountIds.jackpot(POT, VND);
        long potBefore = db.balance(pot)[0];
        AtomicLong contributed = new AtomicLong();
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<?>> runs = new ArrayList<>();
            for (int t = 0; t < 8; t++) {
                int seed = t;
                runs.add(pool.submit(() -> {
                    Random rnd = new Random(seed);
                    List<CompletableFuture<WalletResult>> pending = new ArrayList<>();
                    List<Long> contribs = new ArrayList<>();
                    for (int i = 0; i < 250; i++) {
                        long bet = 100 + rnd.nextInt(900);
                        long c = bet / 100;
                        pending.add(svc.submit(spin(IDS.next(), first + rnd.nextInt(users), bet,
                                rnd.nextInt(4) == 0 ? bet * 2 : 0, c)));
                        contribs.add(c);
                    }
                    for (int i = 0; i < pending.size(); i++) {
                        WalletResult r = pending.get(i).get();
                        assertThat(r.status()).isEqualTo(WalletStatus.OK);
                        contributed.addAndGet(contribs.get(i));
                    }
                    return null;
                }));
            }
            for (Future<?> r : runs) {
                r.get(60, TimeUnit.SECONDS);
            }
        }
        waitUntil(() -> unappliedQuiet() == 0, 10_000);
        assertThat(db.balance(pot)[0]).isEqualTo(potBefore + contributed.get());
        assertThat(svc.metrics().entriesApplied()).isGreaterThanOrEqualTo(2_000);
    }

    // T-S3-5: sổ chống trùng qua ranh giới tháng; mã quá cũ không bao giờ được thực hiện như giao dịch mới.

    @Test
    void idempotencyAcrossMonthBoundary() throws Exception {
        long u = newPlayer(1_000);
        long lastMsOfNovember = Instant.parse("2026-11-30T23:59:59.999Z").toEpochMilli();
        UUID nov = new Uuid7Generator(() -> lastMsOfNovember, new Random(5)).next();
        UUID gateway = AccountIds.external(GATEWAY, VND);
        WalletRequest.Credit deposit = new WalletRequest.Credit(nov, u, VND, gateway, 100);
        assertResult(await(svc.submit(deposit)), WalletStatus.OK, TxState.COMMITTED);
        // gửi lại sau nửa đêm cuối tháng (hôm nay đã sang tháng 12): vẫn trùng, chỉ một lần chuyển tiền
        assertResult(await(svc.submit(deposit)), WalletStatus.DUPLICATE, TxState.COMMITTED);
        assertThat(await(svc.submit(new WalletRequest.Credit(nov, u, VND, gateway, 101))).status())
                .isEqualTo(WalletStatus.MISMATCH);
        assertBalance(u, 1_100, 0);
        assertThat(db.count("SELECT count(*) FROM tx_registry_202611 WHERE tx_id = ?", nov)).isEqualTo(1);

        long september = Instant.parse("2026-09-15T00:00:00Z").toEpochMilli();
        UUID old = new Uuid7Generator(() -> september, new Random(6)).next();
        assertThat(await(svc.submit(new WalletRequest.Credit(old, u, VND, gateway, 100))).status())
                .isEqualTo(WalletStatus.TX_EXPIRED);
        WalletRequest.Spin oldAction = new WalletRequest.Spin(old, IDS.next(), u, VND, GAME, POT, 10, 0, 0);
        assertThat(await(svc.submit(oldAction)).status()).isEqualTo(WalletStatus.ACTION_EXPIRED);
        assertThat(db.count("SELECT count(*) FROM tx_registry WHERE tx_id = ?", old)).isZero();
        assertBalance(u, 1_100, 0);
    }

    @Test
    void conflictingSpinNeverBecomesADuplicateOrConsumesTheNewAction() throws Exception {
        long user = newPlayer(1_000);
        long other = newPlayer(500);
        var original = new WalletRequest.Spin(IDS.next(), IDS.next(), user, VND, GAME, POT, 10, 30, 1);
        assertResult(await(svc.submit(original)), WalletStatus.OK, TxState.COMMITTED);
        var conflicting = new WalletRequest.Spin(IDS.next(), original.txId(), other, VND, GAME, POT, 20, 0, 1);
        for (int i = 0; i < 2; i++) {
            assertThat(await(svc.submit(conflicting)).status()).isEqualTo(WalletStatus.MISMATCH);
        }
        assertThat(db.count("SELECT count(*) FROM action_registry WHERE action_id=?", conflicting.actionId())).isZero();
        var fresh = new WalletRequest.Spin(conflicting.actionId(), IDS.next(), other, VND, GAME, POT, 20, 0, 1);
        assertResult(await(svc.submit(fresh)), WalletStatus.OK, TxState.COMMITTED);
        assertResult(await(svc.submit(original)), WalletStatus.DUPLICATE, TxState.COMMITTED);
        assertBalance(user, 1_020, 0);
        assertBalance(other, 480, 0);
    }

    @Test
    void aLegacyConflictingReceiptCannotProveASpinAndAnUnknownPlayerCanRetry() throws Exception {
        long user = NEXT_USER.getAndIncrement();
        var request = new WalletRequest.Spin(IDS.next(), IDS.next(), user, VND, GAME, POT, 12, 0, 0);
        assertThat(await(svc.submit(request)).status()).isEqualTo(WalletStatus.NO_ACCOUNT);
        db.openPlayers(user, user, VND, 300);
        assertResult(await(svc.submit(request)), WalletStatus.OK, TxState.COMMITTED);
        var oldAlias = new WalletRequest.Spin(IDS.next(), request.txId(), user, VND, GAME, POT, 20, 0, 0);
        var missing = new WalletRequest.Spin(IDS.next(), IDS.next(), user, VND, GAME, POT, 20, 0, 0);
        try (var c = db.connect(); var insert = c.prepareStatement(
                "INSERT INTO action_registry(action_id,tx_id,request_hash) VALUES(?,?,?)")) {
            for (var saved : List.of(oldAlias, missing)) {
                insert.setObject(1, saved.actionId());
                insert.setObject(2, saved.txId());
                insert.setBytes(3, RequestHash.of(saved));
                insert.executeUpdate();
            }
        }
        assertThat(await(svc.submit(oldAlias))).isEqualTo(WalletResult.of(WalletStatus.MISMATCH));
        assertThat(await(svc.submit(missing))).isEqualTo(WalletResult.of(WalletStatus.MISMATCH));
        assertThat(db.state(missing.txId())).isNull();
        assertResult(await(svc.submit(request)), WalletStatus.DUPLICATE, TxState.COMMITTED);
        assertBalance(user, 288, 0);
    }

    @Test
    void sameActionOnTwoLanesHasOneReceiptAndOneDebit() throws Exception {
        long first = newPlayer(100);
        long second = newPlayer(100);
        var action = IDS.next();
        var a = new WalletRequest.Spin(action, IDS.next(), first, VND, GAME, POT, 20, 0, 0);
        var b = new WalletRequest.Spin(action, IDS.next(), second, VND, GAME, POT, 20, 0, 0);
        var one = svc.submit(a);
        var two = svc.submit(b);
        var oneStatus = await(one).status();
        assertThat(List.of(oneStatus, await(two).status()))
                .containsExactlyInAnyOrder(WalletStatus.OK, WalletStatus.MISMATCH);
        var won = oneStatus == WalletStatus.OK ? a : b;
        var lost = won == a ? b : a;
        assertResult(await(svc.submit(won)), WalletStatus.DUPLICATE, TxState.COMMITTED);
        assertThat(await(svc.submit(lost))).isEqualTo(WalletResult.of(WalletStatus.MISMATCH));
        assertThat(db.state(lost.txId())).isNull();
        assertThat(db.count("SELECT count(*) FROM action_registry WHERE action_id=?", action)).isOne();
        assertBalance(won.userId(), 80, 0);
        assertBalance(lost.userId(), 100, 0);
    }

    @Test
    void actionIdMismatchIsRejected() throws Exception {
        long u = newPlayer(1_000);
        UUID action = IDS.next();
        UUID tx = IDS.next();
        WalletRequest.Spin s = new WalletRequest.Spin(action, tx, u, VND, GAME, POT, 10, 30, 0);
        assertResult(await(svc.submit(s)), WalletStatus.OK, TxState.COMMITTED);
        assertResult(await(svc.submit(s)), WalletStatus.DUPLICATE, TxState.COMMITTED);
        WalletRequest.Spin otherBet = new WalletRequest.Spin(action, tx, u, VND, GAME, POT, 20, 30, 0);
        assertThat(await(svc.submit(otherBet)).status()).isEqualTo(WalletStatus.MISMATCH);
        WalletRequest.Spin otherTx = new WalletRequest.Spin(action, IDS.next(), u, VND, GAME, POT, 10, 30, 0);
        assertThat(await(svc.submit(otherTx)).status()).isEqualTo(WalletStatus.MISMATCH);
        assertBalance(u, 1_020, 0);
    }

    /** Bộ nhớ đệm mốc trực tuyến cũ hơn thực tế (phân vùng vừa chuyển ra kho): CSDL vẫn chặn, trả TX_EXPIRED. */
    @Test
    void archivedPartitionIsRejectedByDatabaseEvenWithStaleCache() throws Exception {
        long u = newPlayer(1_000);
        db.exec("SELECT bzn_wallet_ensure_partitions('2026-08-01', 1)");
        svc.refreshOldestOnline();
        for (String t : new String[] {"tx_registry", "ledger_entry", "action_registry", "outbox"}) {
            db.exec("ALTER TABLE " + t + " DETACH PARTITION " + t + "_202608");
            db.exec("DROP TABLE " + t + "_202608");
        }
        long august = Instant.parse("2026-08-20T00:00:00Z").toEpochMilli();
        UUID tx = new Uuid7Generator(() -> august, new Random(7)).next();
        assertThat(await(svc.submit(hold(tx, u, 100))).status()).isEqualTo(WalletStatus.TX_EXPIRED);
        assertBalance(u, 1_000, 0);
        assertThat(svc.metrics().batchFallbacks()).isPositive();
        svc.refreshOldestOnline();
        assertThat(await(svc.submit(hold(tx, u, 100))).status()).isEqualTo(WalletStatus.TX_EXPIRED);
    }

    // T-W0, T-W0-ERR (kế hoạch engine 1.0, mục 3): lỗi 23514 của mã còn trong cửa sổ trực tuyến không phải hết hạn.

    @Test
    void startupMaintenanceKeepsMoreThanFortyFiveDaysOfPartitions() {
        assertThat(svc.metrics().partitionMaintenanceFailures()).isZero();
        assertThat(svc.metrics().partitionsCoveredUntilMillis() - Clock.system().millis())
                .isGreaterThan(TimeUnit.DAYS.toMillis(45));
    }

    @Test
    void missingMonthPartitionIsUnknownThenRetryAppliesOnce() throws Exception {
        long u = newPlayer(1_000);
        long may2031 = Instant.parse("2031-05-20T00:00:00Z").toEpochMilli();
        UUID tx = new Uuid7Generator(() -> may2031, new Random(11)).next();
        UUID action = new Uuid7Generator(() -> may2031, new Random(12)).next();
        WalletRequest.Hold h = hold(tx, u, 100);
        WalletRequest.Spin s = new WalletRequest.Spin(action, IDS.next(), u, VND, GAME, POT, 10, 0, 0);
        long checks = svc.metrics().checkViolations();
        long constraints = svc.metrics().constraintViolations();
        assertResult(await(svc.submit(h)), WalletStatus.OUTCOME_UNKNOWN, null);
        assertResult(await(svc.submit(s)), WalletStatus.OUTCOME_UNKNOWN, null);
        assertThat(svc.metrics().checkViolations()).isGreaterThan(checks);
        assertThat(svc.metrics().constraintViolations()).as("thiếu phân vùng không có tên ràng buộc").isEqualTo(constraints);
        assertBalance(u, 1_000, 0);
        db.exec("SELECT bzn_wallet_ensure_partitions('2031-05-01', 1)");
        assertResult(await(svc.submit(h)), WalletStatus.OK, TxState.PENDING);
        assertResult(await(svc.submit(h)), WalletStatus.DUPLICATE, TxState.PENDING);
        assertResult(await(svc.submit(s)), WalletStatus.OK, TxState.COMMITTED);
        assertResult(await(svc.submit(s)), WalletStatus.DUPLICATE, TxState.COMMITTED);
        assertBalance(u, 890, 100);
    }

    @Test
    void otherCheckViolationIsUnknownNotRejectedThenRetryAppliesOnce() throws Exception {
        long u = newPlayer(1_000);
        UUID tx = IDS.next();
        assertResult(await(svc.submit(hold(tx, u, 100))), WalletStatus.OK, TxState.PENDING);
        UUID account = AccountIds.player(u, VND);
        db.exec("UPDATE account SET held = 0 WHERE account_id = '" + account + "'"); // sổ hỏng: held - 100 < 0
        WalletRequest.Settle settle = new WalletRequest.Settle(tx, u, 150);
        long constraints = svc.metrics().constraintViolations();
        assertResult(await(svc.submit(settle)), WalletStatus.OUTCOME_UNKNOWN, null);
        assertThat(db.state(tx)).isEqualTo(TxState.PENDING);
        assertThat(svc.metrics().constraintViolations()).isEqualTo(constraints + 1);
        db.exec("UPDATE account SET held = 100 WHERE account_id = '" + account + "'");
        assertResult(await(svc.submit(settle)), WalletStatus.OK, TxState.POSTED);
        assertResult(await(svc.submit(settle)), WalletStatus.DUPLICATE, TxState.POSTED);
        assertBalance(u, 1_050, 0);
    }

    // Rào chủ phân vùng (kế hoạch 5.3).

    @Test
    void fencedOwnerCannotWrite() throws Exception {
        long u = newPlayer(1_000);
        long other = newPlayer(1_000);
        int p = AccountIds.partition(u);
        assertThat(AccountIds.partition(other)).isNotEqualTo(p);
        assertResult(await(svc.submit(spin(IDS.next(), u, 10, 0, 0))), WalletStatus.OK, TxState.COMMITTED);

        try (PgWalletService b = service("node-b", 1, p).start()) {
            assertThat(await(svc.submit(spin(IDS.next(), u, 10, 0, 0))).status()).isEqualTo(WalletStatus.NOT_OWNER);
            assertThat(svc.ownedPartitions()).doesNotContain(p);
            assertResult(await(b.submit(spin(IDS.next(), u, 10, 0, 0))), WalletStatus.OK, TxState.COMMITTED);
            assertResult(await(svc.submit(spin(IDS.next(), other, 10, 0, 0))), WalletStatus.OK, TxState.COMMITTED);
            assertThat(await(b.submit(spin(IDS.next(), other, 10, 0, 0))).status()).isEqualTo(WalletStatus.NOT_OWNER);
        }
        assertBalance(u, 980, 0);
        assertBalance(other, 990, 0);
    }

    @Test
    void fenceWaitsForInFlightBatch() throws Exception {
        int p = 900;
        try (Connection owner = db.connect(); Connection fencer = db.connect();
             ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            owner.setAutoCommit(false);
            try (PreparedStatement ps = owner.prepareStatement(
                    "SELECT owner_epoch FROM partition_head WHERE partition_id = ? FOR SHARE")) {
                ps.setInt(1, p);
                ps.executeQuery().close();
            }
            Future<Long> fenced = pool.submit(() -> {
                try (PreparedStatement ps = fencer.prepareStatement(
                        "SELECT owner_epoch FROM bzn_wallet_fence(ARRAY[?], 'node-x')")) {
                    ps.setInt(1, p);
                    try (ResultSet rs = ps.executeQuery()) {
                        rs.next();
                        return rs.getLong(1);
                    }
                }
            });
            Thread.sleep(300);
            assertThat(fenced.isDone()).as("fence must wait for the owner's batch").isFalse();
            owner.commit();
            assertThat(fenced.get(5, TimeUnit.SECONDS)).isPositive();
        }
    }

    // Gom commit và outbox.

    @Test
    void concurrentHistoryHasASequentialOrderRespectingCompletionTimes() throws Exception {
        long user = newPlayer(100_000);
        var ticks = new AtomicLong();
        record Entry(long start, long end, int debit, WalletResult result) { }
        List<Entry> history = new ArrayList<>();
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var jobs = new ArrayList<Future<Entry>>();
            for (int i = 1; i <= 128; i++) {
                int debit = i;
                jobs.add(pool.submit(() -> {
                    long start = ticks.incrementAndGet();
                    var result = await(svc.submit(spin(IDS.next(), user, debit, 0, 0)));
                    return new Entry(start, ticks.incrementAndGet(), debit, result);
                }));
            }
            for (var job : jobs) {
                history.add(job.get(10, TimeUnit.SECONDS));
            }
        }
        history.sort(java.util.Comparator.comparingLong(e -> e.result().version()));
        long version = 1;
        long balance = 100_000;
        long latestStart = 0;
        for (var event : history) {
            assertThat(event.end()).isGreaterThan(latestStart);
            latestStart = Math.max(latestStart, event.start());
            balance -= event.debit();
            assertThat(event.result().status()).isEqualTo(WalletStatus.OK);
            assertThat(event.result().version()).isEqualTo(++version);
            assertThat(event.result().available()).isEqualTo(balance);
        }
        assertBalance(user, balance, 0);
    }

    @Test
    void groupCommitBatchesConcurrentRequests() throws Exception {
        svc.close();
        // Phép thử gom 3.200 lệnh cùng lúc, dùng hạn mức riêng để không đo nhầm đường từ chối W2.
        svc = service("node-a", 1).queueLimits(4096, 128).start();
        int users = 256;
        long first = NEXT_USER.getAndAdd(users);
        db.openPlayers(first, first + users - 1, VND, 1_000_000);
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<?>> runs = new ArrayList<>();
            for (int t = 0; t < 16; t++) {
                int seed = t;
                runs.add(pool.submit(() -> {
                    Random rnd = new Random(seed);
                    List<CompletableFuture<WalletResult>> pending = new ArrayList<>();
                    for (int i = 0; i < 200; i++) {
                        pending.add(svc.submit(spin(IDS.next(), first + rnd.nextInt(users), 100, 0, 1)));
                    }
                    for (CompletableFuture<WalletResult> f : pending) {
                        assertThat(f.get().status()).isEqualTo(WalletStatus.OK);
                    }
                    return null;
                }));
            }
            for (Future<?> r : runs) {
                r.get(60, TimeUnit.SECONDS);
            }
        }
        WalletMetrics m = svc.metrics();
        assertThat(m.ops()).isEqualTo(3_200);
        assertThat((double) m.ops() / m.batches()).as(m.toString()).isGreaterThan(2.0);
    }

    @Test
    void balanceEventsArePublishedInVersionOrder() throws Exception {
        long u = newPlayer(1_000);
        for (int i = 0; i < 30; i++) {
            assertThat(await(svc.submit(spin(IDS.next(), u, 10, i % 3 == 0 ? 20 : 0, 0))).status())
                    .isEqualTo(WalletStatus.OK);
        }
        UUID tx = IDS.next();
        assertThat(await(svc.submit(hold(tx, u, 50))).status()).isEqualTo(WalletStatus.OK);
        assertThat(await(svc.submit(new WalletRequest.Settle(tx, u, 0))).status()).isEqualTo(WalletStatus.OK);
        String topic = "balance:" + u;
        waitUntil(() -> publisher.topic(topic).size() == 32, 5_000);
        List<CapturingPublisher.BalanceEvent> events = publisher.topic(topic);
        long[] now = db.balance(u, VND);
        Set<Long> versions = new HashSet<>();
        long last = 0;
        for (CapturingPublisher.BalanceEvent e : events) {
            assertThat(e.currency()).isEqualTo(VND);
            assertThat(e.version()).isGreaterThan(last);
            last = e.version();
            versions.add(e.version());
        }
        assertThat(versions).hasSize(32);
        CapturingPublisher.BalanceEvent end = events.getLast();
        assertThat(new long[] {end.available(), end.held()}).containsExactly(now[0], now[1]);
        waitUntil(() -> {
            try {
                return db.count("SELECT count(*) FROM outbox WHERE published_at IS NULL") == 0;
            } catch (SQLException e) {
                throw new IllegalStateException(e);
            }
        }, 5_000);
    }

    @Test
    void secondCurrencyIsIndependent() throws Exception {
        long u = newPlayer(1_000);
        db.openPlayers(u, u, CHIP, 50);
        WalletRequest.Spin chip = new WalletRequest.Spin(null, IDS.next(), u, CHIP, GAME, POT, 20, 0, 0);
        assertResult(await(svc.submit(chip)), WalletStatus.OK, TxState.COMMITTED);
        assertThat(db.balance(u, CHIP)).containsExactly(30L, 0L);
        assertBalance(u, 1_000, 0);
        assertThat(svc.balances(u).get(5, TimeUnit.SECONDS)).extracting(b -> b.currency() + ":" + b.available())
                .containsExactly("1:1000", "2:30");
    }

    @Test
    void invalidRequestsAreRejectedWithoutTouchingTheLedger() throws Exception {
        long u = newPlayer(1_000);
        assertThat(await(svc.submit(hold(UUID.randomUUID(), u, 10))).status()).isEqualTo(WalletStatus.INVALID);
        assertThat(await(svc.submit(hold(IDS.next(), u, 0))).status()).isEqualTo(WalletStatus.INVALID);
        assertThat(await(svc.submit(spin(IDS.next(), u, 10, 0, 11))).status()).isEqualTo(WalletStatus.INVALID);
        WalletRequest.Spin noPot = new WalletRequest.Spin(null, IDS.next(), u, VND, GAME, 999_999, 10, 0, 1);
        assertThat(await(svc.submit(noPot)).status()).isEqualTo(WalletStatus.NO_ACCOUNT);
        WalletRequest.Spin noPlayer = spin(IDS.next(), 987_654_321L, 10, 0, 0);
        assertThat(await(svc.submit(noPlayer)).status()).isEqualTo(WalletStatus.NO_ACCOUNT);
        assertBalance(u, 1_000, 0);
    }

    // Node chết giữa tải: chủ mới rào lại, bên gọi gửi lại mọi lệnh chưa rõ kết quả; không mất, không lặp tiền.

    @Test
    void crashMidLoadThenNewOwnerTakesOver() throws Exception {
        int users = 200;
        long first = NEXT_USER.getAndAdd(users);
        db.openPlayers(first, first + users - 1, VND, 100_000);
        Model model = new Model(first, users);
        AtomicBoolean stop = new AtomicBoolean();
        PgWalletService a = svc;
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<List<WalletRequest.Spin>>> producers = new ArrayList<>();
            for (int t = 0; t < 16; t++) {
                int seed = t;
                producers.add(pool.submit(() -> {
                    Random rnd = new Random(seed);
                    List<WalletRequest.Spin> unknown = new ArrayList<>();
                    while (!stop.get()) {
                        long bet = 1 + rnd.nextInt(1_000);
                        WalletRequest.Spin s = new WalletRequest.Spin(IDS.next(), IDS.next(),
                                first + rnd.nextInt(users), VND, GAME, POT, bet, rnd.nextInt(3) == 0 ? bet * 2 : 0,
                                bet / 100);
                        WalletResult r = a.submit(s).get();
                        if (!model.record(s, r)) {
                            unknown.add(s);
                        }
                    }
                    return unknown;
                }));
            }
            Thread.sleep(700);
            a.crash();
            stop.set(true);
            List<WalletRequest.Spin> unknown = new ArrayList<>();
            for (Future<List<WalletRequest.Spin>> f : producers) {
                unknown.addAll(f.get(30, TimeUnit.SECONDS));
            }
            assertThat(model.committed.get()).isPositive();

            svc = service("node-b", 4).start();
            for (WalletRequest.Spin s : unknown) {
                WalletResult r = await(svc.submit(s));
                assertThat(model.record(s, r)).as("retry of %s gave %s", s, r).isTrue();
            }
        }
        waitUntil(() -> unappliedQuiet() == 0, 10_000);
        for (int i = 0; i < users; i++) {
            assertThat(db.balance(first + i, VND)[0]).as("user %d", first + i).isEqualTo(100_000 + model.delta[i]);
        }
    }

    /** Mô hình số dư phía bên gọi: chỉ cộng lượt đã chắc chắn commit. */
    private static final class Model {
        private final long first;
        final long[] delta;
        final AtomicLong committed = new AtomicLong();

        Model(long first, int users) {
            this.first = first;
            this.delta = new long[users];
        }

        /** @return true nếu kết quả đã rõ (commit hoặc chắc chắn không commit) */
        synchronized boolean record(WalletRequest.Spin s, WalletResult r) {
            switch (r.status()) {
                case OK, DUPLICATE -> {
                    if (r.state() == TxState.COMMITTED) {
                        delta[(int) (s.userId() - first)] += s.win() - s.bet();
                        committed.incrementAndGet();
                    }
                    return true;
                }
                case INSUFFICIENT_FUNDS -> {
                    return true;
                }
                case OUTCOME_UNKNOWN, NOT_OWNER -> {
                    return false;
                }
                default -> throw new AssertionError("unexpected " + r + " for " + s);
            }
        }
    }
}
