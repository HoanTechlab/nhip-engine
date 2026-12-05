package bzn.gateway.session;

/**
 * Token bucket đơn giản. Đếm bằng "mili-token" số nguyên để không dùng số thực. Có khoá nhẹ vì một session có thể
 * đổi kết nối (resume) giữa hai event loop.
 */
public final class RateLimiter {

    private final long capacityMilli;
    private final long perSecond;
    private long tokensMilli;
    private long lastNanos;

    public RateLimiter(int burst, int perSecond, long nowNanos) {
        this.capacityMilli = burst * 1000L;
        this.perSecond = perSecond;
        this.tokensMilli = capacityMilli;
        this.lastNanos = nowNanos;
    }

    /** Lấy một token; trả 0 nếu được, ngược lại số mili giây nên chờ (≥ 1). */
    public synchronized int tryAcquire(long nowNanos) {
        long elapsed = Math.clamp(nowNanos - lastNanos, 0L, 1_000_000_000_000L);
        lastNanos = nowNanos;
        // elapsed(ns) * perSecond / 1e6 = số mili-token được nạp thêm.
        tokensMilli = Math.min(capacityMilli, tokensMilli + elapsed * perSecond / 1_000_000L);
        if (tokensMilli >= 1000) {
            tokensMilli -= 1000;
            return 0;
        }
        return (int) Math.max(1, (1000 - tokensMilli + perSecond - 1) / perSecond);
    }
}
