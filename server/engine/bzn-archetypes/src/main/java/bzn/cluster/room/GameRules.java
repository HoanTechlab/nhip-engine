package bzn.cluster.room;

/**
 * Một bộ luật cho một phòng, có thể được dùng lại sau khi chuyển chủ. Không giữ trạng thái ván trong
 * đối tượng luật. Tăng phiên bản khi thay đổi cách diễn giải dữ liệu bền.
 */
public sealed interface GameRules permits RoundRules, InstantRules, StateRules {
    default int version() {
        return 1;
    }

    /** Chỉ bật khi luật mới đọc được dữ liệu và kết quả cũ, bao gồm cả ảnh chụp. */
    default boolean readsVersion(int previous) {
        return previous == version();
    }

    /** Tương thích với các constructor cũ nhận hai đối số luật riêng. */
    static GameRules of(RoundRules round, InstantRules instant) {
        if (round != null && instant != null) {
            throw new IllegalArgumentException("Mỗi phòng chỉ chạy một bộ luật");
        }
        return round == null ? instant : round;
    }
}
