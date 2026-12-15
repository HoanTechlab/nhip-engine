package bzn.cell;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class TableJobsTest {
    @Test
    void blockedRoomDoesNotDelayPeersOrAdmitDuplicates() throws InterruptedException {
        var slow = new CountDownLatch(1);
        var fast = new CountDownLatch(1);
        var both = new CountDownLatch(2);
        var jobs = new TableJobs(2);
        try (jobs) {
            assertThat(jobs.start(1, () -> waitForScan(slow, both))).isTrue();
            assertThat(slow.await(2, TimeUnit.SECONDS)).isTrue();
            assertThat(jobs.start(1, fast::countDown)).isFalse();
            assertThat(jobs.start(2, () -> waitForScan(fast, both))).isTrue();
            assertThat(fast.await(2, TimeUnit.SECONDS)).isTrue();
            assertThat(jobs.full()).isTrue();
            assertThat(jobs.start(3, fast::countDown)).isFalse();
            assertThat(jobs.busy(1)).isTrue();
        }
        assertThat(both.getCount()).isZero();
        assertThat(jobs.busy(1)).isFalse();
        assertThat(jobs.start(3, () -> {})).isFalse();
    }

    @Test
    void spareSlotServesManyTablesWhileOneWaitsForWallet() throws InterruptedException {
        var slow = new CountDownLatch(1);
        var finished = new CountDownLatch(1);
        var completed = new CountDownLatch(256);
        try (var jobs = new TableJobs(2)) {
            assertThat(jobs.start(1, () -> waitForScan(slow, finished))).isTrue();
            assertThat(slow.await(2, TimeUnit.SECONDS)).isTrue();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            for (int i = 0; i < 256; i++) {
                while (!jobs.start(2 + i, completed::countDown)) {
                    if (System.nanoTime() > deadline) throw new AssertionError("Bàn khác bị kẹt");
                    java.util.concurrent.locks.LockSupport.parkNanos(100_000);
                }
            }
            assertThat(completed.await(2, TimeUnit.SECONDS)).isTrue();
            assertThat(finished.getCount()).isOne();
        }
    }

    private static void waitForScan(CountDownLatch started, CountDownLatch finished) {
        started.countDown();
        try {
            new CountDownLatch(1).await();
        } catch (InterruptedException stop) {
            Thread.currentThread().interrupt();
        } finally {
            finished.countDown();
        }
    }
}
