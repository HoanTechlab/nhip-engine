package bzn.games;

import bzn.cluster.room.InstantRules;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.function.IntUnaryOperator;

/** Rút nhóm thưởng theo trọng số của MiniPoker, sau đó sinh một bộ bài thuộc nhóm đó. */
public record MiniPoker(IntUnaryOperator random) implements InstantRules {

    // Ngưỡng tích luỹ trên một triệu lượt, theo bảng MiniPoker cũ. Hai nhóm không trả thưởng dùng chung.
    enum Hand {
        MISS(750_000, 0, 0),
        HIGH_PAIR(900_000, 5, 5),
        TWO_PAIR(993_500, 10, 10),
        TRIPS(998_000, 16, 16),
        STRAIGHT(999_000, 26, 24),
        FLUSH(999_620, 40, 36),
        FULL_HOUSE(999_860, 100, 80),
        QUADS(999_985, 300, 240),
        STRAIGHT_FLUSH(999_993, 2_000, 2_000),
        ROYAL(1_000_000, 0, 0);

        private final int through;
        private final int vin;
        private final int xu;

        Hand(int through, int vin, int xu) {
            this.through = through;
            this.vin = vin;
            this.xu = xu;
        }

        boolean flush() {
            return this == FLUSH || this == STRAIGHT_FLUSH || this == ROYAL;
        }

        Draw outcome(List<Integer> cards, int currency, long amount) {
            long payout = amount * (currency == 1 ? vin : xu) / 2;
            return new Draw(cards, payout, amount / 100, this == ROYAL);
        }
    }

    private static final Hand[] HANDS = Hand.values();
    private static final Map<Hand, List<int[]>> RANKS = rankPatterns();

    @Override
    public boolean accepts(long amount) {
        return amount >= 100 && amount <= 1_000_000_000L;
    }

    @Override
    public Draw draw(int currency, long amount) {
        int ticket = random.applyAsInt(1_000_000);
        for (Hand hand : HANDS) {
            if (ticket < hand.through) {
                return hand.outcome(cards(hand), currency, amount);
            }
        }
        throw new IllegalArgumentException("Đầu ra RNG vượt miền rút");
    }

    private List<Integer> cards(Hand hand) {
        var patterns = RANKS.get(hand);
        int[] ranks = patterns.get(random.applyAsInt(patterns.size()));
        List<Integer> cards = new ArrayList<>(5);
        int[] used = new int[15];
        int firstSuit = random.applyAsInt(4);
        boolean sameSuit = true;
        for (int i = 0; i < ranks.length; i++) {
            int rank = ranks[i];
            int suit = firstSuit;
            if (i != 0 && !hand.flush()) {
                int forbidden = used[rank];
                if (i == 4 && sameSuit) {
                    forbidden |= 1 << firstSuit;
                }
                int choice = random.applyAsInt(4 - Integer.bitCount(forbidden));
                for (int candidate = 0; candidate < 4; candidate++) {
                    if ((forbidden & (1 << candidate)) == 0 && choice-- == 0) {
                        suit = candidate;
                        break;
                    }
                }
            }
            used[rank] |= 1 << suit;
            sameSuit &= suit == firstSuit;
            cards.add(suit * 13 + rank - 2);
        }
        for (int i = cards.size() - 1; i > 0; i--) {
            int other = random.applyAsInt(i + 1);
            cards.set(other, cards.set(i, cards.get(other)));
        }
        return cards;
    }

    static Hand classify(List<Integer> cards) {
        int[] ranks = new int[15];
        int suit = cards.getFirst() / 13;
        boolean flush = true;
        for (int card : cards) {
            ranks[card % 13 + 2]++;
            flush &= card / 13 == suit;
        }
        return classify(ranks, flush);
    }

    private static Hand classify(int[] ranks, boolean flush) {
        int mask = 0;
        int pairs = 0;
        int pairRank = 0;
        boolean trips = false;
        boolean quads = false;
        for (int rank = 2; rank < ranks.length; rank++) {
            if (ranks[rank] > 0) {
                mask |= 1 << rank;
            }
            switch (ranks[rank]) {
                case 2 -> { pairs++; pairRank = rank; }
                case 3 -> trips = true;
                case 4 -> quads = true;
                default -> { }
            }
        }
        boolean straight = mask == ((1 << 14) | (0b1111 << 2));
        for (int low = 2; low <= 10; low++) {
            straight |= mask == (0b11111 << low);
        }
        if (flush && straight) {
            return mask == (0b11111 << 10) ? Hand.ROYAL : Hand.STRAIGHT_FLUSH;
        }
        if (quads) {
            return Hand.QUADS;
        }
        if (trips && pairs == 1) {
            return Hand.FULL_HOUSE;
        }
        if (flush) {
            return Hand.FLUSH;
        }
        if (straight) {
            return Hand.STRAIGHT;
        }
        if (trips) {
            return Hand.TRIPS;
        }
        if (pairs == 2) {
            return Hand.TWO_PAIR;
        }
        return pairRank >= 11 ? Hand.HIGH_PAIR : Hand.MISS;
    }

    private static Map<Hand, List<int[]>> rankPatterns() {
        var result = new EnumMap<Hand, List<int[]>>(Hand.class);
        for (Hand hand : HANDS) {
            result.put(hand, new ArrayList<>());
        }
        patterns(result, new int[5], new int[15], 0, 2);
        result.replaceAll((hand, list) -> List.copyOf(list));
        return Map.copyOf(result);
    }

    private static void patterns(Map<Hand, List<int[]>> result, int[] pattern, int[] counts, int depth, int min) {
        if (depth == pattern.length) {
            result.get(classify(counts, false)).add(pattern.clone());
            boolean distinct = true;
            for (int count : counts) {
                distinct &= count < 2;
            }
            if (distinct) {
                result.get(classify(counts, true)).add(pattern.clone());
            }
            return;
        }
        for (int rank = min; rank <= 14; rank++) {
            if (counts[rank] < 4) {
                pattern[depth] = rank;
                counts[rank]++;
                patterns(result, pattern, counts, depth + 1, rank);
                counts[rank]--;
            }
        }
    }
}
