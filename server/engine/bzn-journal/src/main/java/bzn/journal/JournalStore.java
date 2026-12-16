package bzn.journal;

import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.UUID;

/**
 * Lưu trữ journal có rào (ADR-0004, ADR-0005). Mọi phương thức là lời gọi chặn tới CSDL; runtime gọi chúng trên luồng
 * ảo, không gọi từ actor. Ngoại lệ {@link java.io.UncheckedIOException} hoặc lỗi SQL nghĩa là KHÔNG RÕ kết quả.
 */
public interface JournalStore {

    /** Kho không hỗ trợ phải giữ nguyên ảnh đầy đủ. */
    default ReceiptStore receipts() {
        return null;
    }

    record Write(UUID recordId, short kind, byte[] payload) {}

    /** Chỉ bật khi có thể ghi trọn lô hoặc hủy toàn bộ trong một giao dịch. */
    default int appendLimit() { return 1; }

    default OptionalLong appendBatch(long roomId, long epoch, long expectedSeq, List<Write> rows) {
        throw new UnsupportedOperationException();
    }

    void createRoom(long roomId);

    /** Rào: tăng thế hệ nếu thế hệ hiện tại là {@code seenEpoch}. Rỗng nghĩa là node khác đã giành trước. */
    OptionalLong fence(long roomId, String node, long seenEpoch);

    Optional<RoomHead> head(long roomId);

    record AccessKey(long roomId, long user, long issuedMs) {}

    /** Kết quả cùng thứ tự, kể cả người chơi trùng mã nhưng khác phiên và phòng chưa tồn tại. */
    default List<Access> accesses(List<AccessKey> keys) {
        return keys.stream().map(k -> access(k.roomId(), k.user(), k.issuedMs())).toList();
    }

    record Access(Optional<RoomHead> owner, boolean permitted, boolean accepting, UUID membership) {
        public Access(Optional<RoomHead> owner, boolean permitted, boolean accepting) {
            this(owner, permitted, accepting, null);
        }
    }

    /** Kho mô phỏng không có bảng quyền. Kho thật kiểm cùng lần tra chủ. */
    default Access access(long roomId, long user, long issuedMs) {
        return new Access(head(roomId), true, true);
    }

    /**
     * Ghi một sự kiện. Rỗng nghĩa là đã mất quyền ghi hoặc lệch seq.
     * @throws JournalAdmissionException cổng dự phòng từ chối ý định giữ tiền mới
     */
    OptionalLong append(long roomId, long epoch, long expectedSeq, UUID recordId, short kind, byte[] payload);

    /**
     * Đọc để phục hồi trong MỘT transaction (REPEATABLE READ): head; nếu {@code afterSeq == 0} thì thêm ảnh chụp mới
     * nhất và journal sau ảnh chụp; nếu không thì journal sau {@code afterSeq}. Rỗng nếu phòng chưa có.
     */
    Optional<RoomLoad> load(long roomId, long afterSeq);

    /** Trả phòng sau khi trao: owner_node = NULL, giữ thế hệ. False nếu không còn là chủ đúng thế hệ. */
    boolean release(long roomId, String node, long epoch);

    /** Các sự kiện có seq > {@code afterSeq}, theo thứ tự seq. */
    List<JournalEntry> readAfter(long roomId, long afterSeq);

    void saveSnapshot(long roomId, Snapshot snapshot);

    /** Ảnh chụp mới nhất có seq ≤ {@code maxSeq}. */
    Optional<Snapshot> latestSnapshot(long roomId, long maxSeq);

    /** Gia hạn lease của node (đồng hồ DB). */
    void renewNode(String node, String cell, int ttlMillis);

    List<String> liveNodes(String cell);

    /** Phòng cần nhận (chưa có chủ, chủ hết lease, hoặc chủ là chính {@code node}), kèm thế hệ hiện tại. */
    List<RoomHead> roomsToClaim(String node);

    record ClaimPlan(List<RoomHead> candidates, Set<Long> draining) {}

    default ClaimPlan claimPlan(String node) {
        return new ClaimPlan(roomsToClaim(node), Set.of());
    }

    /**
     * Ghi nhận phòng bị cô lập (E1) ở thế hệ {@code epoch} của {@code node}. Chỉ ghi khi node vẫn là chủ đúng thế hệ đó;
     * {@code epoch == 0} (lỗi trước khi rào xong) nghĩa là thế hệ hiện tại nếu node đang là chủ. Mỗi thế hệ một bản
     * ghi. Bản cài không có bảng giám sát có thể bỏ qua.
     */
    default void recordFault(long roomId, long epoch, String node, String stage, String detail) {
    }
}
