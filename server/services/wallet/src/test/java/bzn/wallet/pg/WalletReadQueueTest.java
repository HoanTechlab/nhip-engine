package bzn.wallet.pg;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.SQLException;
import java.util.ArrayDeque;
import java.util.List;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;
import org.junit.jupiter.api.Test;

class WalletReadQueueTest {
    @Test
    void cancellationExpiryAndFailedQueryDoNotBlockTheNextBatch() {
        var now = new AtomicLong();
        var busy = new LongAdder();
        var tasks = new ArrayDeque<Runnable>();
        try (var reads = new WalletReadQueue<Integer, Integer>(tasks::add, now::get, 1, 5, 2, busy, batch -> {
            if (batch.contains(3)) throw new SQLException("Thử lỗi cả lô");
            return batch;
        })) {
            var expired = reads.submit(1);
            var cancelled = reads.submit(2);
            cancelled.cancel(false);
            now.set(750);
            var first = reads.submit(3);
            var second = reads.submit(4);
            var last = reads.submit(5);
            assertThat(reads.submit(6).exceptionNow()).isInstanceOf(RejectedExecutionException.class);
            assertThat(tasks).hasSize(1);
            tasks.remove().run();
            assertThat(expired.exceptionNow()).isInstanceOf(RejectedExecutionException.class);
            assertThat(cancelled).isCancelled();
            assertThat(first.exceptionNow()).isInstanceOf(SQLException.class);
            assertThat(second.exceptionNow()).isInstanceOf(SQLException.class);
            assertThat(last).isCompletedWithValue(5);
            assertThat(busy.sum()).isEqualTo(2);
        }
    }

    @Test
    void shutdownResolvesQueuedRequestsEvenBeforeWorkersStart() {
        var tasks = new ArrayDeque<Runnable>();
        var reads = new WalletReadQueue<Integer, Integer>(tasks::add, () -> 0, 1, 2, 1,
                new LongAdder(), List::copyOf);
        var first = reads.submit(1);
        var second = reads.submit(2);
        reads.close();
        tasks.remove().run();
        assertThat(first.exceptionNow()).isInstanceOf(IllegalStateException.class);
        assertThat(second).isCompletedExceptionally();
        assertThat(reads.submit(3)).isCompletedExceptionally();
    }
}
