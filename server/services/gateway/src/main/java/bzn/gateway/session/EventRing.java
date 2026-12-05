package bzn.gateway.session;

import java.util.ArrayDeque;
import java.util.function.Consumer;

/**
 * Bộ đệm vòng các sự kiện gần nhất của một phiên (khung đã mã hoá, đã có seq). Luôn chứa một dãy liên tục
 * seq [firstSeq, lastSeq]. Không an toàn đa luồng: Session giữ khoá.
 */
final class EventRing {

    private final int capacity;
    private final ArrayDeque<byte[]> frames = new ArrayDeque<>();
    private long firstSeq = 1;

    EventRing(int capacity) {
        this.capacity = capacity;
    }

    void add(byte[] frame) {
        if (capacity == 0) {
            firstSeq++;
            return;
        }
        if (frames.size() == capacity) {
            frames.removeFirst();
            firstSeq++;
        }
        frames.addLast(frame);
    }

    /** Còn đủ sự kiện từ {@code fromSeq} tới sự kiện mới nhất không (khi {@code fromSeq} ≤ seq mới nhất). */
    boolean covers(long fromSeq) {
        return fromSeq >= firstSeq;
    }

    void replayFrom(long fromSeq, Consumer<byte[]> sink) {
        long skip = fromSeq - firstSeq;
        for (byte[] f : frames) {
            if (skip-- > 0) {
                continue;
            }
            sink.accept(f);
        }
    }
}
