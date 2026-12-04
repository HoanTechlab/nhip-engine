package bzn.cluster.room;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.UUID;

/** Mã hoá bản ghi journal của phòng cược thử nghiệm (S1). Định dạng nhị phân cố định, có số phiên bản. */
public final class BetRoomCodec {

    public static final short BET_INTENT = 1;
    public static final short BET_HELD = 2;
    public static final short BET_REJECTED = 3;
    public static final short HANDOFF_READY = 4;
    /** Khoá cược của ván; mọi ý định chưa giữ được tiền chuyển sang "đang loại" (quyết định huỷ). */
    public static final short BETS_LOCKED = 5;
    /** Ví đã xác nhận huỷ một vé bị loại. */
    public static final short BET_EXCLUDED = 6;
    public static final short ROUND_OPENED = 7;

    private static final byte VERSION = 1;

    private BetRoomCodec() {
    }

    public static JournalRecord intent(UUID recordId, BetIntent i) {
        return new JournalRecord(recordId, BET_INTENT, write(out -> {
            uuid(out, i.transferId());
            uuid(out, i.actionId());
            out.writeLong(i.round());
            out.writeLong(i.userId());
            out.writeInt(i.currency());
            out.writeLong(i.amount());
        }));
    }

    public static JournalRecord held(UUID recordId, UUID transferId) {
        return new JournalRecord(recordId, BET_HELD, write(out -> uuid(out, transferId)));
    }

    public static JournalRecord rejected(UUID recordId, UUID transferId) {
        return new JournalRecord(recordId, BET_REJECTED, write(out -> uuid(out, transferId)));
    }

    public static JournalRecord excluded(UUID recordId, UUID transferId) {
        return new JournalRecord(recordId, BET_EXCLUDED, write(out -> uuid(out, transferId)));
    }

    public static JournalRecord locked(UUID recordId, long round) {
        return new JournalRecord(recordId, BETS_LOCKED, write(out -> out.writeLong(round)));
    }

    public static JournalRecord opened(UUID recordId, long round) {
        return new JournalRecord(recordId, ROUND_OPENED, write(out -> out.writeLong(round)));
    }

    public static JournalRecord handoffReady(UUID recordId) {
        return new JournalRecord(recordId, HANDOFF_READY, write(out -> { }));
    }

    public static BetIntent readIntent(byte[] payload) {
        return read(payload, in -> new BetIntent(uuid(in), uuid(in), in.readLong(), in.readLong(), in.readInt(),
                in.readLong()));
    }

    /** Mã chuyển khoản trong BET_HELD / BET_REJECTED / BET_EXCLUDED. */
    public static UUID readTransferId(byte[] payload) {
        return read(payload, BetRoomCodec::uuid);
    }

    /** Số ván trong BETS_LOCKED / ROUND_OPENED. */
    public static long readRound(byte[] payload) {
        return read(payload, DataInputStream::readLong);
    }

    public static String describe(short kind, byte[] payload) {
        return switch (kind) {
            case BET_INTENT -> "BET_INTENT " + readIntent(payload);
            case BET_HELD -> "BET_HELD " + readTransferId(payload);
            case BET_REJECTED -> "BET_REJECTED " + readTransferId(payload);
            case BET_EXCLUDED -> "BET_EXCLUDED " + readTransferId(payload);
            case BETS_LOCKED -> "BETS_LOCKED " + readRound(payload);
            case ROUND_OPENED -> "ROUND_OPENED " + readRound(payload);
            case HANDOFF_READY -> "HANDOFF_READY";
            default -> "kind " + kind;
        };
    }

    @FunctionalInterface
    interface Writer {
        void write(DataOutputStream out) throws IOException;
    }

    @FunctionalInterface
    interface Reader<T> {
        T read(DataInputStream in) throws IOException;
    }

    static byte[] write(Writer w) {
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            DataOutputStream out = new DataOutputStream(bytes);
            out.writeByte(VERSION);
            w.write(out);
            out.flush();
            return bytes.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static <T> T read(byte[] payload, Reader<T> r) {
        try {
            DataInputStream in = new DataInputStream(new ByteArrayInputStream(payload));
            byte v = in.readByte();
            if (v != VERSION) {
                throw new IllegalStateException("unsupported record version " + v);
            }
            return r.read(in);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static void uuid(DataOutputStream out, UUID id) throws IOException {
        out.writeLong(id.getMostSignificantBits());
        out.writeLong(id.getLeastSignificantBits());
    }

    static UUID uuid(DataInputStream in) throws IOException {
        return new UUID(in.readLong(), in.readLong());
    }
}
