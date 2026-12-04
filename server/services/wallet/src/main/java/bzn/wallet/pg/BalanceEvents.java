package bzn.wallet.pg;

import bzn.core.id.Uuid7;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

/**
 * Sự kiện số dư của một lô, ghi thành MỘT dòng outbox (topic {@value #TOPIC}). Mỗi sự kiện 42 byte: userId int8,
 * currency int2, available, held, epoch, version (int8). Bộ chuyển tách ra từng sự kiện {@code balance:<userId>} với
 * nội dung giống sự kiện đơn của bộ quét hết hạn (currency int2 + bốn int8) và mã dẫn xuất tất định từ mã dòng, nên
 * phát lại sau khi node chết vẫn chống trùng được ở bên nhận.
 */
final class BalanceEvents {

    static final String TOPIC = "balance-batch";
    private static final int SIZE = 42;

    private ByteBuffer buf;
    private int count;
    private int partition = Integer.MAX_VALUE;

    BalanceEvents(int expected) {
        buf = ByteBuffer.allocate(Math.max(1, expected) * SIZE);
    }

    void add(int part, long userId, int currency, long available, long held, long epoch, long version) {
        if (buf.remaining() < SIZE) {
            buf = ByteBuffer.allocate(buf.capacity() * 2).put(buf.flip());
        }
        buf.putLong(userId).putShort((short) currency).putLong(available).putLong(held).putLong(epoch)
                .putLong(version);
        count++;
        partition = Math.min(partition, part);
    }

    int count() {
        return count;
    }

    /** Phân vùng nhỏ nhất trong lô: chỉ để chia việc giữa các luồng chuyển. */
    int partition() {
        return partition;
    }

    byte[] payload() {
        return Arrays.copyOf(buf.array(), buf.position());
    }

    /** Tách một dòng outbox của lô thành các sự kiện đơn. */
    static List<OutboxPublisher.Event> split(UUID rowId, int partition, byte[] payload) {
        ByteBuffer b = ByteBuffer.wrap(payload);
        List<OutboxPublisher.Event> out = new ArrayList<>(payload.length / SIZE);
        for (int i = 0; b.remaining() >= SIZE; i++) {
            long user = b.getLong();
            byte[] one = new byte[SIZE - 8];
            b.get(one);
            out.add(new OutboxPublisher.Event(Uuid7.derive(rowId, "balance#" + i), partition, "balance:" + user,
                    one));
        }
        return out;
    }
}
