package bzn.cell;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class LobbyJobsTest {
    @Test
    void capsBothTheHotChannelAndAllRequestsAndGivesTheNextRoomATurn() throws Exception {
        var running = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        List<Integer> seen = new CopyOnWriteArrayList<>();
        try (var jobs = new LobbyJobs("test", 1, 3, 2)) {
            assertThat(jobs.submit(0, () -> {
                running.countDown();
                try {
                    if (release.await(3, TimeUnit.SECONDS)) seen.add(1);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            })).isTrue();
            try {
                assertThat(running.await(2, TimeUnit.SECONDS)).isTrue();
                assertThat(jobs.submit(0, () -> seen.add(2))).isTrue();
                assertThat(jobs.submit(0, () -> seen.add(3))).isFalse();
                assertThat(jobs.submit(7, () -> seen.add(4))).isTrue();
                assertThat(jobs.submit(8, () -> seen.add(5))).isFalse();
                jobs.stopAccepting();
                assertThat(jobs.submit(9, () -> seen.add(6))).isFalse();
            } finally {
                release.countDown();
            }
        }
        assertThat(seen).containsExactly(1, 4, 2);
    }
}
