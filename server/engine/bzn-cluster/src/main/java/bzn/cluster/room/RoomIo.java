package bzn.cluster.room;

import bzn.journal.Snapshot;

/**
 * Cổng I/O của {@link RoomHost}. Mọi lời gọi là bất đồng bộ; kết quả phải được đưa lại vào hộp thư của chính phòng
 * (gọi {@code host.onXxx(...)} trên luồng của actor), không bao giờ gọi đồng thời với actor. Bản cài biết node của
 * mình (dùng khi rào và trả phòng).
 */
public interface RoomIo {

    /** Chỉ rút gọn khi có kho biên nhận bền. */
    default ReceiptIo receipts() {
        return null;
    }

    /** Rào → {@link RoomHost#onFenced}. Không rõ kết quả thì báo rỗng (node sẽ thử giành lại sau). */
    void fence(long roomId, long seenEpoch);

    /**
     * Đọc trong MỘT transaction: room_head, (nếu {@code afterSeq == 0}) ảnh chụp mới nhất, và journal sau đó
     * → {@link RoomHost#onRecovered}.
     */
    void recover(long roomId, long afterSeq);

    /** Ghi một bản ghi có rào → {@link RoomHost#onAppended}. */
    void append(long roomId, long epoch, long expectedSeq, JournalRecord record);

    default int appendLimit() { return 1; }

    /** Callback báo số thứ tự cuối cùng, hoặc thất bại cho cả lô. */
    default void appendBatch(long roomId, long epoch, long expectedSeq, java.util.List<JournalRecord> records) {
        throw new UnsupportedOperationException();
    }

    /** Gọi ví giữ tiền cho một ý định ĐÃ ghi journal → {@link RoomHost#onHoldResult}. */
    void hold(Journaled<BetIntent> intent);

    /** Gọi ví huỷ ({@code cancel(transferId)}) theo quyết định ĐÃ ghi journal → {@link RoomHost#onCancelResult}. */
    void cancel(Journaled<ExcludeDecision> decision);

    /** Chốt hoặc bù tiền theo quyết định đã ghi → {@link RoomHost#onSettlementResult}. */
    default void settle(Journaled<SettlementDecision> decision) {
        throw new UnsupportedOperationException("settlement not supported by this room I/O");
    }

    default void spin(Journaled<SpinIntent> intent) {
        throw new UnsupportedOperationException("spin not supported by this room I/O");
    }

    default void roundChanged(RoomHost host) {
    }

    /** Lỗi trình bày không làm hỏng trạng thái đã ghi. Giới hạn báo lỗi chung cho cả ảnh chụp và sự kiện. */
    default void presentationFailed(long roomId, String stage, RuntimeException cause) {
    }

    /** Thông báo trạng thái đã ghi. Giữ callback cũ cho các cổng I/O đã triển khai. */
    default void stateChanged(RoomHost host) {
        roundChanged(host);
    }

    /** Lưu ảnh chụp → {@link RoomHost#onSnapshotSaved}. */
    void saveSnapshot(long roomId, Snapshot snapshot);

    /** Trả phòng sau khi trao (owner_node = NULL, giữ thế hệ) → {@link RoomHost#onReleased}. */
    void release(long roomId, long epoch);

    /** Trả lời người gửi lệnh. */
    void reply(Object replyTo, RoomHost.Reply reply);

    /** Hẹn giờ; {@code action} chạy trên luồng của actor. */
    void later(long delayMillis, Runnable action);

    /** Phòng đã dừng (mất quyền, trao xong, hoặc node tự dừng). */
    void stopped(long roomId, RoomHost.Phase reason);

    /**
     * Phòng bị cô lập vì lỗi bất ngờ (E1) ở bước {@code stage}, thế hệ {@code epoch} (0 nếu chưa rào xong). Bản cài báo
     * động và ghi lại để giám sát. Phòng vẫn giữ quyền chủ; KHÔNG gọi {@link #stopped}.
     */
    default void faulted(long roomId, long epoch, String stage, Throwable cause) {
    }

    /** Luật ném lỗi bất ngờ khi xét đầu vào của một lệnh: chỉ lệnh đó bị từ chối, phòng vẫn phục vụ. */
    default void ruleRejected(long roomId, String stage, RuntimeException cause) {
    }
}
