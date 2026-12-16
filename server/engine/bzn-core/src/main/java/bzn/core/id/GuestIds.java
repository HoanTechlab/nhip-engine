package bzn.core.id;

/** Dải riêng cho phiên khách do Identity ký. Mã tài khoản thường luôn thấp hơn ngưỡng này. */
public final class GuestIds {
    private GuestIds() { }

    public static boolean isGuest(long user) {
        return user >= (1L << 62);
    }
}
