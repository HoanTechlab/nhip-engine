package bzn.cluster.room;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;

/** Cửa đối ứng 0 với 1, 2 với 3, ... Thứ tự danh sách là thứ tự ghi ý định. */
public final class OpposingBets {
    private OpposingBets() { }

    private record Side(int currency, int selection) { }

    public record Fill(BetIntent bet, long matched) {
        public Fill {
            if (matched < 0 || matched > bet.amount()) {
                throw new IllegalArgumentException("Số tiền khớp sai");
            }
        }

        public long refund() {
            return bet.amount() - matched;
        }

        /** Trả phần dư và cả vốn lẫn thưởng bằng vốn nếu phía 0 hoặc 1 thắng. */
        public long evenOddsPayout(int winner) {
            if (winner != 0 && winner != 1) {
                throw new IllegalArgumentException("Cần phía thắng 0 hoặc 1");
            }
            return (bet.selection() & 1) == winner ? Math.addExact(bet.amount(), matched) : refund();
        }
    }

    public static List<Fill> match(List<BetIntent> ordered) {
        var available = new HashMap<Side, BigInteger>();
        for (var bet : ordered) {
            if (bet.selection() < 0 || bet.amount() <= 0 || bet.currency() <= 0
                    || bet.round() != ordered.getFirst().round()) {
                throw new IllegalArgumentException("Vé không hợp lệ hoặc khác ván");
            }
            available.merge(new Side(bet.currency(), bet.selection()), BigInteger.valueOf(bet.amount()), BigInteger::add);
        }
        var fills = new ArrayList<Fill>(ordered.size());
        for (var bet : ordered) {
            var opposite = new Side(bet.currency(), bet.selection() ^ 1);
            var left = available.getOrDefault(opposite, BigInteger.ZERO);
            var matched = left.min(BigInteger.valueOf(bet.amount()));
            available.put(opposite, left.subtract(matched));
            fills.add(new Fill(bet, matched.longValueExact()));
        }
        return List.copyOf(fills);
    }
}
