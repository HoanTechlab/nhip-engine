package bzn.cluster.room;

/** Mã hẹn bền, dựng lại từ cửa hoặc kết quả của ván, không phụ thuộc chủ phòng. */
public record RoundDeadline(long roomId, long round, Step step, long dueAt) {
    public enum Step { CLOSE, REOPEN }

    public RoundDeadline {
        if (roomId <= 0 || round <= 0 || step == null || dueAt <= 0) {
            throw new IllegalArgumentException("Mốc hẹn không hợp lệ");
        }
    }

    public boolean due(long now) {
        return now >= dueAt;
    }
}
