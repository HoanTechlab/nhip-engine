package bzn.journal;

/** Dòng {@code room_head}: ai đang có quyền ghi (thế hệ) và seq cuối đã ghi. */
public record RoomHead(long roomId, String ownerNode, long ownerEpoch, long lastSeq) {
}
