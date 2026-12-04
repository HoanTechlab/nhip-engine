package bzn.runtime;

import bzn.cluster.room.BetIntent;
import bzn.cluster.room.ExcludeDecision;
import bzn.cluster.room.HoldOutcome;
import bzn.cluster.room.Journaled;
import bzn.testkit.wallet.FakeWalletBook;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** Một ví (sổ chung, "ô khác") với nhiều cổng gọi; mỗi cổng có thể chặn hoặc làm hỏng lệnh hold để dựng thứ tự. */
final class TestWallet {

    static final long INITIAL = 1_000;

    final FakeWalletBook book = new FakeWalletBook(INITIAL);

    Port port(String name) {
        return new Port(name);
    }

    synchronized FakeWalletBook.HoldResult hold(UUID t, long user, long amount) {
        return book.hold(t, user, amount);
    }

    synchronized void cancel(UUID t) {
        book.cancel(t);
    }

    synchronized long holdEffects() {
        return book.holdEffects();
    }

    synchronized long lateHoldsBlocked() {
        return book.lateHoldsBlocked();
    }

    synchronized long balance(long user) {
        return book.balance(user);
    }

    synchronized int transferCount() {
        return book.transfers().size();
    }

    synchronized FakeWalletBook.State state(UUID t) {
        return book.transfer(t).orElseThrow().state();
    }

    final class Port implements WalletPort {
        final String name;
        final AtomicInteger holdCalls = new AtomicInteger();
        final AtomicInteger cancelCalls = new AtomicInteger();
        volatile CountDownLatch gate;
        final CountDownLatch arrivedAtGate = new CountDownLatch(1);
        volatile boolean failHolds;

        Port(String name) {
            this.name = name;
        }

        /** Chặn các lệnh hold tiếp theo của cổng này cho tới {@link #openGate()}. */
        void closeGate() {
            gate = new CountDownLatch(1);
        }

        void openGate() {
            CountDownLatch g = gate;
            gate = null;
            if (g != null) {
                g.countDown();
            }
        }

        @Override
        public HoldOutcome hold(Journaled<BetIntent> intent) {
            holdCalls.incrementAndGet();
            if (failHolds) {
                throw new IllegalStateException("network error before the wallet");
            }
            CountDownLatch g = gate;
            if (g != null) {
                arrivedAtGate.countDown();
                try {
                    if (!g.await(30, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("gate never opened");
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(e);
                }
            }
            BetIntent i = intent.value();
            return TestWallet.this.hold(i.transferId(), i.userId(), i.amount()) == FakeWalletBook.HoldResult.HELD
                    ? HoldOutcome.HELD : HoldOutcome.REJECTED;
        }

        @Override
        public boolean cancel(Journaled<ExcludeDecision> decision) {
            cancelCalls.incrementAndGet();
            TestWallet.this.cancel(decision.value().transferId());
            return true;
        }
    }
}
