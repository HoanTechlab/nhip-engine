package bzn.wallet.pg;

import bzn.wallet.api.Balance;
import java.nio.ByteBuffer;
import java.util.List;
import java.util.UUID;

/**
 * Nơi phát sự kiện outbox (P1: NATS JetStream, chống trùng theo {@code eventId}). Phải idempotent: một sự kiện có thể
 * được phát lại nếu node dừng giữa lúc phát và lúc đánh dấu đã phát.
 */
@FunctionalInterface
public interface OutboxPublisher {

    record BalanceUpdate(long userId, Balance balance) {
    }

    record Event(UUID eventId, int partition, String topic, byte[] payload) {

        /** Giải mã sự kiện số dư đơn từ làn ghi hoặc bộ quét hết hạn. */
        public BalanceUpdate balanceUpdate() {
            String prefix = "balance:";
            if (!topic.startsWith(prefix) || payload.length != Short.BYTES + 4 * Long.BYTES) {
                throw new IllegalArgumentException("invalid balance event");
            }
            long userId = Long.parseLong(topic.substring(prefix.length()));
            ByteBuffer data = ByteBuffer.wrap(payload);
            return new BalanceUpdate(userId,
                    new Balance(data.getShort(), data.getLong(), data.getLong(), data.getLong(), data.getLong()));
        }
    }

    void publish(List<Event> events) throws Exception;
}
