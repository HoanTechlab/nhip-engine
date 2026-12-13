package bzn.wallet.pg;

import bzn.core.metrics.LatencyHistogram;
import java.util.EnumMap;
import java.util.StringJoiner;

/** Đồng hồ đơn điệu cục bộ. Mỗi lệnh thành công có một mẫu mỗi bước, kể cả khi cùng lô. */
public final class WalletStages {
    public enum Stage { SCHEDULE, ADMIT, QUEUE, PREPARE, LOCK, APPLY, COMMIT, REPLY, TOTAL, PUBLISH }

    private final EnumMap<Stage, LatencyHistogram> histograms = new EnumMap<>(Stage.class);

    WalletStages() {
        for (Stage stage : Stage.values()) {
            histograms.put(stage, new LatencyHistogram());
        }
    }

    void record(Stage stage, long nanos) {
        histograms.get(stage).record(nanos);
    }

    public long count(Stage stage) {
        return histograms.get(stage).count();
    }

    public long nanos(Stage stage, long permille) {
        return histograms.get(stage).quantileNanos(permille);
    }

    @Override
    public String toString() {
        var out = new StringJoiner(" ");
        histograms.forEach((stage, h) -> out.add(stage + "[" + h.summary() + " p95="
                + h.quantileNanos(950) / 1000 + "us]"));
        return out.toString();
    }

    /** Chỉ cấp phát cho lượt có lấy mẫu. Nếu lô phải chạy lại, PREPARE gồm cả phần thử lỗi trước đó. */
    static final class Sample {
        final long due;
        final long queued;
        long started;
        long locking;
        long locked;
        long committing;
        long committed;
        boolean confirmed;

        Sample(long due, long queued) {
            this.due = due;
            this.queued = queued;
        }

        void finish(WalletStages metrics, long now) {
            metrics.record(Stage.TOTAL, now - due);
            if (confirmed) {
                metrics.record(Stage.QUEUE, started - queued);
                metrics.record(Stage.PREPARE, locking - started);
                metrics.record(Stage.LOCK, locked - locking);
                metrics.record(Stage.APPLY, committing - locked);
                metrics.record(Stage.COMMIT, committed - committing);
                metrics.record(Stage.REPLY, now - committed);
            }
        }
    }
}
