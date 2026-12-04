package bzn.testkit.dst;

import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.List;

/** Dấu vết chạy: băm FNV-1a 64 bit của mọi sự kiện (để so hai lần chạy) và N dòng cuối (để báo lỗi). */
public final class Trace {

    private static volatile int tailSize = 60;
    private long hash = 0xcbf29ce484222325L;
    private final int capacity = tailSize;
    private final ArrayDeque<String> tail = new ArrayDeque<>(capacity);

    /** Số dòng cuối giữ lại cho các lần chạy sau (tăng lên khi gỡ lỗi một seed). */
    public static void setTailSize(int lines) {
        tailSize = lines;
    }

    void record(long at, String label) {
        String line = at + " " + label;
        for (byte b : (line + "\n").getBytes(StandardCharsets.UTF_8)) {
            hash ^= b & 0xff;
            hash *= 0x100000001b3L;
        }
        if (tail.size() == capacity) {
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
