package bzn.journal;

/** Không liên lạc được CSDL journal hoặc lỗi SQL: kết quả của lệnh ghi là KHÔNG RÕ. */
public final class JournalUnavailableException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public JournalUnavailableException(Throwable cause) {
        super(cause);
    }
}
