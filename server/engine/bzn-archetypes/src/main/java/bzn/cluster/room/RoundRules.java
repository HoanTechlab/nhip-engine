package bzn.cluster.room;

import java.util.List;

/** Luật ván cược mã hoá kết quả bằng một số nguyên để journal có thể phát lại. */
public non-sealed interface RoundRules extends GameRules {
    int version();

    long bettingMillis();

    boolean accepts(int selection, long amount);

    int draw();

    /** Biểu diễn công khai từ kết quả đã ghi, luôn cho cùng đầu ra khi phát lại. */
    default List<Integer> outcome(int result) {
        return List.of(result);
    }

    long payout(BetIntent bet, int result);
}
