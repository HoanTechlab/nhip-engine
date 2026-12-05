package bzn.wallet.tb;

import static bzn.wallet.tb.TbEnv.GAME;
import static bzn.wallet.tb.TbEnv.POT;
import static bzn.wallet.tb.TbEnv.VND;
import static org.assertj.core.api.Assertions.assertThat;

import bzn.core.id.Uuid7;
import bzn.core.id.Uuid7Generator;
import bzn.core.time.Clock;
import bzn.wallet.api.AccountIds;
import bzn.wallet.api.TxState;
import bzn.wallet.api.WalletRequest;
import bzn.wallet.api.WalletResult;
import bzn.wallet.api.WalletStatus;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Wallet Service trên TigerBeetle 0.17.9 (container một replica): T-S3-1..3 làm lại trên cùng API, thêm kiểm bất biến
 * của sổ sau mỗi test. T-S3-4 (bộ áp dụng tài khoản cộng dồn), T-S3-5 (phân vùng theo tháng), rào chủ, outbox không
 * có tương đương ở TigerBeetle (xem tài liệu S3b).
 */
class TbWalletServiceTest {

    private static final Uuid7Generator IDS = Uuid7Generator.system();
    private static final AtomicLong NEXT_USER = new AtomicLong(10_000);
    private static final UUID HOUSE = AccountIds.house(GAME, VND);
    private static TbEnv env;

    private TbWalletService svc;

    @BeforeAll
    static void startDb() throws InterruptedException {
        env = new TbEnv(2, "256MiB", false);
    }

    @AfterAll
    static void stopDb() {
        env.close();
    }

    @BeforeEach
    void startService() {
        svc = service();
    }

    @AfterEach
    void stopServiceAndCheckLedger() throws InterruptedException {
        svc.close();
        assertThat(env.violations()).isEmpty();
    }

    private static TbWalletService service() {
        return new TbWalletService(env.addresses(), TbWalletService.Config.defaults(), Clock.system());
    }

    private static long newPlayer(long initial) throws InterruptedException {
        long u = NEXT_USER.getAndIncrement();
        env.openPlayers(u, u, VND, initial);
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

    private static void assertResult(WalletResult r, WalletStatus status, TxState state) {
        assertThat(r.status()).as("status of %s", r).isEqualTo(status);
        assertThat(r.state()).as("state of %s", r).isEqualTo(state);
    }

    private static void assertBalance(long user, long available, long held) throws InterruptedException {
        assertThat(env.balance(user, VND)).containsExactly(available, held);
    }

    private static void waitUntil(BooleanSupplier cond, long timeoutMs) throws InterruptedException {
        long deadline = Clock.system().millis() + timeoutMs;
        while (!cond.getAsBoolean()) {
            assertThat(Clock.system().millis()).as("timed out").isLessThan(deadline);
            Thread.sleep(20);
        }
    }

    // T-S3-1: hold đã commit nhưng mất phản hồi (bỏ kết quả); phòng loại cược chưa xác nhận bằng cancel(mã gốc); gửi
    // lại hold đua với cancel. Mọi thứ tự: tiền người chơi không đổi, không còn khoản giữ.

    @Test
    void lostHoldReplyThenCancelThenRetry() throws Exception {
        long u = newPlayer(1_000);
        UUID tx = IDS.next();
        await(svc.submit(hold(tx, u, 300))); // kết quả bị mất: bên gọi không biết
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
    void tombstoneBlocksEveryRequestKindOnThatId() throws Exception {
        long u = newPlayer(1_000);
        UUID tx = IDS.next();
        assertResult(await(svc.submit(new WalletRequest.Cancel(tx, u))), WalletStatus.OK, TxState.CANCELLED);
        // Hold có số tiền khác, một lượt quay và một khoản cộng dùng lại cùng mã: đều bị bia mộ chặn.
        assertResult(await(svc.submit(hold(tx, u, 999))), WalletStatus.DUPLICATE, TxState.CANCELLED);
        assertResult(await(svc.submit(spin(tx, u, 100, 500, 1))), WalletStatus.DUPLICATE, TxState.CANCELLED);
        assertResult(await(svc.submit(new WalletRequest.Credit(tx, u, VND, HOUSE, 50))), WalletStatus.DUPLICATE,
                TxState.CANCELLED);
        assertResult(await(svc.submit(new WalletRequest.Settle(tx, u, 10))), WalletStatus.NOT_PENDING,
                TxState.CANCELLED);
        assertBalance(u, 1_000, 0);
    }

    @Test
    void retryConfirmsHoldThenCancelVoids() throws Exception {
        long u = newPlayer(1_000);
        UUID tx = IDS.next();
        await(svc.submit(hold(tx, u, 300))); // kết quả bị mất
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
                    assertThat(c.state()).isIn(TxState.VOIDED, TxState.CANCELLED);
                    if (lose) {
                        assertThat(c.state()).isEqualTo(TxState.VOIDED);
                    }
                    // Trạng thái cuối do một lần cancel nữa xác nhận (không làm gì): VOIDED hoặc CANCELLED.
                    WalletResult again = svc.submit(new WalletRequest.Cancel(tx, u)).get();
                    assertThat(again.status()).isEqualTo(WalletStatus.DUPLICATE);
                    assertThat(again.state()).isEqualTo(c.state());
                    return env.balance(u, VND);
                }));
            }
            for (Future<long[]> r : runs) {
                assertThat(r.get(60, TimeUnit.SECONDS)).containsExactly(1_000L, 0L);
            }
        }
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

    // T-S3-3: chốt và hết hạn đua nhau; ai tới trước thắng. TigerBeetle đo hạn bằng giây (tối thiểu 1 giây), nên các
    // phép thử chờ cỡ giây. Hết hạn thì phòng trả phần thắng ròng bằng chuyển khoản một pha mã "expiry-comp".

    @Test
    void settleBeforeExpiryWins() throws Exception {
        long u = newPlayer(1_000);
        UUID tx = IDS.next();
        WalletRequest.Hold h = new WalletRequest.Hold(tx, u, VND, GAME, 100, Clock.system().millis() + 1_000);
        assertResult(await(svc.submit(h)), WalletStatus.OK, TxState.PENDING);
        assertResult(await(svc.submit(new WalletRequest.Settle(tx, u, 250))), WalletStatus.OK, TxState.POSTED);
        Thread.sleep(2_500); // quá hạn: khoản đã chốt không bị hết hạn
        assertBalance(u, 1_150, 0);
        assertResult(await(svc.submit(new WalletRequest.Settle(tx, u, 250))), WalletStatus.DUPLICATE, TxState.POSTED);
        assertThat(await(svc.submit(new WalletRequest.Settle(tx, u, 999))).status()).isEqualTo(WalletStatus.MISMATCH);
        assertResult(await(svc.submit(hold(tx, u, 100))), WalletStatus.DUPLICATE, TxState.POSTED);
        assertBalance(u, 1_150, 0);
    }

    @Test
    void expiryBeforeSettleThenRoomPaysNetWin() throws Exception {
        long u = newPlayer(1_000);
        UUID tx = IDS.next();
        WalletRequest.Hold h = new WalletRequest.Hold(tx, u, VND, GAME, 100, Clock.system().millis() + 500);
        assertResult(await(svc.submit(h)), WalletStatus.OK, TxState.PENDING);
        assertBalance(u, 900, 100);
        waitUntil(() -> {
            try {
                return env.balance(u, VND)[1] == 0;
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
        }, 10_000);
        assertBalance(u, 1_000, 0);
        WalletResult late = await(svc.submit(new WalletRequest.Settle(tx, u, 250)));
        assertResult(late, WalletStatus.NOT_PENDING, TxState.EXPIRED);
        assertResult(await(svc.submit(hold(tx, u, 100))), WalletStatus.DUPLICATE, TxState.EXPIRED);
        assertResult(await(svc.submit(new WalletRequest.Cancel(tx, u))), WalletStatus.DUPLICATE, TxState.EXPIRED);

        WalletRequest.Credit comp = new WalletRequest.Credit(Uuid7.derive(tx, "expiry-comp"), u, VND, HOUSE, 150);
        assertResult(await(svc.submit(comp)), WalletStatus.OK, TxState.COMMITTED);
        assertResult(await(svc.submit(comp)), WalletStatus.DUPLICATE, TxState.COMMITTED);
        assertBalance(u, 1_150, 0); // như khi chốt đúng hạn
    }

    @Test
    void settleAndExpiryRace() throws Exception {
        int n = 200;
        long first = NEXT_USER.getAndAdd(n);
        env.openPlayers(first, first + n - 1, VND, 1_000);
        Random rnd = new Random(33);
        int[] settleAfter = new int[n];
        long[] payout = new long[n];
        for (int i = 0; i < n; i++) {
            settleAfter[i] = rnd.nextInt(2_000);
            payout[i] = rnd.nextBoolean() ? 0 : 100 + rnd.nextInt(300);
        }
        int[] expired = new int[1];
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<Boolean>> runs = new ArrayList<>();
            for (int i = 0; i < n; i++) {
                int k = i;
                runs.add(pool.submit(() -> {
                    long u = first + k;
                    UUID tx = IDS.next();
                    // Hạn 1 giây (tối thiểu của TigerBeetle); chốt sau 0-2 giây: hai nhánh đều xảy ra.
                    WalletRequest.Hold h = new WalletRequest.Hold(tx, u, VND, GAME, 100, Clock.system().millis() + 900);
                    long t0 = System.nanoTime();
                    assertThat(svc.submit(h).get().status()).isEqualTo(WalletStatus.OK);
                    long wait = settleAfter[k] - (System.nanoTime() - t0) / 1_000_000;
                    if (wait > 0) {
                        Thread.sleep(wait);
                    }
                    WalletResult s = svc.submit(new WalletRequest.Settle(tx, u, payout[k])).get();
                    if (s.status() == WalletStatus.OK) {
                        assertThat(env.balance(u, VND)).containsExactly(900 + payout[k], 0L);
                        return false;
                    }
                    assertResult(s, WalletStatus.NOT_PENDING, TxState.EXPIRED);
                    long net = payout[k] - 100;
                    if (net > 0) {
                        WalletRequest.Credit comp = new WalletRequest.Credit(Uuid7.derive(tx, "expiry-comp"), u, VND,
                                HOUSE, net);
                        assertThat(svc.submit(comp).get().status()).isEqualTo(WalletStatus.OK);
                    }
                    assertThat(env.balance(u, VND)).containsExactly(1_000 + Math.max(0, net), 0L);
                    return true;
                }));
            }
            for (Future<Boolean> r : runs) {
                if (r.get(60, TimeUnit.SECONDS)) {
                    expired[0]++;
                }
            }
        }
        // Cả hai nhánh phải xảy ra thì phép thử mới có nghĩa.
        assertThat(expired[0]).isBetween(1, n - 1);
    }

    // Dịch vụ khác (bộ nhớ đệm khoản giữ trống, ví dụ sau khi khởi động lại) vẫn chốt/huỷ đúng nhờ tra cứu cụm.

    @Test
    void settleAndCancelFromAServiceThatDidNotCreateTheHold() throws Exception {
        long u = newPlayer(1_000);
        UUID toSettle = IDS.next();
        UUID toCancel = IDS.next();
        assertResult(await(svc.submit(hold(toSettle, u, 100))), WalletStatus.OK, TxState.PENDING);
        assertResult(await(svc.submit(hold(toCancel, u, 200))), WalletStatus.OK, TxState.PENDING);
        TbWalletService other = service();
        try {
            assertResult(await(other.submit(new WalletRequest.Settle(toSettle, u, 300))), WalletStatus.OK,
                    TxState.POSTED);
            assertResult(await(other.submit(new WalletRequest.Cancel(toCancel, u))), WalletStatus.OK, TxState.VOIDED);
            assertBalance(u, 1_200, 0);
            // Dịch vụ đầu còn nhớ hai khoản giữ đã bị xử lý bởi dịch vụ kia: đường nhanh thất bại, rơi về tra cứu.
            assertResult(await(svc.submit(new WalletRequest.Settle(toSettle, u, 300))), WalletStatus.DUPLICATE,
                    TxState.POSTED);
            assertResult(await(svc.submit(new WalletRequest.Cancel(toCancel, u))), WalletStatus.DUPLICATE,
                    TxState.VOIDED);
            assertResult(await(svc.submit(new WalletRequest.Cancel(toSettle, u))), WalletStatus.ALREADY_POSTED,
                    TxState.POSTED);
            assertResult(await(svc.submit(new WalletRequest.Settle(toCancel, u, 0))), WalletStatus.NOT_PENDING,
                    TxState.VOIDED);
            assertBalance(u, 1_200, 0);
        } finally {
            other.close();
        }
    }

    // Lượt quay, khoản cộng, chống trùng.

    @Test
    void spinAppliesBetWinAndPotAtomically() throws Exception {
        long u = newPlayer(1_000);
        long potBefore = env.raw(AccountIds.jackpot(POT, VND)).available();
        UUID tx = IDS.next();
        assertResult(await(svc.submit(spin(tx, u, 100, 250, 1))), WalletStatus.OK, TxState.COMMITTED);
        assertBalance(u, 1_150, 0);
        assertResult(await(svc.submit(spin(tx, u, 100, 250, 1))), WalletStatus.DUPLICATE, TxState.COMMITTED);
        assertBalance(u, 1_150, 0);
        assertThat(await(svc.submit(spin(tx, u, 100, 900, 1))).status()).isEqualTo(WalletStatus.MISMATCH);
        assertBalance(u, 1_150, 0);
        assertThat(env.raw(AccountIds.jackpot(POT, VND)).available()).isEqualTo(potBefore + 1);
    }

    @Test
    void spinWithoutFundsIsRejectedAndRetryIsTheSame() throws Exception {
        long u = newPlayer(50);
        UUID tx = IDS.next();
        assertResult(await(svc.submit(spin(tx, u, 100, 0, 1))), WalletStatus.INSUFFICIENT_FUNDS, TxState.REJECTED);
        assertResult(await(svc.submit(spin(tx, u, 100, 0, 1))), WalletStatus.DUPLICATE, TxState.REJECTED);
        assertBalance(u, 50, 0);
    }

    @Test
    void actionIdDedupe() throws Exception {
        long u = newPlayer(1_000);
        UUID action = IDS.next();
        UUID tx = IDS.next();
        WalletRequest.Spin first = new WalletRequest.Spin(action, tx, u, VND, GAME, POT, 100, 0, 1);
        assertResult(await(svc.submit(first)), WalletStatus.OK, TxState.COMMITTED);
        assertResult(await(svc.submit(first)), WalletStatus.DUPLICATE, TxState.COMMITTED);
        // Cùng actionId nhưng mã chuyển khoản khác hoặc nội dung khác: không được chạy lần hai.
        assertThat(await(svc.submit(new WalletRequest.Spin(action, IDS.next(), u, VND, GAME, POT, 100, 0, 1)))
                .status()).isEqualTo(WalletStatus.MISMATCH);
        assertThat(await(svc.submit(new WalletRequest.Spin(action, tx, u, VND, GAME, POT, 200, 0, 1)))
                .status()).isEqualTo(WalletStatus.MISMATCH);
        assertBalance(u, 900, 0);
        // Cùng mã chuyển khoản với actionId khác: chuyển khoản đã có nên không chạy lần hai.
        assertResult(await(svc.submit(new WalletRequest.Spin(IDS.next(), tx, u, VND, GAME, POT, 100, 0, 1))),
                WalletStatus.DUPLICATE, TxState.COMMITTED);
        assertBalance(u, 900, 0);
    }

    @Test
    void failedChainRollsBackEveryTransfer() throws Exception {
        long u = newPlayer(1_000);
        // Hũ không tồn tại: chuỗi cược + thưởng + hũ lỗi ở sự kiện cuối, cược và thưởng phải bị huỷ theo.
        WalletRequest.Spin s = new WalletRequest.Spin(IDS.next(), IDS.next(), u, VND, GAME, 777, 100, 300, 1);
        assertThat(await(svc.submit(s)).status()).isEqualTo(WalletStatus.NO_ACCOUNT);
        assertBalance(u, 1_000, 0);
    }

    @Test
    void creditIsIdempotentAndDetectsMismatch() throws Exception {
        long u = newPlayer(1_000);
        UUID tx = IDS.next();
        WalletRequest.Credit c = new WalletRequest.Credit(tx, u, VND, HOUSE, 70);
        assertResult(await(svc.submit(c)), WalletStatus.OK, TxState.COMMITTED);
        assertResult(await(svc.submit(c)), WalletStatus.DUPLICATE, TxState.COMMITTED);
        assertThat(await(svc.submit(new WalletRequest.Credit(tx, u, VND, HOUSE, 71))).status())
                .isEqualTo(WalletStatus.MISMATCH);
        assertBalance(u, 1_070, 0);
    }

    @Test
    void secondCurrencyIsIndependent() throws Exception {
        long u = NEXT_USER.getAndIncrement();
        env.openPlayers(u, u, VND, 1_000);
        env.openPlayers(u, u, TbEnv.CHIP, 500);
        UUID tx = IDS.next();
        assertResult(await(svc.submit(new WalletRequest.Hold(tx, u, TbEnv.CHIP, GAME, 200,
                Clock.system().millis() + 60_000))), WalletStatus.OK, TxState.PENDING);
        assertThat(env.balance(u, TbEnv.CHIP)).containsExactly(300L, 200L);
        assertBalance(u, 1_000, 0);
        assertThat(await(svc.submit(new WalletRequest.Cancel(tx, u))).state()).isEqualTo(TxState.VOIDED);
        assertThat(svc.balances(u).get()).extracting(b -> b.currency() + ":" + b.available() + ":" + b.held())
                .containsExactly("1:1000:0", "2:500:0");
    }

    @Test
    void invalidRequestsAreRejectedWithoutTouchingTheLedger() throws Exception {
        long u = newPlayer(1_000);
        assertThat(await(svc.submit(hold(UUID.randomUUID(), u, 100))).status()).isEqualTo(WalletStatus.INVALID);
        assertThat(await(svc.submit(hold(IDS.next(), u, 0))).status()).isEqualTo(WalletStatus.INVALID);
        assertThat(await(svc.submit(spin(IDS.next(), u, 100, 0, 200))).status()).isEqualTo(WalletStatus.INVALID);
        assertThat(await(svc.submit(hold(IDS.next(), 9_999_999, 100))).status()).isEqualTo(WalletStatus.NO_ACCOUNT);
        assertThat(await(svc.submit(new WalletRequest.Settle(IDS.next(), u, 10))).status())
                .isEqualTo(WalletStatus.NOT_FOUND);
        assertBalance(u, 1_000, 0);
    }

    // Chuỗi nhiều luồng: tổng đóng góp hũ khớp, không mất không thừa.

    @Test
    void concurrentSpinsKeepThePotExact() throws Exception {
        int users = 64;
        long first = NEXT_USER.getAndAdd(users);
        env.openPlayers(first, first + users - 1, VND, 1_000_000);
        long potBefore = env.raw(AccountIds.jackpot(POT, VND)).available();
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
                        assertThat(pending.get(i).get().status()).isEqualTo(WalletStatus.OK);
                        contributed.addAndGet(contribs.get(i));
                    }
                    return null;
                }));
            }
            for (Future<?> r : runs) {
                r.get(60, TimeUnit.SECONDS);
            }
        }
        assertThat(env.raw(AccountIds.jackpot(POT, VND)).available()).isEqualTo(potBefore + contributed.get());
    }

    // Tiến trình client chết giữa tải: các lệnh đang bay không rõ kết quả, dịch vụ mới gửi lại cùng mã; mỗi lượt quay
    // chỉ có hiệu lực đúng một lần.

    @Test
    void clientCrashThenRetryWithSameIdsAppliesEachOnce() throws Exception {
        int users = 50;
        long first = NEXT_USER.getAndAdd(users);
        env.openPlayers(first, first + users - 1, VND, 10_000_000);
        int total = 6_000;
        long[] expected = new long[users];
        List<WalletRequest.Spin> spins = new ArrayList<>();
        Random rnd = new Random(5);
        for (int i = 0; i < total; i++) {
            long bet = 100 + rnd.nextInt(900);
            spins.add(new WalletRequest.Spin(IDS.next(), IDS.next(), first + rnd.nextInt(users), VND, GAME, POT, bet,
                    rnd.nextInt(4) == 0 ? bet * 2 : 0, bet / 100));
        }
        List<CompletableFuture<WalletResult>> sent = new ArrayList<>();
        for (WalletRequest.Spin s : spins) {
            sent.add(svc.submit(s));
        }
        Thread.sleep(15);
        svc.crash(); // giữa chừng: một phần đã commit, một phần chưa, một phần commit nhưng không có kết quả
        TbWalletService successor = service();
        try {
            int unknown = 0;
            WalletResult[] results = new WalletResult[total];
            List<CompletableFuture<WalletResult>> retried = new ArrayList<>();
            for (int i = 0; i < total; i++) {
                results[i] = sent.get(i).get(30, TimeUnit.SECONDS);
                if (results[i].status() == WalletStatus.OUTCOME_UNKNOWN) {
                    unknown++;
                    retried.add(successor.submit(spins.get(i))); // cùng mã chuyển khoản và actionId
                } else {
                    retried.add(null);
                }
            }
            for (int i = 0; i < total; i++) {
                WalletResult r = retried.get(i) == null ? results[i] : retried.get(i).get(60, TimeUnit.SECONDS);
                assertThat(r.status()).isIn(WalletStatus.OK, WalletStatus.DUPLICATE);
                WalletRequest.Spin s = spins.get(i);
                expected[(int) (s.userId() - first)] += s.win() - s.bet();
            }
            assertThat(unknown).as("some requests were in flight at the crash").isPositive();
            for (int u = 0; u < users; u++) {
                assertThat(env.balance(first + u, VND)[0]).isEqualTo(10_000_000 + expected[u]);
            }
        } finally {
            successor.close();
        }
    }
}
