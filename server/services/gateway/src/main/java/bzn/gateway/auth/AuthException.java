package bzn.gateway.auth;

/** JWT không hợp lệ. Thông điệp chỉ để ghi log; client luôn nhận thông báo chung (không lộ lý do). */
public final class AuthException extends Exception {

    private static final long serialVersionUID = 1L;

    public AuthException(String message) {
        super(message);
    }

    public AuthException(String message, Throwable cause) {
        super(message, cause);
    }
}
