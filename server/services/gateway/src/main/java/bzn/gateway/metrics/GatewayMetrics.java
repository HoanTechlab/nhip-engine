package bzn.gateway.metrics;

import bzn.core.metrics.LatencyHistogram;
import java.util.concurrent.atomic.LongAdder;

/**
 * Số đo của gateway. Ba biểu đồ độ trễ chỉ tính phần việc của gateway, không tính thời gian phòng xử lý lệnh:
 * <ul>
 *   <li>{@code inbound}: từ lúc nhận khung tới lúc lệnh đã giao cho NATS;</li>
 *   <li>{@code outbound}: từ lúc nhận reply từ NATS tới lúc ghi xong ra socket;</li>
 *   <li>{@code total}: tổng hai phần trên cho cùng một lệnh.</li>
 * </ul>
 */
public final class GatewayMetrics {

    public final LatencyHistogram inbound = new LatencyHistogram();
    public final LatencyHistogram outbound = new LatencyHistogram();
    public final LatencyHistogram total = new LatencyHistogram();
    public final LongAdder commands = new LongAdder();
    public final LongAdder replies = new LongAdder();
    public final LongAdder rateLimited = new LongAdder();
    public final LongAdder rateAbuseClosed = new LongAdder();
    public final LongAdder connectionsRejected = new LongAdder();
    public final LongAdder sessionsRejected = new LongAdder();
    public final LongAdder authFailures = new LongAdder();
    public final LongAdder slowClientsClosed = new LongAdder();
    public final LongAdder idleClosed = new LongAdder();
    public final LongAdder requestTimeouts = new LongAdder();
    public final LongAdder resumesOk = new LongAdder();
    public final LongAdder resumesFailed = new LongAdder();

    public String summary() {
        return "commands=" + commands.sum() + " replies=" + replies.sum() + " rateLimited=" + rateLimited.sum()
                + " rateAbuseClosed=" + rateAbuseClosed.sum() + " connectionsRejected=" + connectionsRejected.sum()
                + " sessionsRejected=" + sessionsRejected.sum()
                + " authFailures=" + authFailures.sum() + " slowClosed=" + slowClientsClosed.sum()
                + " idleClosed=" + idleClosed.sum() + " timeouts=" + requestTimeouts.sum()
                + " resumeOk=" + resumesOk.sum() + " resumeFailed=" + resumesFailed.sum()
                + "\n  inbound  " + inbound.summary()
                + "\n  outbound " + outbound.summary()
                + "\n  total    " + total.summary();
    }

    /** Xoá các biểu đồ độ trễ (đo theo cửa sổ thời gian). */
    public void resetLatencies() {
        inbound.reset();
        outbound.reset();
        total.reset();
    }

    /** Dạng key=value để công cụ đo đọc lại. */
    public String report() {
        StringBuilder sb = new StringBuilder();
        for (var e : java.util.Map.of("inbound", inbound, "outbound", outbound, "total", total).entrySet()) {
            LatencyHistogram h = e.getValue();
            sb.append(e.getKey()).append("_n=").append(h.count()).append('\n')
                    .append(e.getKey()).append("_p50_us=").append(h.quantileNanos(500) / 1000).append('\n')
                    .append(e.getKey()).append("_p99_us=").append(h.quantileNanos(990) / 1000).append('\n')
                    .append(e.getKey()).append("_p999_us=").append(h.quantileNanos(999) / 1000).append('\n')
                    .append(e.getKey()).append("_max_us=").append(h.maxNanos() / 1000).append('\n');
        }
        return sb.toString();
    }
}
