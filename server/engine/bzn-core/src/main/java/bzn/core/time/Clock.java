package bzn.core.time;

/**
 * Nguồn thời gian. Mã nghiệp vụ nhận Clock qua tham số để kiểm thử tất định (DST) thay được đồng hồ giả.
 * Không gọi System.currentTimeMillis() ngoài {@link SystemClock} (quy tắc ArchUnit).
 */
@FunctionalInterface
public interface Clock {

    /** Mili giây kể từ epoch Unix. */
    long millis();

    static Clock system() {
        return SystemClock.INSTANCE;
    }
}
