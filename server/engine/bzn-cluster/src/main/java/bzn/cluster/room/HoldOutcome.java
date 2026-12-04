package bzn.cluster.room;

/** Kết quả gọi ví giữ tạm: đã giữ, bị từ chối (ví dụ không đủ tiền), hoặc không rõ (hết giờ chờ, mất phản hồi). */
public enum HoldOutcome {
    HELD,
    REJECTED,
    UNKNOWN
}
