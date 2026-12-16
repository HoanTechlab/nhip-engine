package bzn.gateway.bus;

/** Tên header NATS gateway gắn vào lệnh gửi tới phòng/ví. */
public final class NatsHeaders {

    public static final String ISSUED_MS = "bzn-issued-ms";
    public static final String USER = "bzn-user";
    public static final String SESSION = "bzn-session";
    public static final String GATEWAY = "bzn-gw";
    /** Phòng mà phiên đang đăng ký nhận sự kiện, nếu trùng phòng đích. */
    public static final String AUDIENCE = "bzn-audience";
    public static final String MEMBERSHIP = "bzn-membership";
    public static final String JOINED_ROOM = "bzn-joined-room";
    /** W3C trace context; chỉ có khi client gửi {@code traceparent} ở yêu cầu nâng cấp WebSocket. */
    public static final String TRACEPARENT = "traceparent";

    private NatsHeaders() {
    }
}
