package bzn.gateway.metrics;

import java.util.concurrent.atomic.AtomicLongArray;

/**
 * Biểu đồ phân bố độ trễ không khoá, thang log-tuyến tính: 32 ngăn mỗi bậc hai (sai số tương đối khoảng 3%).
 * Giá trị đo bằng nano giây. Ghi từ nhiều luồng; đọc phân vị là ảnh chụp gần đúng.
 */
public final class LatencyHistogram {

    private static final int SUB_BITS = 5;
    private static final int SUBS = 1 << SUB_BITS;
    private static final int BUCKETS = (64 - SUB_BITS + 1) * SUBS;

    private final AtomicLongArray counts = new AtomicLongArray(BUCKETS);

    public void record(long nanos) {
        counts.incrementAndGet(index(Math.max(0, nanos)));
    }

    static int index(long v) {
        if (v < SUBS) {
            return (int) v;
        }
        int exp = 63 - Long.numberOfLeadingZeros(v);
        int shift = exp - SUB_BITS;
        return (shift + 1) * SUBS + (int) ((v >>> shift) & (SUBS - 1));
    }

    /** Cận trên của ngăn. */
    static long upperBound(int idx) {
        if (idx < SUBS) {
            return idx;
        }
        int shift = idx / SUBS - 1;
        long mant = (idx % SUBS) | SUBS;
        return ((mant + 1) << shift) - 1;
    }

    public void reset() {
        for (int i = 0; i < BUCKETS; i++) {
            counts.set(i, 0);
        }
    }

    public long count() {
        long n = 0;
        for (int i = 0; i < BUCKETS; i++) {
            n += counts.get(i);
        }
        return n;
    }

    /** Phân vị q trong (0, 1], đơn vị nano giây; 0 nếu chưa có mẫu. */
    public long quantileNanos(long permille) {
        long total = count();
        if (total == 0) {
            return 0;
        }
        long target = Math.max(1, (total * permille + 999) / 1000);
        long seen = 0;
        for (int i = 0; i < BUCKETS; i++) {
            seen += counts.get(i);
            if (seen >= target) {
                return upperBound(i);
            }
        }
        return upperBound(BUCKETS - 1);
    }

    public long maxNanos() {
        for (int i = BUCKETS - 1; i >= 0; i--) {
            if (counts.get(i) > 0) {
                return upperBound(i);
            }
        }
        return 0;
    }

    public String summary() {
        return "n=" + count() + " p50=" + quantileNanos(500) / 1000 + "us p99=" + quantileNanos(990) / 1000
                + "us p999=" + quantileNanos(999) / 1000 + "us max=" + maxNanos() / 1000 + "us";
    }
}
