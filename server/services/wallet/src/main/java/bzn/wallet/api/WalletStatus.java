package bzn.wallet.api;

/** Kết quả một lệnh ví. Chỉ {@link #OUTCOME_UNKNOWN} là "không rõ": gửi lại cùng mã để biết. */
public enum WalletStatus {
    OK,
    /**
     * Mã đã có: trả kết quả cũ kèm {@code state}, không thực hiện lần hai. Với cancel trên khoản đã kết thúc khác POSTED
     * (huỷ, từ chối, hết hạn, bia mộ) đây là "OK, không làm gì" của ADR-0008.
     */
    DUPLICATE,
    INSUFFICIENT_FUNDS,
    /** Cùng mã (chuyển khoản hoặc actionId), khác nội dung. */
    MISMATCH,
    NOT_FOUND,
    /** cancel cho khoản đã chốt: theo luật journal không được xảy ra; bên gọi phải báo động. */
    ALREADY_POSTED,
    /** settle cho khoản không còn đang giữ (hết hạn, đã huỷ, bị từ chối): xem {@code state}. */
    NOT_PENDING,
    NO_ACCOUNT,
    TX_EXPIRED,
    ACTION_EXPIRED,
    /** Node này không còn là chủ phân vùng (đã bị rào): gửi tới chủ mới. */
    NOT_OWNER,
    OUTCOME_UNKNOWN,
    INVALID,
    /** Chưa nhận lần gửi này. Lần trước cùng mã có thể đã ghi, luôn thử lại đúng mã. */
    OVERLOADED
}
