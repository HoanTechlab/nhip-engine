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
    public static final short SETTLEMENT = 8;
    public static final short BET_EXPIRED = 9;
    public static final short BET_SETTLED = 10;

    static final byte VERSION = 1;

    record Payout(UUID transferId, long amount) {
    }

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

    static JournalRecord settlement(UUID recordId, UUID transferId, long payout) {
        return new JournalRecord(recordId, SETTLEMENT, write(out -> {
            uuid(out, transferId);
            out.writeLong(payout);
        }));
    }

    static JournalRecord expired(UUID recordId, UUID transferId) {
        return new JournalRecord(recordId, BET_EXPIRED, write(out -> uuid(out, transferId)));
    }

    static JournalRecord settled(UUID recordId, UUID transferId) {
        return new JournalRecord(recordId, BET_SETTLED, write(out -> uuid(out, transferId)));
    }

    public static BetIntent readIntent(byte[] payload) {
        return read(payload, in -> new BetIntent(uuid(in), uuid(in), in.readLong(), in.readLong(), in.readInt(),
                in.readLong()));
    }

    /** Mã chuyển khoản trong một bản ghi kết quả của vé. */
    public static UUID readTransferId(byte[] payload) {
        return read(payload, BetRoomCodec::uuid);
    }

    /** Số ván trong BETS_LOCKED / ROUND_OPENED. */
    public static long readRound(byte[] payload) {
        return read(payload, DataInputStream::readLong);
    }

    static Payout readPayout(byte[] payload) {
        return read(payload, in -> new Payout(uuid(in), in.readLong()));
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
            case SETTLEMENT -> "SETTLEMENT " + readPayout(payload);
            case BET_EXPIRED -> "BET_EXPIRED " + readTransferId(payload);
            case BET_SETTLED -> "BET_SETTLED " + readTransferId(payload);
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
        return write(VERSION, w);
    }

    static byte[] write(byte version, Writer w) {
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            DataOutputStream out = new DataOutputStream(bytes);
            out.writeByte(version);
            w.write(out);
            out.flush();
            return bytes.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static <T> T read(byte[] payload, Reader<T> r) {
        return read(payload, VERSION, r);
    }

    static <T> T read(byte[] payload, byte version, Reader<T> r) {
        try {
            DataInputStream in = new DataInputStream(new ByteArrayInputStream(payload));
            byte v = in.readByte();
        if (v != version) {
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
