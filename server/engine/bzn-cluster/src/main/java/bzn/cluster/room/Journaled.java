package bzn.cluster.room;

import java.util.Objects;

/**
 * Một giá trị đã được ghi bền vào journal của phòng (ADR-0006: ghi ý định vào journal trước khi gọi ví).
 * Cổng ví chỉ nhận {@code Journaled<BetIntent>}; chỉ {@link RoomHost} được tạo giá trị này, sau khi lệnh ghi
 * đã commit (quy tắc ArchUnit kiểm).
 */
public record Journaled<T>(T value, long roomId, long seq, long epoch) {

    public Journaled {
        Objects.requireNonNull(value, "value");
        if (seq <= 0 || epoch <= 0) {
            throw new IllegalArgumentException("not a committed journal position: seq=" + seq + " epoch=" + epoch);
        }
    }

    static <T> Journaled<T> committed(T value, long roomId, long seq, long epoch) {
        return new Journaled<>(value, roomId, seq, epoch);
    }
}
