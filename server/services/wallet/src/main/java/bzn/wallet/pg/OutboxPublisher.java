package bzn.wallet.pg;

import java.util.List;
import java.util.UUID;

/**
 * Nơi phát sự kiện outbox (P1: NATS JetStream, chống trùng theo {@code eventId}). Phải idempotent: một sự kiện có thể
 * được phát lại nếu node dừng giữa lúc phát và lúc đánh dấu đã phát.
 */
@FunctionalInterface
public interface OutboxPublisher {

    record Event(UUID eventId, int partition, String topic, byte[] payload) {
    }

    void publish(List<Event> events) throws Exception;
}
