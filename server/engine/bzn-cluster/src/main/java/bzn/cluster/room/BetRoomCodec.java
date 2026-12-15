package bzn.cluster.room;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;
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
    public static final short ROUND_WINDOW = 11;
    public static final short ROUND_RESULT = 12;
    public static final short SPIN_INTENT = 13;
    public static final short SPIN_RESOLVED = 14;


    static final byte VERSION = 1;
    private static final byte VARIABLE_SPIN = 2;
    private static final byte WINDOW_AND_RULES = 2;
    private static final byte VERSIONED_SPIN = 3;
    private static final byte PARAMETERIZED_SPIN = 4;
    private static final int LEGACY_VALUES = 5;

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
            if (i.selection() != 0 || i.betClosesAt() != 0) {
                out.writeInt(i.selection());
                out.writeLong(i.betClosesAt());
            }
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

    /** 01 01 phân biệt phòng đã xử lý hết tiền với phòng chỉ sẵn sàng trao chủ. */
    static JournalRecord drained(UUID recordId) {
        return new JournalRecord(recordId, HANDOFF_READY, write(out -> out.writeByte(1)));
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
        return read(payload, in -> {
            UUID transfer = uuid(in);
            UUID action = uuid(in);
            long round = in.readLong();
            long user = in.readLong();
            int currency = in.readInt();
            long amount = in.readLong();
            if (in.available() == 0) {
                return new BetIntent(transfer, action, round, user, currency, amount);
            }
            return new BetIntent(transfer, action, round, user, currency, amount, in.readInt(), in.readLong());
        });
    }

    /** Mã chuyển khoản trong một bản ghi kết quả của vé. */
    public static UUID readTransferId(byte[] payload) {
        return read(payload, BetRoomCodec::uuid);
    }

    /** Số ván trong BETS_LOCKED / ROUND_OPENED. */
    public static long readRound(byte[] payload) {
        return hasWindow(payload) ? readOpening(payload).round() : read(payload, DataInputStream::readLong);
    }

    static boolean hasWindow(byte[] payload) {
        return payload.length > 0 && payload[0] == WINDOW_AND_RULES;
    }

    static Window readOpening(byte[] payload) {
        return read(payload, WINDOW_AND_RULES, in -> new Window(in.readLong(), in.readLong(), in.readInt()));
    }

    static JournalRecord opened(UUID recordId, Window next) {
        return new JournalRecord(recordId, ROUND_OPENED, write(WINDOW_AND_RULES, out -> {
            out.writeLong(next.round());
            out.writeLong(next.closesAt());
            out.writeInt(next.rulesVersion());
        }));
    }

    static Payout readPayout(byte[] payload) {
        return read(payload, in -> new Payout(uuid(in), in.readLong()));
    }

    record Window(long round, long closesAt, int rulesVersion) {
    }

    private static final byte CANCELLED_RESULT = 3;

    record Result(long round, int value, long reopenAt, int rulesVersion, boolean cancelled) {
        Result(long round, int value, long reopenAt, int rulesVersion) {
            this(round, value, reopenAt, rulesVersion, false);
        }

        Result(long round, int value, long reopenAt) {
            this(round, value, reopenAt, 0);
        }
    }

    record ResolvedSpin(UUID transferId, SpinOutcome value) {
    }

    static JournalRecord window(UUID recordId, Window window) {
        return new JournalRecord(recordId, ROUND_WINDOW, write(out -> {
            out.writeLong(window.round());
            out.writeLong(window.closesAt());
            out.writeInt(window.rulesVersion());
        }));
    }

    static Window readWindow(byte[] payload) {
        return read(payload, in -> new Window(in.readLong(), in.readLong(), in.readInt()));
    }

    static JournalRecord result(UUID recordId, Result result) {
        byte format = result.cancelled() ? CANCELLED_RESULT : WINDOW_AND_RULES;
        return new JournalRecord(recordId, ROUND_RESULT, write(format, out -> {
            out.writeLong(result.round());
            out.writeInt(result.value());
            out.writeLong(result.reopenAt());
            out.writeInt(result.rulesVersion());
        }));
    }

    static Result readResult(byte[] payload) {
        if (payload.length > 0 && payload[0] == CANCELLED_RESULT) {
            return read(payload, CANCELLED_RESULT, in -> new Result(in.readLong(), in.readInt(), in.readLong(),
                    in.readInt(), true));
        }
        if (hasWindow(payload)) {
            return read(payload, WINDOW_AND_RULES, in -> new Result(in.readLong(), in.readInt(), in.readLong(),
                    in.readInt()));
        }
        return read(payload, in -> new Result(in.readLong(), in.readInt(), in.readLong()));
    }

    static JournalRecord spin(UUID recordId, SpinIntent spin) {
        if (!spin.parametersHash().isEmpty()) {
            return new JournalRecord(recordId, SPIN_INTENT, write(PARAMETERIZED_SPIN, out -> writeParameterizedSpin(out, spin)));
        }
        if (spin.rulesVersion() != 1) {
            return new JournalRecord(recordId, SPIN_INTENT, write(VERSIONED_SPIN, out -> writeVersionedSpin(out, spin)));
        }
        boolean legacy = legacyFormat(spin);
        return new JournalRecord(recordId, SPIN_INTENT,
                write(legacy ? VERSION : VARIABLE_SPIN, out -> writeSpin(out, spin, legacy)));
    }

    static boolean legacyFormat(SpinIntent spin) {
        var values = spin.draw().values();
        return values.size() == LEGACY_VALUES && values.stream().allMatch(n -> n >= 0 && n <= 255);
    }

    static void writeSpin(DataOutputStream out, SpinIntent spin, boolean legacy) throws IOException {
        uuid(out, spin.transferId());
        uuid(out, spin.actionId());
        out.writeLong(spin.userId());
        out.writeInt(spin.currency());
        out.writeLong(spin.amount());
        var draw = spin.draw();
        if (legacy) {
            for (int n : draw.values()) {
                out.writeByte(n);
            }
        } else {
            out.writeShort(draw.values().size());
            for (int n : draw.values()) {
                out.writeInt(n);
            }
        }
        out.writeLong(draw.payout());
        out.writeLong(draw.contribution());
        out.writeBoolean(draw.jackpot());
    }

    static SpinIntent readSpin(DataInputStream in, boolean legacy) throws IOException {
        UUID transfer = uuid(in);
        UUID action = uuid(in);
        long user = in.readLong();
        int currency = in.readInt();
        long amount = in.readLong();
        int count = legacy ? LEGACY_VALUES : in.readUnsignedShort();
        if (count > InstantRules.Draw.MAX_VALUES) {
            throw new IllegalStateException("Kích thước kết quả lượt không hợp lệ");
        }
        List<Integer> values = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            values.add(legacy ? in.readUnsignedByte() : in.readInt());
        }
        var draw = new InstantRules.Draw(values, in.readLong(), in.readLong(), in.readBoolean());
        return new SpinIntent(transfer, action, user, currency, amount, draw);
    }

    static void writeVersionedSpin(DataOutputStream out, SpinIntent spin) throws IOException {
        out.writeInt(spin.rulesVersion());
        writeSpin(out, spin, false);
    }

    static SpinIntent readVersionedSpin(DataInputStream in) throws IOException {
        int version = in.readInt();
        var i = readSpin(in, false);
        return new SpinIntent(i.transferId(), i.actionId(), i.userId(), i.currency(), i.amount(), i.draw(), version);
    }

    static void writeParameterizedSpin(DataOutputStream out, SpinIntent spin) throws IOException {
        writeVersionedSpin(out, spin);
        out.writeUTF(spin.parametersHash());
    }

    static SpinIntent readParameterizedSpin(DataInputStream in) throws IOException {
        var i = readVersionedSpin(in);
        return new SpinIntent(i.transferId(), i.actionId(), i.userId(), i.currency(), i.amount(),
                i.draw(), i.rulesVersion(), in.readUTF());
    }

    static SpinIntent readSpin(byte[] payload) {
        if (payload.length > 0 && payload[0] == PARAMETERIZED_SPIN) {
            return read(payload, PARAMETERIZED_SPIN, BetRoomCodec::readParameterizedSpin);
        }
        if (payload.length > 0 && payload[0] == VERSIONED_SPIN) {
            return read(payload, VERSIONED_SPIN, BetRoomCodec::readVersionedSpin);
        }
        boolean legacy = payload.length > 0 && payload[0] == VERSION;
        return read(payload, legacy ? VERSION : VARIABLE_SPIN, in -> readSpin(in, legacy));
    }

    static JournalRecord resolvedSpin(UUID recordId, UUID transferId, SpinOutcome result) {
        return new JournalRecord(recordId, SPIN_RESOLVED, write(out -> {
            uuid(out, transferId);
            writeSpinOutcome(out, result);
        }));
    }

    static void writeSpinOutcome(DataOutputStream out, SpinOutcome result) throws IOException {
        out.writeByte(result.status().ordinal());
        out.writeLong(result.jackpot());
    }

    static SpinOutcome readSpinOutcome(DataInputStream in) throws IOException {
        return new SpinOutcome(SpinOutcome.Status.values()[in.readUnsignedByte()], in.readLong());
    }

    static ResolvedSpin readResolvedSpin(byte[] payload) {
        return read(payload, in -> new ResolvedSpin(uuid(in), readSpinOutcome(in)));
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
            case ROUND_WINDOW -> "ROUND_WINDOW " + readWindow(payload);
            case ROUND_RESULT -> "ROUND_RESULT " + readResult(payload);
            case SPIN_INTENT -> "SPIN_INTENT " + readSpin(payload);
            case SPIN_RESOLVED -> "SPIN_RESOLVED " + readResolvedSpin(payload);
            case StateRoom.CHANGED -> "STATE_CHANGED";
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
