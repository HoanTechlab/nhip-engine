package bzn.cell;

import bzn.gateway.bus.NatsHeaders;
import io.nats.client.Message;

/** Định danh do gateway xác thực rồi gắn vào lệnh trên NATS nội bộ. */
final class RequestUser {

    private RequestUser() {
    }

    static long issued(Message message) {
        var value = message.getHeaders().getFirst(NatsHeaders.ISSUED_MS);
        return value == null ? 0 : Long.parseLong(value);
    }

    static boolean allowed(java.sql.Connection c, long user, Message message) throws java.sql.SQLException {
        return allowed(c, user, issued(message));
    }

    static boolean allowed(java.sql.Connection c, long user, long issued) throws java.sql.SQLException {
        // Áp dụng riêng cho giao dịch sảnh hiện tại, kể cả khóa kênh hoặc khóa ghế sau bước kiểm quyền.
        try (var limit = c.createStatement()) {
            limit.execute("SET LOCAL lock_timeout = '1200ms'");
        }
        try (var q = c.prepareStatement("SELECT bzn_lock_player(?,?)")) {
            q.setLong(1, user);
            q.setLong(2, issued);
            try (var r = q.executeQuery()) {
                return r.next() && r.getBoolean(1);
            }
        }
    }

    static long parse(Message message) {
        String user = message.getHeaders() == null ? null : message.getHeaders().getFirst(NatsHeaders.USER);
        long id = Long.parseLong(user);
        if (id <= 0) {
            throw new IllegalArgumentException("invalid player ID");
        }
        return id;
    }
}
