package bzn.wallet.pg;

import java.util.Locale;
import java.util.concurrent.TimeUnit;

/** Không giữ mẫu riêng lẻ. Độ phân giải 1 µs đến 20 ms, sau đó làm tròn lên theo bậc. */
final class DrillWindows {
    static final int SECONDS = 300;
    private static final long WIDTH = TimeUnit.SECONDS.toNanos(SECONDS);

    static final class Latency {
        private final int[] bins = new int[20_001 + 64 * 128];
        private long count;
        private long max;

        synchronized void add(long micros) {
            long v = Math.max(1, micros);
            int bin = (int) v;
            if (v > 20_000) {
                int power = 63 - Long.numberOfLeadingZeros(v);
                bin = 20_001 + power * 128 + (int) (v >>> (power - 7)) - 128;
            }
            bins[bin] = Math.incrementExact(bins[bin]);
            count++;
            max = Math.max(max, v);
        }

        long percentile(int permille) {
            long remaining = (count * permille + 999) / 1000;
            if (remaining == 0) return 0;
            for (int k = 1; k < bins.length; k++) {
                if ((remaining -= bins[k]) <= 0) {
                    if (k <= 20_000) return k;
                    int band = k - 20_001;
                    int shift = band / 128 - 7;
                    long upper = ((129L + band % 128) << shift) - 1;
                    return Math.min(max, upper);
                }
            }
            throw new AssertionError("Thiếu mẫu");
        }

        String json() {
            return String.format(Locale.ROOT, "{\"p50\":%.3f,\"p99\":%.3f,\"p999\":%.3f,\"max\":%.3f}",
                    percentile(500) / 1000., percentile(990) / 1000., percentile(999) / 1000., max / 1000.);
        }
    }

    private static final class Window {
        final Latency business = new Latency();
        final Latency wallet = new Latency();
        final int[] counts = new int[DrillMix.values().length];
        int completed;
    }

    private final int seconds;
    private final Window[] windows;
    private final Latency dispatch = new Latency();
    private final Latency business = new Latency();
    private final Latency wallet = new Latency();
    private int within;

    DrillWindows(int seconds, int rate) {
        if (seconds <= 0 || seconds > 7200 || rate <= 0 || (long) seconds * rate > 100_000_000) {
            throw new IllegalArgumentException("Lịch cố định cần 1–7200 giây và tối đa 100 triệu lượt");
        }
        this.seconds = seconds;
        windows = new Window[(seconds + SECONDS - 1) / SECONDS];
        for (int i = 0; i < windows.length; i++) windows[i] = new Window();
    }

    void dispatch(long micros) { dispatch.add(micros); }

    void api(long targetOffset, long micros) {
        wallet.add(micros);
        windows[(int) (targetOffset / WIDTH)].wallet.add(micros);
    }

    // Độ trễ đi theo lịch phát, thông lượng đi theo thời điểm hoàn tất. Không bỏ mẫu xả muộn.
    synchronized void finish(long targetOffset, long endOffset, DrillMix kind) {
        long micros = (endOffset - targetOffset) / 1_000;
        business.add(micros);
        var scheduled = windows[(int) (targetOffset / WIDTH)];
        scheduled.business.add(micros);
        scheduled.counts[kind.ordinal()]++;
        if (endOffset < TimeUnit.SECONDS.toNanos(seconds)) {
            within++;
            windows[(int) (endOffset / WIDTH)].completed++;
        }
    }

    String walletJson() { return wallet.json(); }

    String json(int rate, int maxInFlight, FixedRateLoad.Dispatches sent, long walletInWindow, long overloaded) {
        var rows = new java.util.StringJoiner(",", "[", "]");
        for (int i = 0; i < windows.length; i++) {
            var w = windows[i];
            rows.add(String.format(Locale.ROOT,
                    "{\"offset\":%d,\"seconds\":%d,\"completed\":%d,\"samples\":%d,\"apiSamples\":%d,"
                            + "\"p99\":%.3f,\"apiP99\":%.3f,\"spinVin\":%d,\"spinXu\":%d,"
                            + "\"holdVin\":%d,\"holdXu\":%d}",
                    i * SECONDS, Math.min(SECONDS, seconds - i * SECONDS), w.completed,
                    w.business.count, w.wallet.count, w.business.percentile(990) / 1000.,
                    w.wallet.percentile(990) / 1000.,
                    w.counts[DrillMix.SPIN_VIN.ordinal()], w.counts[DrillMix.SPIN_XU.ordinal()],
                    w.counts[DrillMix.HOLD_VIN.ordinal()], w.counts[DrillMix.HOLD_XU.ordinal()]));
        }
        return String.format(Locale.ROOT,
                "{\"rate\":%d,\"maxInFlight\":%d,\"offered\":%d,\"started\":%d,\"capacityDrops\":%d,"
                        + "\"scheduleMisses\":%d,\"businessCompleted\":%d,\"businessInWindow\":%d,"
                        + "\"businessPerSec\":%.3f,\"walletInWindow\":%d,\"walletPerSec\":%.3f,"
                        + "\"businessLatencyMs\":%s,\"dispatchLatencyMs\":%s,\"overloaded\":%d,\"windows\":%s}",
                rate, maxInFlight, sent.offered(), sent.started(), sent.capacityDrops(), sent.scheduleMisses(),
                business.count, within, within / (double) seconds, walletInWindow, walletInWindow / (double) seconds,
                business.json(), dispatch.json(), overloaded, rows);
    }
}
