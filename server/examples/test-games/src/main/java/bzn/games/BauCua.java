package bzn.games;

import bzn.cluster.room.BetIntent;
import bzn.cluster.room.RoundRules;
import java.util.List;
import java.util.function.IntUnaryOperator;

/** Luật một cửa cược. Mỗi lần xuất hiện hoàn thêm một lần tiền cược, phí 2% phần lãi. */
public record BauCua(long bettingMillis, IntUnaryOperator random) implements RoundRules {

    public BauCua {
        if (bettingMillis <= 0) {
            throw new IllegalArgumentException("Thời gian nhận cược phải dương");
        }
    }

    @Override
    public int version() {
        return 1;
    }

    @Override
    public boolean accepts(int selection, long amount) {
        return selection >= 1 && selection <= 6 && amount > 0 && amount <= 1_000_000_000L;
    }

    @Override
    public int draw() {
        return random.applyAsInt(6) * 36 + random.applyAsInt(6) * 6 + random.applyAsInt(6);
    }

    public static List<Integer> dice(int result) {
        return List.of(result / 36 + 1, result / 6 % 6 + 1, result % 6 + 1);
    }

    @Override
    public List<Integer> outcome(int result) {
        return dice(result);
    }

    @Override
    public long payout(BetIntent bet, int result) {
        long matches = dice(result).stream().filter(v -> v == bet.selection()).count();
        if (matches == 0) {
            return 0;
        }
        long profit = Math.multiplyExact(bet.amount(), matches);
        return bet.amount() + profit - profit * 2 / 100;
    }
}
