package bzn.wallet.pg;

import bzn.wallet.api.WalletStatus;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/** Một dải của bộ phát. Đọc tổng sau khi đã đợi mọi công việc hoàn tất. */
final class WalletLoadSamples {
    record Summary(long commands, long completed, long retriedCommands, long overloaded, long notOwner,
                   long unknown, long duplicates) {
        long attempts() {
            return commands + overloaded + notOwner + unknown;
        }
    }

    // Nửa trên là thời điểm hoàn tất tính bằng ms, nửa dưới là độ trễ tính bằng µs.
    private static final long MASK = 0xffff_ffffL;

    private static final class Latencies {
        long[] values = new long[1024];
        int size;

        void add(long doneMs, long micros) {
            if (doneMs < 0 || doneMs > MASK || micros < 0 || micros > MASK) {
                throw new IllegalArgumentException("Mẫu đo vượt miền lưu trữ");
            }
            if (size == values.length) values = Arrays.copyOf(values, size * 2);
            values[size++] = (doneMs << 32) | micros;
        }
    }

    private final Latencies commands = new Latencies();
    private final Latencies completed = new Latencies();
    private long overloaded;
    private long notOwner;
    private long unknown;
    private long retried;
    private long duplicates;

    synchronized boolean retry(WalletStatus status, boolean firstAttempt) {
        switch (status) {
            case OVERLOADED -> overloaded++;
            case NOT_OWNER -> notOwner++;
            case OUTCOME_UNKNOWN -> unknown++;
            default -> {
                if (status == WalletStatus.DUPLICATE) duplicates++;
                return false;
            }
        }
        if (firstAttempt) retried++;
        return true;
    }

    synchronized void command(long doneMs, long micros) {
        commands.add(doneMs, micros);
    }

    synchronized void completed(long doneMs, long micros) {
        completed.add(doneMs, micros);
    }

    static Summary summarize(List<WalletLoadSamples> all) {
        long commands = 0, completed = 0, retried = 0, overloaded = 0, notOwner = 0, unknown = 0, duplicates = 0;
        for (var s : all) {
            commands += s.commands.size;
            completed += s.completed.size;
            retried += s.retried;
            overloaded += s.overloaded;
            notOwner += s.notOwner;
            unknown += s.unknown;
            duplicates += s.duplicates;
        }
        return new Summary(commands, completed, retried, overloaded, notOwner, unknown, duplicates);
    }

    /** Các lượt bắt đầu đúng lịch có thể kết thúc sau khi dừng phát. */
    static long completedBefore(List<WalletLoadSamples> all, long cutoffMs) {
        long count = 0;
        for (var s : all) {
            for (int i = 0; i < s.completed.size; i++) {
                if ((s.completed.values[i] >>> 32) < cutoffMs) count++;
            }
        }
        return count;
    }

    static long lastResultMs(List<WalletLoadSamples> all) {
        long last = 0;
        for (var s : all) {
            for (var series : List.of(s.commands, s.completed)) {
                for (int i = 0; i < series.size; i++) last = Math.max(last, series.values[i] >>> 32);
            }
        }
        return last;
    }

    private static long pct(long[] sorted, int size, double p) {
        return size == 0 ? 0 : sorted[(int) Math.ceil(p * size) - 1];
    }

    static String window(String name, List<WalletLoadSamples> all, long fromMs, long toMs, boolean business) {
        int n = 0;
        for (var s : all) n = Math.addExact(n, (business ? s.completed : s.commands).size);
        long[] lat = new long[n];
        int k = 0;
        for (var s : all) {
            Latencies series = business ? s.completed : s.commands;
            for (int i = 0; i < series.size; i++) {
                long done = series.values[i] >>> 32;
                if (done >= fromMs && done < toMs) lat[k++] = series.values[i] & MASK;
            }
        }
        if (k == 0) return String.format(Locale.ROOT, "%-22s ops=0  0 ops/s  không có mẫu", name);
        Arrays.sort(lat, 0, k);
        double secs = Math.max(1, toMs - fromMs) / 1000.0;
        return String.format(Locale.ROOT, "%-22s ops=%d  %.0f ops/s  p50=%.2f ms  p99=%.2f ms  p99.9=%.2f ms  max=%.1f ms",
                name, k, k / secs, pct(lat, k, 0.50) / 1000.0, pct(lat, k, 0.99) / 1000.0, pct(lat, k, 0.999) / 1000.0,
                lat[k - 1] / 1000.0);
    }
}
