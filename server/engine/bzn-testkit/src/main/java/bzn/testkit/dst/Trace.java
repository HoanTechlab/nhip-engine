package bzn.testkit.dst;

import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.List;

/** Dấu vết chạy: băm FNV-1a 64 bit của mọi sự kiện (để so hai lần chạy) và N dòng cuối (để báo lỗi). */
public final class Trace {

    private static final int TAIL = 60;
    private long hash = 0xcbf29ce484222325L;
    private final ArrayDeque<String> tail = new ArrayDeque<>(TAIL);

    void record(long at, String label) {
        String line = at + " " + label;
        for (byte b : (line + "\n").getBytes(StandardCharsets.UTF_8)) {
            hash ^= b & 0xff;
            hash *= 0x100000001b3L;
        }
        if (tail.size() == TAIL) {
            tail.removeFirst();
        }
        tail.addLast(line);
    }

    public long hash() {
        return hash;
    }

    public List<String> tail() {
        return List.copyOf(tail);
    }
}
