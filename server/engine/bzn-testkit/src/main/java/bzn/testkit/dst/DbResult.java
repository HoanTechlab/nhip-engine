package bzn.testkit.dst;

/** Kết quả một lần gọi DB nhìn từ phía node: thành công, bị huỷ, hoặc không rõ (hết thời gian chờ). */
public sealed interface DbResult<R> {

    record Ok<R>(R value) implements DbResult<R> {
    }

    record Aborted<R>(String reason) implements DbResult<R> {
    }

    /** Không rõ: transaction có thể đã commit. */
    record Timeout<R>() implements DbResult<R> {
    }
}
