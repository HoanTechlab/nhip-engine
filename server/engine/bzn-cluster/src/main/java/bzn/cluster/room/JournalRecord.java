package bzn.cluster.room;

import java.util.Arrays;
import java.util.Objects;
import java.util.UUID;

/** Bản ghi chờ ghi vào journal. */
public record JournalRecord(UUID recordId, short kind, byte[] payload) {

    public JournalRecord {
        payload = payload.clone();
    }

    @Override
    public byte[] payload() {
        return payload.clone();
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof JournalRecord r && kind == r.kind && recordId.equals(r.recordId)
                && Arrays.equals(payload, r.payload);
    }

    @Override
    public int hashCode() {
        return Objects.hash(recordId, kind, Arrays.hashCode(payload));
    }

    @Override
    public String toString() {
        return "JournalRecord[" + BetRoomCodec.describe(kind, payload) + "]";
    }
}
