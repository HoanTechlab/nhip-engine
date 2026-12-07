package bzn.wallet.pg;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

class FixedRateLoadTest {

    @Test
    void keepsScheduledTimesWhenWorkersAreLateAndCountsOverflow() {
        var clock = new AtomicLong(30);
        List<Runnable> workers = new ArrayList<>();
        List<Long> sent = new ArrayList<>();
        var r = FixedRateLoad.dispatch(30, 1, 3, 1, workers::add, clock::get, clock::addAndGet,
                (seq, target) -> sent.add(target));
        assertThat(r).isEqualTo(new FixedRateLoad.Dispatches(3, 1, 2, 0));
        assertThat(clock.get()).isEqualTo(666_666_696);
        clock.addAndGet(200);
        workers.getFirst().run();
        assertThat(sent).containsExactly(30L);
    }

    @Test
    void countsRemainingScheduleWhenGeneratorOversleepsTheWindow() {
        var clock = new AtomicLong(30);
        var r = FixedRateLoad.dispatch(30, 1, 4, 1, Runnable::run, clock::get,
                nanos -> clock.addAndGet(nanos + 1_000_000_000), (seq, target) -> { });
        assertThat(r).isEqualTo(new FixedRateLoad.Dispatches(4, 1, 0, 3));
    }

    @Test
    void releasesAdmissionWhenAWorkerFinishes() {
        var clock = new AtomicLong(30);
        List<Long> times = new ArrayList<>();
        var r = FixedRateLoad.dispatch(30, 1, 3, 1, Runnable::run, clock::get, clock::addAndGet,
                (seq, target) -> times.add(target));
        assertThat(r).isEqualTo(new FixedRateLoad.Dispatches(3, 3, 0, 0));
        assertThat(times).containsExactly(30L, 333_333_363L, 666_666_696L);
    }
}
