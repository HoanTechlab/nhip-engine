package bzn.cluster.room;

import java.util.function.IntUnaryOperator;

/** Đăng ký bằng ServiceLoader. Một module tạo luật độc lập cho từng phòng đã cấu hình. */
public interface GameModule {
    /** Tên bền của module, dùng chữ thường, chữ số và dấu gạch nối. */
    String id();

    GameRules create(Context context);

    /** random nhận cận trên và trả số nguyên từ 0 tới sát cận đó. */
    record Context(long roomId, IntUnaryOperator random, long bettingMillis) {
    }
}
