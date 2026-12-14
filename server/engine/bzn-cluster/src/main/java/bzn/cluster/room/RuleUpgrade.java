package bzn.cluster.room;

import bzn.journal.RoomLoad;
import java.util.UUID;

/** Chạy khi đã khoá cấu hình và dòng chủ phòng. Chỉ đọc, không gọi ví hoặc rút kết quả. */
public final class RuleUpgrade {
    static final short CHANGED = 16;

    private RuleUpgrade() { }

    public static JournalRecord prepare(RoomLoad load, GameRules rules, int previous, UUID record) {
        if (rules == null || previous <= 0 || rules.version() <= previous) {
            throw new IllegalStateException("Cần tăng phiên bản luật");
        }
        var state = rules instanceof StateRules custom ? new StateRoom(custom, null) : null;
        var ledger = new BetLedger();
        long seq = 0;
        if (load.snapshot() != null) {
            seq = load.snapshot().seq();
            byte[] bytes = ReceiptArchive.unwrap(load.snapshot().state());
            if (state != null) {
                state.restore(bytes, seq);
            } else {
                ledger = BetLedger.decode(bytes);
            }
        }
        for (var e : load.entries()) {
            if (e.seq() != ++seq || e.epoch() > load.head().ownerEpoch()) {
                throw new IllegalStateException("Nhật ký không liên tục");
            }
            if (state != null) {
                state.apply(e);
            } else {
                ledger.apply(e);
            }
        }
        if (seq != load.head().lastSeq()) {
            throw new IllegalStateException("Thiếu phần cuối nhật ký");
        }
        if (state != null) {
            state.verifyView();
        } else {
            ledger.checkUpgrade(previous, rules instanceof RoundRules);
        }
        return new JournalRecord(record, CHANGED, BetRoomCodec.write(out -> {
            out.writeInt(previous);
            out.writeInt(rules.version());
            out.writeBoolean(rules instanceof RoundRules);
        }));
    }

    static int target(byte[] payload, BetLedger ledger) {
        return BetRoomCodec.read(payload, in -> {
            int previous = in.readInt();
            int next = in.readInt();
            boolean round = in.readBoolean();
            if (previous <= 0 || next <= previous || round && ledger == null) {
                throw new IllegalStateException("Bản ghi nâng luật không hợp lệ");
            }
            if (ledger != null) {
                ledger.upgrade(previous, round);
            }
            return next;
        });
    }
}
