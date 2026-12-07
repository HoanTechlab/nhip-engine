package bzn.cluster.room;

/** Trạng thái ví trả về cho một quyết định chốt hoặc bù tiền thắng sau khi khoản giữ hết hạn. */
public enum SettlementOutcome {
    FINISHED, EXPIRED, UNKNOWN, REJECTED
}
