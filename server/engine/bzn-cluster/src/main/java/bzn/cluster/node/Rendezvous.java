package bzn.cluster.node;

import java.nio.charset.StandardCharsets;
import java.util.Collection;

/**
 * Băm rendezvous (điểm cao nhất thắng): mỗi phòng chọn node có điểm {@code mix(roomId, node)} lớn nhất. Khi thêm/bớt
 * một node, chỉ các phòng của node đó đổi chủ. Hàm băm cố định (FNV-1a + SplitMix64), không phụ thuộc JVM.
 */
public final class Rendezvous {

    private Rendezvous() {
    }

    public static String winner(long roomId, Collection<String> nodes) {
        String best = null;
        long bestScore = 0;
        for (String n : nodes) {
            long score = score(roomId, n);
            if (best == null || Long.compareUnsigned(score, bestScore) > 0
                    || (score == bestScore && n.compareTo(best) < 0)) {
                best = n;
                bestScore = score;
            }
        }
        return best;
    }

    static long score(long roomId, String node) {
        long h = 0xcbf29ce484222325L;
        for (byte b : node.getBytes(StandardCharsets.UTF_8)) {
            h ^= b & 0xff;
            h *= 0x100000001b3L;
        }
        return mix(h ^ mix(roomId));
    }

    private static long mix(long z) {
        z += 0x9e3779b97f4a7c15L;
        z = (z ^ (z >>> 30)) * 0xbf58476d1ce4e5b9L;
        z = (z ^ (z >>> 27)) * 0x94d049bb133111ebL;
        return z ^ (z >>> 31);
    }
}
