package bzn.testkit.dst;

/** Bất biến bị vi phạm trong mô phỏng. */
public final class InvariantViolation extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public InvariantViolation(String message) {
        super(message, null, false, false);
    }
}
