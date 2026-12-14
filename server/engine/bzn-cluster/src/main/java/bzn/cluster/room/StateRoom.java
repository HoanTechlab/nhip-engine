package bzn.cluster.room;

import bzn.journal.JournalEntry;
import bzn.journal.StoredReceipt;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Phòng lệnh tùy chỉnh. Chỉ công bố trạng thái và trả kết quả khi journal đã xác nhận. */
final class StateRoom {
    static final short CHANGED = 15;
    private static final byte SNAPSHOT_VERSION = 0x53;
    static final int MAX_BYTES = 32 * 1024;
    static final int MAX_RECEIPTS = 64;

    private final StateRules rules;
    private final RoomIo io;
    private final List<Object> waiters = new ArrayList<>();
    private final LinkedHashMap<UUID, Receipt> receipts = new LinkedHashMap<>();
    private byte[] state;
    private byte[] view;
    private long version;
    private Command pending;

    private record Command(UUID actionId, long user, long expectedVersion, int command, byte[] hash) {
        boolean matches(Command other) {
            return user == other.user && expectedVersion == other.expectedVersion && command == other.command
                    && Arrays.equals(hash, other.hash);
        }
    }

    private record Receipt(Command request, long version, byte[] reply) {
    }

    StateRoom(StateRules rules, RoomIo io) {
        this.rules = rules;
        this.io = io;
        state = copy(rules.initialState());
        view = copy(rules.view(state.clone()));
    }

    long version() {
        return version;
    }

    byte[] view() {
        return view.clone();
    }

    byte[] individual(long user) {
        if (!(rules instanceof StateRules.PlayerView player) || user <= 0) {
            throw new IllegalArgumentException("Thiếu quyền đọc trạng thái riêng");
        }
        return copy(player.forPlayer(state.clone(), user));
    }

    boolean privateView() {
        return rules instanceof StateRules.PlayerView;
    }

    JournalRecord prepare(UUID recordId, UUID actionId, long user, long expectedVersion, int command, byte[] data,
                          Object target) {
        if (command <= 0 || expectedVersion < 0 || data.length > MAX_BYTES) {
            reject(target, RoomHost.CommandStatus.INVALID);
            return null;
        }
        var request = new Command(actionId, user, expectedVersion, command, ReceiptCodec.hash(data));
        var previous = receipts.get(actionId);
        if (previous != null) {
            if (previous.request().matches(request)) {
                reply(target, previous);
            } else {
                reject(target, RoomHost.CommandStatus.MISMATCH);
            }
            return null;
        }
        // Sau khi hết cửa sổ biên nhận, phiên bản gốc vẫn chặn việc áp lại một lệnh cũ.
        if (expectedVersion != version) {
            reject(target, RoomHost.CommandStatus.STALE);
            return null;
        }
        if (receipts.size() >= MAX_RECEIPTS && io.receipts() != null) {
            reject(target, RoomHost.CommandStatus.BUSY);
            return null;
        }
        if (pending != null) {
            if (!pending.actionId().equals(actionId) || waiters.size() >= RoomHost.MAX_WAITERS) {
                reject(target, RoomHost.CommandStatus.BUSY);
            } else if (!pending.matches(request)) {
                reject(target, RoomHost.CommandStatus.MISMATCH);
            } else {
                waiters.add(target);
            }
            return null;
        }
        try {
            var next = rules.apply(state.clone(), user, command, data.clone());
            byte[] nextState = copy(next.state());
            byte[] nextView = copy(rules.view(nextState.clone()));
            byte[] nextReply = copy(next.reply());
            var entry = new JournalRecord(recordId, CHANGED, BetRoomCodec.write(out -> {
                out.writeInt(rules.version());
                writeBytes(out, nextState);
                writeBytes(out, nextView);
                writeReceipt(out, request, nextReply);
            }));
            pending = request;
            waiters.add(target);
            return entry;
        } catch (IllegalArgumentException invalid) {
            reject(target, RoomHost.CommandStatus.INVALID);
            return null;
        }
    }

    void apply(JournalEntry entry) {
        if (entry.kind() == BetRoomCodec.HANDOFF_READY) {
            return;
        }
        if (entry.kind() == RuleUpgrade.CHANGED) {
            if (!rules.readsVersion(RuleUpgrade.target(entry.payload(), null))) {
                throw new IllegalStateException("Luật không đọc được phiên bản đã nâng");
            }
            return;
        }
        if (entry.kind() != CHANGED) {
            throw new IllegalStateException("Bản ghi không thuộc phòng trạng thái");
        }
        BetRoomCodec.read(entry.payload(), in -> {
            verifyVersion(in);
            byte[] nextState = readBytes(in);
            byte[] nextView = readBytes(in);
            Receipt receipt = readReceipt(in, entry.seq());
            if (receipt.request().expectedVersion() != version || receipts.containsKey(receipt.request().actionId())) {
                throw new IllegalStateException("Lệnh đã ghi không khớp phiên bản phòng");
            }
            receipts.put(receipt.request().actionId(), receipt);
            if ((io == null || io.receipts() == null) && receipts.size() > MAX_RECEIPTS) {
                receipts.pollFirstEntry();
            }
            state = nextState;
            view = nextView;
            version = entry.seq();
            return null;
        });
    }

    void verifyView() {
        if (!Arrays.equals(view, copy(rules.view(state.clone())))) {
            throw new IllegalStateException("Luật mới diễn giải khác trạng thái đã ghi");
        }
    }

    boolean known(UUID action) {
        return receipts.containsKey(action) || pending != null && pending.actionId().equals(action);
    }

    int receiptCount() {
        return receipts.size();
    }

    List<StoredReceipt> terminalReceipts(int limit) {
        // Luôn giữ phiên bản cuối để kiểm tra tính liên tục khi khôi phục.
        return receipts.values().stream().limit(Math.min(limit, Math.max(0, receipts.size() - 1))).map(r -> {
            var cmd = r.request();
            return new StoredReceipt(cmd.actionId(), cmd.user(), null, CHANGED, r.version(),
                    ReceiptCodec.commandHash(cmd.user(), cmd.expectedVersion(), cmd.command(), cmd.hash()), r.reply());
        }).toList();
    }

    void forget(StoredReceipt row) {
        receipts.remove(row.actionId());
    }

    void complete(boolean committed) {
        var current = pending;
        pending = null;
        var targets = List.copyOf(waiters);
        waiters.clear();
        for (var target : targets) {
            if (committed) {
                reply(target, receipts.get(current.actionId()));
            } else {
                reject(target, RoomHost.CommandStatus.MOVED);
            }
        }
    }

    /** Bỏ lệnh đang chờ ghi (phòng bị cô lập): trả {@code status}, không kết luận gì về lệnh. */
    void abandon(RoomHost.CommandStatus status) {
        pending = null;
        var targets = List.copyOf(waiters);
        waiters.clear();
        targets.forEach(target -> reject(target, status));
    }

    private void reject(Object target, RoomHost.CommandStatus status) {
        io.reply(target, new RoomHost.CommandReply(status, version, new byte[0]));
    }

    private void reply(Object target, Receipt receipt) {
        io.reply(target, new RoomHost.CommandReply(RoomHost.CommandStatus.COMMITTED, receipt.version(), receipt.reply().clone()));
    }

    byte[] snapshot() {
        if (receipts.size() > MAX_RECEIPTS) {
            throw new IllegalStateException("Chưa lưu hết biên nhận phục hồi");
        }
        return BetRoomCodec.write(SNAPSHOT_VERSION, out -> {
            out.writeInt(rules.version());
            out.writeLong(version);
            writeBytes(out, state);
            writeBytes(out, view);
            out.writeByte(receipts.size());
            for (var receipt : receipts.values()) {
                out.writeLong(receipt.version());
                writeReceipt(out, receipt.request(), receipt.reply());
            }
        });
    }

    void restore(byte[] snapshot, long snapshotSeq) {
        BetRoomCodec.read(snapshot, SNAPSHOT_VERSION, in -> {
            verifyVersion(in);
            version = in.readLong();
            if (version < 0 || version > snapshotSeq) {
                throw new IllegalStateException("Phiên bản ảnh chụp vượt journal");
            }
            state = readBytes(in);
            view = readBytes(in);
            receipts.clear();
            int count = in.readUnsignedByte();
            if (count > MAX_RECEIPTS || (count == 0) != (version == 0)) {
                throw new IllegalStateException("Số biên nhận không hợp lệ");
            }
            long previous = 0;
            for (int i = 0; i < count; i++) {
                Receipt receipt = readReceipt(in, in.readLong());
                long expected = receipt.request().expectedVersion();
                if (expected < 0 || expected >= receipt.version() || (i > 0 && expected != previous)
                        || receipts.putIfAbsent(receipt.request().actionId(), receipt) != null) {
                    throw new IllegalStateException("Chuỗi biên nhận không hợp lệ");
                }
                previous = receipt.version();
            }
            if (previous != version) {
                throw new IllegalStateException("Biên nhận cuối không khớp phiên bản phòng");
            }
            return null;
        });
    }

    private void verifyVersion(DataInputStream in) throws IOException {
        if (!rules.readsVersion(in.readInt())) {
            throw new IllegalStateException("Sai phiên bản module của phòng");
        }
    }

    private static void writeReceipt(DataOutputStream out, Command cmd, byte[] reply) throws IOException {
        BetRoomCodec.uuid(out, cmd.actionId());
        out.writeLong(cmd.user());
        out.writeLong(cmd.expectedVersion());
        out.writeInt(cmd.command());
        out.write(cmd.hash());
        writeBytes(out, reply);
    }

    private static Receipt readReceipt(DataInputStream in, long seq) throws IOException {
        var cmd = new Command(BetRoomCodec.uuid(in), in.readLong(), in.readLong(), in.readInt(), in.readNBytes(32));
        return new Receipt(cmd, seq, readBytes(in));
    }

    private static byte[] copy(byte[] bytes) {
        if (Objects.requireNonNull(bytes).length > MAX_BYTES) {
            throw new IllegalArgumentException("Dữ liệu phòng vượt 32 KiB");
        }
        return bytes.clone();
    }

    private static void writeBytes(DataOutputStream out, byte[] bytes) throws IOException {
        out.writeShort(bytes.length);
        out.write(bytes);
    }

    private static byte[] readBytes(DataInputStream in) throws IOException {
        int length = in.readUnsignedShort();
        if (length > MAX_BYTES) {
            throw new IllegalStateException("Độ dài bản ghi phòng vượt giới hạn");
        }
        byte[] result = new byte[length];
        in.readFully(result);
        return result;
    }
}
