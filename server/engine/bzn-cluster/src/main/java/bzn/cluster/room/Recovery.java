package bzn.cluster.room;

import bzn.journal.JournalEntry;
import bzn.journal.RoomHead;
import bzn.journal.Snapshot;
import java.util.List;

/**
 * Kết quả đọc lại để phục hồi: dòng room_head, ảnh chụp (có thể null) và các sự kiện sau ảnh chụp hoặc sau seq đã
 * biết. {@code failed} nghĩa là không đọc được (thử lại sau).
 */
public record Recovery(RoomHead head, Snapshot snapshot, List<JournalEntry> entries, boolean failed,
                       long observedAt, boolean resumeAfterDrain) {
    public Recovery(RoomHead head, Snapshot snapshot, List<JournalEntry> entries, boolean failed, long observedAt) {
        this(head, snapshot, entries, failed, observedAt, false);
    }

    public Recovery(RoomHead head, Snapshot snapshot, List<JournalEntry> entries, boolean failed) {
        this(head, snapshot, entries, failed, 0);
    }

    public static Recovery failure() {
        return new Recovery(null, null, List.of(), true);
    }
}
