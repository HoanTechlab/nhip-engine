package bzn.journal;

/** PostgreSQL rolled back a new bet under the regional replication policy. */
public final class JournalAdmissionException extends RuntimeException {

    private static final long serialVersionUID = 1L;
    private final boolean rateLimited;

    JournalAdmissionException(boolean rateLimited, Throwable cause) {
        super(cause);
        this.rateLimited = rateLimited;
    }

    public boolean rateLimited() {
        return rateLimited;
    }
}
