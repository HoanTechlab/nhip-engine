package bzn.testkit.dst;

import bzn.core.time.Clock;
import java.util.Comparator;
import java.util.PriorityQueue;
import java.util.random.RandomGenerator;
import java.util.random.RandomGeneratorFactory;

/**
 * Bộ lập lịch tất định cho DST (mô phỏng tất định): một luồng, thời gian ảo, mọi ngẫu nhiên lấy từ một seed.
 * Cùng seed và cùng cấu hình thì cùng chuỗi sự kiện, nên mọi lỗi tái hiện được.
 * Mã chạy trong mô phỏng không được dùng luồng thật, đồng hồ thật, hay thứ tự lặp của HashMap.
 */
public final class Simulation {

    private record Event(long at, long order, String label, Runnable action) {
    }

    private final long seed;
    private final RandomGenerator random;
    private final PriorityQueue<Event> queue =
            new PriorityQueue<>(Comparator.comparingLong(Event::at).thenComparingLong(Event::order));
    private final Trace trace = new Trace();
    private long now;
    private long order;
    private long steps;

    public Simulation(long seed, long startMillis) {
        this.seed = seed;
        this.random = RandomGeneratorFactory.of("L64X128MixRandom").create(seed);
        this.now = startMillis;
    }

    public long seed() {
        return seed;
    }

    /** Thời gian ảo hiện tại (mili giây). */
    public long now() {
        return now;
    }

    public RandomGenerator random() {
        return random;
    }

    /** Đồng hồ của một node, có thể lệch so với thời gian ảo. */
    public SimClock clock(long skewMillis) {
        return new SimClock(this, skewMillis);
    }

    public Clock clock() {
        return this::now;
    }

    public long steps() {
        return steps;
    }

    public Trace trace() {
        return trace;
    }

    public boolean idle() {
        return queue.isEmpty();
    }

    public void schedule(long delayMillis, String label, Runnable action) {
        if (delayMillis < 0) {
            throw new IllegalArgumentException("negative delay " + delayMillis);
        }
        queue.add(new Event(now + delayMillis, order++, label, action));
    }

    /** Chạy một sự kiện. Trả false nếu hàng đợi rỗng. */
    public boolean step() {
        Event e = queue.poll();
        if (e == null) {
            return false;
        }
        now = e.at();
        steps++;
        trace.record(now, e.label());
        e.action().run();
        return true;
    }

    /** Chạy mọi sự kiện tới thời điểm {@code endMillis}; gọi {@code afterEachStep} sau từng sự kiện. */
    public void runUntil(long endMillis, Runnable afterEachStep) {
        while (!queue.isEmpty() && queue.peek().at() <= endMillis) {
            step();
            afterEachStep.run();
        }
        now = Math.max(now, endMillis);
    }

    /** Chạy mọi sự kiện trong {@code durationMillis} tới; gọi {@code afterEachStep} sau từng sự kiện. */
    public void runFor(long durationMillis, Runnable afterEachStep) {
        runUntil(now + durationMillis, afterEachStep);
    }

    /** Số ngẫu nhiên đều trong [min, max]. */
    public long between(long min, long max) {
        return min == max ? min : min + random.nextLong(max - min + 1);
    }

    public boolean chance(double probability) {
        return probability > 0 && random.nextDouble() < probability;
    }
}
