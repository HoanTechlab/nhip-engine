package bzn.wallet.pg;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** Bên nhận outbox cho test: chống trùng theo event_id như bên nhận thật. */
final class CapturingPublisher implements OutboxPublisher {

    /** Sự kiện số dư đã giải mã. */
    record BalanceEvent(UUID eventId, String topic, int currency, long available, long held, long epoch,
                        long version) {
    }

    final Map<UUID, BalanceEvent> byId = new ConcurrentHashMap<>();
    private final List<BalanceEvent> ordered = new ArrayList<>();
    volatile long deliveries;

    @Override
    public synchronized void publish(List<Event> events) {
        for (Event e : events) {
            deliveries++;
            ByteBuffer b = ByteBuffer.wrap(e.payload());
            BalanceEvent ev = new BalanceEvent(e.eventId(), e.topic(), b.getShort(), b.getLong(), b.getLong(),
                    b.getLong(), b.getLong());
            if (byId.putIfAbsent(e.eventId(), ev) == null) {
                ordered.add(ev);
            }
        }
    }

    synchronized List<BalanceEvent> topic(String t) {
        List<BalanceEvent> out = new ArrayList<>();
        for (BalanceEvent e : ordered) {
            if (e.topic().equals(t)) {
                out.add(e);
            }
        }
        return out;
    }
}
