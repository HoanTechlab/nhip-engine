package bzn.journal;

import java.util.Arrays;
import java.util.Objects;
import java.util.UUID;

/**
 * Một sự kiện đã ghi trong journal của phòng.
 *
 * @param seq       số thứ tự trong phòng (liền mạch từ 1)
 * @param epoch     thế hệ chủ đã ghi sự kiện
 * @param recordId  mã duy nhất của bản ghi (UUIDv7), để nhận ra bản ghi của chính mình sau một lần ghi không rõ kết quả
 * @param kind      loại sự kiện do game/archetype định nghĩa
 * @param payload   nội dung đã mã hoá
 */
public record JournalEntry(long seq, long epoch, UUID recordId, short kind, byte[] payload) {

    public JournalEntry {
        Objects.requireNonNull(recordId, "recordId");
        payload = payload.clone();
    }

    @Override
    public byte[] payload() {
        return payload.clone();
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof JournalEntry e && seq == e.seq && epoch == e.epoch && kind == e.kind
                && recordId.equals(e.recordId) && Arrays.equals(payload, e.payload);
    }

    @Override
    public int hashCode() {
        return Objects.hash(seq, epoch, recordId, kind, Arrays.hashCode(payload));
    }

    @Override
    public String toString() {
        return "JournalEntry[seq=" + seq + ", epoch=" + epoch + ", kind=" + kind + ", recordId=" + recordId + "]";
    }
}
