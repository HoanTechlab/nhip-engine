package bzn.journal;

import java.util.Arrays;
import java.util.Objects;
import java.util.UUID;

/** Biên nhận bất biến. Chỉ bộ xử lý phòng diễn giải mã loại và kết quả nhị phân. */
public record StoredReceipt(UUID actionId, long userId, UUID transferId, short kind, long intentSeq,
                            byte[] inputHash, byte[] reply) {
    public StoredReceipt {
        Objects.requireNonNull(actionId);
        if (inputHash.length != 32 || userId <= 0 || intentSeq <= 0) {
            throw new IllegalArgumentException("Biên nhận không hợp lệ");
        }
        inputHash = inputHash.clone();
        reply = reply.clone();
    }

    @Override public byte[] inputHash() { return inputHash.clone(); }
    @Override public byte[] reply() { return reply.clone(); }

    @Override
    public boolean equals(Object value) {
        return value instanceof StoredReceipt r && actionId.equals(r.actionId) && userId == r.userId
                && Objects.equals(transferId, r.transferId) && kind == r.kind && intentSeq == r.intentSeq
                && Arrays.equals(inputHash, r.inputHash) && Arrays.equals(reply, r.reply);
    }

    @Override
    public int hashCode() {
        return Objects.hash(actionId, userId, transferId, kind, intentSeq, Arrays.hashCode(inputHash),
                Arrays.hashCode(reply));
    }
}
