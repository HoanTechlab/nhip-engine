package bzn.journal;

import java.util.List;

/**
 * Kết quả đọc để phục hồi, lấy trong một transaction: dòng room_head, ảnh chụp mới nhất (có thể null) và các sự kiện
 * sau ảnh chụp (hoặc sau seq đã biết), theo thứ tự seq.
 */
public record RoomLoad(RoomHead head, Snapshot snapshot, List<JournalEntry> entries, long observedAt,
                       boolean resumeAfterDrain) {
    public RoomLoad(RoomHead head, Snapshot snapshot, List<JournalEntry> entries, long observedAt) {
        this(head, snapshot, entries, observedAt, false);
    }

    public RoomLoad(RoomHead head, Snapshot snapshot, List<JournalEntry> entries) {
        this(head, snapshot, entries, 0);
    }

    public RoomLoad {
        entries = List.copyOf(entries);
    }
}
