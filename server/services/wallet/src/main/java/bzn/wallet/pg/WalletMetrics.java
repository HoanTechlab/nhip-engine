package bzn.wallet.pg;

import java.util.concurrent.atomic.AtomicLongArray;
import java.util.concurrent.atomic.LongAdder;

/** Số đếm của dịch vụ: lô gom commit, lệnh, lần chạy bộ áp dụng, sự kiện outbox. */
public final class WalletMetrics {

    private final WalletStages stages = new WalletStages();
    final LongAdder overloaded = new LongAdder();
    final LongAdder balanceBusy = new LongAdder();
    final LongAdder historyBusy = new LongAdder();
    final LongAdder balanceRequests = new LongAdder();
    final LongAdder balanceQueries = new LongAdder();

    public long overloaded() {
        return overloaded.sum();
    }

    final LongAdder submitted = new LongAdder();
    final LongAdder finished = new LongAdder();

    public WalletStages stages() {
        return stages;
    }

    public long submitted() {
        return submitted.sum();
    }

    public long finished() {
        return finished.sum();
    }

    final LongAdder grouped = new LongAdder();
    final LongAdder batches = new LongAdder();
    final LongAdder ops = new LongAdder();
    final LongAdder batchFallbacks = new LongAdder();
    final LongAdder notOwner = new LongAdder();
    final LongAdder expired = new LongAdder();
    final LongAdder expiryProbes = new LongAdder();
    final LongAdder expiryLockBatches = new LongAdder();
    final LongAdder applierRuns = new LongAdder();
    final LongAdder entriesApplied = new LongAdder();
    final LongAdder applierMicros = new LongAdder();
    final LongAdder outboxPublished = new LongAdder();
    /**
     * Lệnh lỗi 23514 (thiếu phân vùng tháng hoặc vi phạm CHECK), riêng phần vi phạm một ràng buộc có tên (dữ liệu sai,
     * cần người vận hành), và lỗi trùng khoá 23505 chưa qua hàm SQL.
     */
    final LongAdder checkViolations = new LongAdder();
    final LongAdder constraintViolations = new LongAdder();
    final LongAdder uniqueViolations = new LongAdder();
    /** Bảo trì phân vùng (W0a): số bảng đã tạo, số lượt lỗi, mốc hết phân vùng liên tục, số tháng cũ còn hổng. */
    final LongAdder partitionsCreated = new LongAdder();
    final LongAdder partitionMaintenanceFailures = new LongAdder();
    volatile long partitionsCoveredUntilMillis;
    volatile int partitionGaps;
    /** Số lô theo kích thước: 1, 2–3, 4–7, 8–15, 16–31, 32–63, ≥ 64. */
    final AtomicLongArray batchSizes = new AtomicLongArray(7);
    /** Thời gian chạy lô (khoá epoch → commit xong) và riêng bước commit, theo ms: 0, 1, 2–3, …, 128–255, ≥ 256. */
    final AtomicLongArray batchMillis = new AtomicLongArray(10);
    final AtomicLongArray commitMillis = new AtomicLongArray(10);

    static void timing(AtomicLongArray h, long millis) {
        int bucket = millis <= 0 ? 0 : Math.min(9, 64 - Long.numberOfLeadingZeros(millis));
        h.incrementAndGet(bucket);
    }

    void batch(int size) {
        batches.increment();
        ops.add(size);
        int bucket = Math.min(6, 31 - Integer.numberOfLeadingZeros(size));
        batchSizes.incrementAndGet(bucket);
    }

    public long batches() {
        return batches.sum();
    }

    public long ops() {
        return ops.sum();
    }

    public long batchFallbacks() {
        return batchFallbacks.sum();
    }

    public long notOwner() {
        return notOwner.sum();
    }

    public long expired() {
        return expired.sum();
    }

    public long applierRuns() {
        return applierRuns.sum();
    }

    public long entriesApplied() {
        return entriesApplied.sum();
    }

    public long applierMicros() {
        return applierMicros.sum();
    }

    public long outboxPublished() {
        return outboxPublished.sum();
    }

    public long checkViolations() {
        return checkViolations.sum();
    }

    public long constraintViolations() {
        return constraintViolations.sum();
    }

    public long uniqueViolations() {
        return uniqueViolations.sum();
    }

    public long partitionsCreated() {
        return partitionsCreated.sum();
    }

    public long partitionMaintenanceFailures() {
        return partitionMaintenanceFailures.sum();
    }

    /** Mốc (ms UTC) hết khoảng phân vùng liên tục theo lần bảo trì gần nhất; 0 nếu chưa bảo trì thành công. */
    public long partitionsCoveredUntilMillis() {
        return partitionsCoveredUntilMillis;
    }

    public int partitionGaps() {
        return partitionGaps;
    }

    public long[] batchSizeHistogram() {
        return copy(batchSizes);
    }

    public long[] batchMillisHistogram() {
        return copy(batchMillis);
    }

    public long[] commitMillisHistogram() {
        return copy(commitMillis);
    }

    private static long[] copy(AtomicLongArray a) {
        long[] out = new long[a.length()];
        for (int i = 0; i < out.length; i++) {
            out[i] = a.get(i);
        }
        return out;
    }

    @Override
    public String toString() {
        long b = batches();
        return "overloaded=" + overloaded() + " submitted=" + submitted() + " finished=" + finished() + " " + String.format("batches=%d ops=%d avgBatch=%s fallbacks=%d notOwner=%d expired=%d applierRuns=%d "
                        + "entriesApplied=%d applierMs=%d outboxPublished=%d batchSizes[1,2-3,4-7,8-15,16-31,32-63,64+]=%s"
                        + " batchMs[0,1,2-3,4-7,8-15,16-31,32-63,64-127,128-255,256+]=%s commitMs=%s"
                        + " expiryProbes=%d expiryLockBatches=%d checkViolations=%d constraintViolations=%d uniqueViolations=%d"
                        + " partitionsCreated=%d partitionFailures=%d partitionsCoveredUntil=%d partitionGaps=%d grouped=%d"
                        + " balanceBusy=%d historyBusy=%d balanceRequests=%d balanceQueries=%d",
                b, ops(), b == 0 ? "0" : (ops() * 10 / b) / 10 + "." + (ops() * 10 / b) % 10,
                batchFallbacks(), notOwner(), expired(), applierRuns(), entriesApplied(), applierMicros() / 1000,
                outboxPublished(), java.util.Arrays.toString(batchSizeHistogram()),
                java.util.Arrays.toString(batchMillisHistogram()), java.util.Arrays.toString(commitMillisHistogram()),
                expiryProbes.sum(), expiryLockBatches.sum(), checkViolations(), constraintViolations(), uniqueViolations(),
                partitionsCreated(), partitionMaintenanceFailures(), partitionsCoveredUntilMillis, partitionGaps, grouped.sum(),
                balanceBusy.sum(), historyBusy.sum(), balanceRequests.sum(), balanceQueries.sum());
    }
}
