package bzn.core.time;

/**
 * Nguồn thời gian. Mã nghiệp vụ nhận Clock qua tham số để kiểm thử tất định (DST) thay được đồng hồ giả.
 * Không gọi System.currentTimeMillis() ngoài {@link SystemClock} (quy tắc ArchUnit).
 */
@FunctionalInterface
public interface Clock {

    /** Mili giây kể từ epoch Unix. */
    long millis();

    /**
     * Thời gian đơn điệu theo nano giây, chỉ dùng để đo khoảng cách giữa hai thời điểm (độ trễ, token bucket);
     * không so sánh với {@link #millis()}. Mặc định suy ra từ millis để đồng hồ giả của DST vẫn chạy được.
     */
    default long nanos() {
        return millis() * 1_000_000L;
    }

    static Clock system() {
        return SystemClock.INSTANCE;
    }
}
