package bzn.wallet.api;

/** Trạng thái của một chuyển khoản trong sổ chống trùng. Trạng thái kết thúc không đổi lại. */
public enum TxState {
    PENDING, POSTED, VOIDED, REJECTED, EXPIRED, CANCELLED, COMMITTED;

    /** Mã trong CSDL (1..7). */
    public static TxState ofCode(int code) {
        return values()[code - 1];
    }

    public int code() {
        return ordinal() + 1;
    }
}
