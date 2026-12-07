package bzn.wallet.pg;

import java.util.concurrent.Executor;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.function.LongConsumer;
import java.util.function.LongSupplier;

/** Bộ phát tải vòng mở. Giữ lịch độc lập với kết quả lệnh và giới hạn số lượt đang xử lý. */
final class FixedRateLoad {

    @FunctionalInterface
    interface Action {
        void run(long sequence, long scheduledAt);
    }

    record Dispatches(long offered, long started, long capacityDrops, long scheduleMisses) {
    }

    private FixedRateLoad() {
    }

    static Dispatches dispatch(long start, int seconds, int rate, int maxInFlight, Executor workers,
                              LongSupplier clock, LongConsumer park, Action action) {
        long offered = (long) seconds * rate;
        long end = start + TimeUnit.SECONDS.toNanos(seconds);
        var slots = new Semaphore(maxInFlight);
        long started = 0;
        long capacityDrops = 0;
        for (long seq = 0; seq < offered; seq++) {
            long target = start + TimeUnit.SECONDS.toNanos(seq / rate)
                    + TimeUnit.SECONDS.toNanos(1) * (seq % rate) / rate;
            long now = clock.getAsLong();
            while (target - now > 0) {
                park.accept(target - now);
                if (Thread.currentThread().isInterrupted()) {
                    throw new IllegalStateException("bộ phát tải bị ngắt");
                }
                now = clock.getAsLong();
            }
            if (now - end >= 0) {
                break;
            }
            if (!slots.tryAcquire()) {
                capacityDrops++;
                continue;
            }
            long id = seq;
            workers.execute(() -> {
                try {
                    action.run(id, target);
                } finally {
                    slots.release();
                }
            });
            started++;
        }
        return new Dispatches(offered, started, capacityDrops, offered - started - capacityDrops);
    }
}
