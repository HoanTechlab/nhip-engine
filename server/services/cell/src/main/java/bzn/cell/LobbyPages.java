package bzn.cell;

import bzn.core.time.Clock;
import bzn.protocol.common.v1alpha1.ErrorCode;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.BiConsumer;
import java.util.function.LongFunction;

/** Chia sẻ lần đọc trang công khai cho đúng các yêu cầu đã đến trước lúc đọc. Không lưu ảnh qua lần đọc sau. */
final class LobbyPages implements AutoCloseable {
    private static final System.Logger LOG = System.getLogger(LobbyPages.class.getName());
    private static final int CAPACITY = 512;
    private static final long QUEUE_NANOS = 1_000_000_000L;
    private static final byte[] UNAVAILABLE = LobbyRoutes.error(ErrorCode.ERROR_CODE_UNAVAILABLE).toByteArray();
    private record Reader(String reply, long enqueued) {}

    private final LobbyJobs jobs = new LobbyJobs("list", 1, 64, 64);
    private final Map<Long, List<Reader>> waiting = new HashMap<>();
    private final Clock clock;
    private final LongFunction<byte[]> read;
    private final BiConsumer<String, byte[]> publish;
    private int pending;
    private boolean closing;
    final LongAdder requests = new LongAdder();
    final LongAdder queries = new LongAdder();

    LobbyPages(Clock clock, LongFunction<byte[]> read, BiConsumer<String, byte[]> publish) {
        this.clock = clock;
        this.read = read;
        this.publish = publish;
    }

    synchronized boolean submit(long after, String reply) {
        if (closing || pending >= CAPACITY) return false;
        var readers = waiting.get(after);
        if (readers == null) {
            if (!jobs.submit(after, () -> respond(after))) return false;
            readers = new ArrayList<>();
            waiting.put(after, readers);
        }
        readers.add(new Reader(reply, clock.nanos()));
        pending++;
        requests.increment();
        return true;
    }

    private void respond(long after) {
        List<Reader> batch;
        synchronized (this) {
            batch = waiting.remove(after);
        }
        try {
            long started = clock.nanos();
            byte[] data = UNAVAILABLE;
            if (started - batch.getLast().enqueued() < QUEUE_NANOS) {
                queries.increment();
                try {
                    data = read.apply(after);
                } catch (RuntimeException failure) {
                    LOG.log(System.Logger.Level.WARNING, "Không đọc được trang sảnh", failure);
                }
            }
            for (Reader reader : batch) {
                try {
                    publish.accept(reader.reply(), started - reader.enqueued() < QUEUE_NANOS ? data : UNAVAILABLE);
                } catch (RuntimeException failure) {
                    LOG.log(System.Logger.Level.WARNING, "Không gửi được trang sảnh", failure);
                }
            }
        } finally {
            synchronized (this) {
                pending -= batch.size();
            }
        }
    }

    synchronized void stopAccepting() {
        closing = true;
        jobs.stopAccepting();
    }

    @Override public void close() {
        stopAccepting();
        jobs.close();
    }
}
