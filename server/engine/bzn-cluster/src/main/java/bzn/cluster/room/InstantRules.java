package bzn.cluster.room;

import java.util.List;

/** Kết quả cho một lượt tức thời. RoomHost ghi kết quả trước khi gọi ví. */
public interface InstantRules {

    record Draw(List<Integer> cards, long payout, long contribution, boolean jackpot) {
        public Draw {
            cards = List.copyOf(cards);
            if (cards.size() != 5) {
                throw new IllegalArgumentException("Một lượt cần năm lá bài");
            }
        }
    }

    boolean accepts(long amount);

    Draw draw(int currency, long amount);
}
