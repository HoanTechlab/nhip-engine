package bzn.core.money;

/** Loại tiền. Mã số ổn định, dùng trong CSDL và giao thức; không đổi mã đã cấp. */
public enum Currency {
    VIN(1),
    XU(2);

    private final int code;

    Currency(int code) {
        this.code = code;
    }

    public int code() {
        return code;
    }

    public static Currency fromCode(int code) {
        for (Currency c : values()) {
            if (c.code == code) {
                return c;
            }
        }
        throw new IllegalArgumentException("unknown currency code " + code);
    }
}
