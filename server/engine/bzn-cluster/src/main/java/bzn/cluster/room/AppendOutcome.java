package bzn.cluster.room;

/** Kết quả một lần ghi journal nhìn từ phía chủ phòng. */
public sealed interface AppendOutcome {

    /** Đã commit ở seq này. */
    record Committed(long seq) implements AppendOutcome {
    }

    /** DB từ chối: thế hệ hoặc seq không khớp, tức là đã mất quyền ghi. */
    record Lost() implements AppendOutcome {
    }

    /** Không rõ (lỗi mạng, hết giờ): có thể đã commit; phải đọc lại để biết. */
    record Unknown() implements AppendOutcome {
    }
}
