package bzn.gateway.session;

/**
 * Đếm số lần vượt giới hạn tần suất trong một cửa sổ cố định. Khung hợp lệ xen giữa không xoá số đếm, nên client
 * không thể gửi tràn mãi bằng cách chờ mỗi lần nạp token. Chỉ dùng trên event loop của một kết nối.
 */
public final class AbuseWindow {

    private final long windowNanos;
    private final int max;
    private long start;
    private int count;

    public AbuseWindow(long windowNanos, int max) {
        if (windowNanos <= 0 || max < 1) {
            throw new IllegalArgumentException("cửa sổ và ngưỡng phải dương");
        }
        this.windowNanos = windowNanos;
        this.max = max;
    }

    /** Ghi một lần vượt lúc {@code nowNanos}; trả true khi số lần trong cửa sổ hiện tại đã quá ngưỡng. */
    public boolean exceeded(long nowNanos) {
        if (count == 0 || nowNanos - start >= windowNanos) {
            start = nowNanos;
            count = 0;
        }
        return ++count > max;
    }
}
