package bzn.cluster.room;

/** Kết quả đã biết từ ví hoặc một lần gọi cần thử lại với cùng mã chuyển khoản. */
public record SpinOutcome(Status status, long jackpot) {
    public enum Status { UNKNOWN, PAID, REJECTED, MISMATCH, EXPIRED }

    public static SpinOutcome of(Status status) {
        return new SpinOutcome(status, 0);
    }
}
