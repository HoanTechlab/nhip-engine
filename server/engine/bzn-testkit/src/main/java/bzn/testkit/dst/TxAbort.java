package bzn.testkit.dst;

/** Huỷ transaction trong {@link SimDb}; không ghi gì. */
public final class TxAbort extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public TxAbort(String reason) {
        super(reason, null, false, false);
    }
}
