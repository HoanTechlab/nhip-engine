package bzn.cell;

import bzn.gateway.bus.NatsHeaders;
import io.nats.client.Message;

/** Định danh do gateway xác thực rồi gắn vào lệnh trên NATS nội bộ. */
final class RequestUser {

    private RequestUser() {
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
