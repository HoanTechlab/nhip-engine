package bzn.gateway.session;

/** Đầu ra của một kết nối client, an toàn khi gọi từ nhiều luồng (NATS, event loop). */
public interface Outbound {

    /** Gửi một khung nhị phân đã mã hoá; không chặn. */
    void send(byte[] frame);

    default void live(byte[] frame) { send(frame); }

    /** Gửi khung đóng WebSocket kèm mã trạng thái (RFC 6455) rồi đóng. */
    void closeWith(int status, String reason);

    /** Đóng ngay, không gửi thêm gì. */
    void close();
}
