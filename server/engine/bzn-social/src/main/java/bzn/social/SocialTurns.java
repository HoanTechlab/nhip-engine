package bzn.social;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.IntUnaryOperator;

/** Hàm dùng chung cho một bàn nhỏ. Không giữ lịch, dữ liệu của ván hay quyết định thắng thua. */
public final class SocialTurns {
    private SocialTurns() {}

    public static List<Long> draw(List<Long> members, int count, IntUnaryOperator random) {
        if (count < 0 || count > members.size() || new HashSet<>(members).size() != members.size()) {
            throw new IllegalArgumentException("Danh sách hoặc số lượng không hợp lệ");
        }
        var pool = new ArrayList<>(members);
        var chosen = new ArrayList<Long>(count);
        for (int i = 0; i < count; i++) {
            int at = random.applyAsInt(pool.size());
            if (at < 0 || at >= pool.size()) throw new IllegalArgumentException("Vị trí ngoài danh sách");
            chosen.add(pool.remove(at));
        }
        return List.copyOf(chosen);
    }

    public static List<Long> rotate(List<Long> members, int first) {
        if (first < 0 || first >= members.size()) throw new IllegalArgumentException("Sai vị trí mở lượt");
        var order = new ArrayList<>(members);
        Collections.rotate(order, -first);
        return List.copyOf(order);
    }

    public static boolean allConfirmed(List<Long> members, List<Long> confirmed) {
        if (members.isEmpty() || confirmed.size() != members.size()) return false;
        var expected = new HashSet<>(members);
        return expected.size() == members.size() && expected.equals(new HashSet<>(confirmed));
    }

    public record Tally(Map<Long, Integer> counts, List<Long> leaders) {
        public Tally {
            counts = Collections.unmodifiableMap(new LinkedHashMap<>(counts));
            leaders = List.copyOf(leaders);
        }
    }

    /** Giữ thứ tự ứng viên, ghi nhận cả người không có phiếu. Không có phiếu thì không có người dẫn đầu. */
    public static Tally tally(List<Long> candidates, Collection<Long> votes) {
        var counts = new LinkedHashMap<Long, Integer>();
        for (var candidate : candidates) {
            if (counts.put(candidate, 0) != null) throw new IllegalArgumentException("Trùng ứng viên");
        }
        int best = 0;
        for (var vote : votes) {
            var previous = counts.get(vote);
            if (previous == null) throw new IllegalArgumentException("Ứng viên không hợp lệ");
            counts.put(vote, previous + 1);
            best = Math.max(best, previous + 1);
        }
        var leaders = new ArrayList<Long>();
        if (best > 0) {
            for (var entry : counts.entrySet()) {
                if (entry.getValue() == best) leaders.add(entry.getKey());
            }
        }
        return new Tally(counts, leaders);
    }
}
