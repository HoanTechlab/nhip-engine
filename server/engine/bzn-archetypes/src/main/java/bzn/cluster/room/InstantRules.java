package bzn.cluster.room;

import java.util.List;

/** Kết quả cho một lượt tức thời. RoomHost ghi kết quả trước khi gọi ví. */
public non-sealed interface InstantRules extends GameRules {

    record Draw(List<Integer> values, long payout, long contribution, boolean jackpot) {
        public static final int MAX_VALUES = 1024;

        public Draw {
            values = List.copyOf(values);
            if (values.size() > MAX_VALUES || payout < 0 || contribution < 0) {
                throw new IllegalArgumentException("Kết quả lượt vượt giới hạn hoặc có số tiền âm");
            }
        }

        /** Tên cũ của trường kết quả, dành cho module đã biên dịch trước đây. */
        public List<Integer> cards() {
            return values;
        }
    }

    boolean accepts(long amount);

    Draw draw(int currency, long amount);

    int MAX_PARAMETERS = 1024;

    /** Mặc định luật cũ chỉ nhận nội dung trống. Kiểm lựa chọn trước khi rút kết quả. */
    default boolean accepts(int currency, long amount, byte[] parameters) {
        return parameters.length == 0 && accepts(amount);
    }

    default Draw draw(int currency, long amount, byte[] parameters) {
        if (parameters.length != 0) {
            throw new IllegalArgumentException("Luật chưa hỗ trợ tham số");
        }
        return draw(currency, amount);
    }
}
