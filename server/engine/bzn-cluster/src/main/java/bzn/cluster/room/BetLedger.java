package bzn.cluster.room;

import bzn.journal.JournalEntry;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Trạng thái phòng cược thử nghiệm, dựng lại được hoàn toàn từ journal (hoặc ảnh chụp + journal). Hàm {@link #apply}
 * là luật duy nhất: chủ phòng, phục hồi và bộ kiểm DST cùng dùng. Vi phạm luật (ý định thứ hai cho một actionId,
 * kết quả thứ hai cho một vé, ý định khi ván đã khoá...) ném {@link IllegalStateException}.
 */
public final class BetLedger {

    private static final byte SNAPSHOT_WITH_SETTLEMENTS = 2;

    public enum Status {
        INTENT, HELD, REJECTED, EXCLUDING, EXCLUDED;

        public boolean resolved() {
            return this == HELD || this == REJECTED || this == EXCLUDED;
        }
    }

    /** Một vé. {@code decisionSeq/decisionEpoch}: vị trí BETS_LOCKED đã quyết định loại vé (0 nếu chưa). */
    public record Bet(BetIntent intent, long intentSeq, long intentEpoch, Status status, long decisionSeq,
                      long decisionEpoch) {

        Bet with(Status s) {
            return new Bet(intent, intentSeq, intentEpoch, s, decisionSeq, decisionEpoch);
        }
    }

    public enum SettlementStage { POSTING, COMPENSATING, FINISHED }

    public record Settlement(long payout, SettlementStage stage, long seq, long epoch) {
    }

    private final Map<UUID, Bet> byTransfer = new LinkedHashMap<>();
    private final Map<UUID, UUID> byAction = new LinkedHashMap<>();
    private final Set<UUID> pending = new LinkedHashSet<>();
    private final Map<UUID, Settlement> settlements = new LinkedHashMap<>();
    private final Set<UUID> unsettled = new LinkedHashSet<>();
    private long round = 1;
    private boolean open = true;

    public long round() {
        return round;
    }

    public boolean open() {
        return open;
    }

    /** Áp một sự kiện đã commit. */
    public void apply(JournalEntry e) {
        byte[] p = e.payload();
        switch (e.kind()) {
            case BetRoomCodec.BET_INTENT -> addIntent(BetRoomCodec.readIntent(p), e.seq(), e.epoch());
            case BetRoomCodec.BET_HELD -> resolve(BetRoomCodec.readTransferId(p), Status.INTENT, Status.HELD);
            case BetRoomCodec.BET_REJECTED -> resolve(BetRoomCodec.readTransferId(p), Status.INTENT, Status.REJECTED);
            case BetRoomCodec.BET_EXCLUDED ->
                    resolve(BetRoomCodec.readTransferId(p), Status.EXCLUDING, Status.EXCLUDED);
            case BetRoomCodec.BETS_LOCKED -> lock(BetRoomCodec.readRound(p), e.seq(), e.epoch());
            case BetRoomCodec.ROUND_OPENED -> openRound(BetRoomCodec.readRound(p));
            case BetRoomCodec.HANDOFF_READY -> { }
            case BetRoomCodec.SETTLEMENT -> startSettlement(BetRoomCodec.readPayout(p), e.seq(), e.epoch());
            case BetRoomCodec.BET_EXPIRED -> moveSettlement(BetRoomCodec.readTransferId(p), e, SettlementStage.COMPENSATING);
            case BetRoomCodec.BET_SETTLED -> moveSettlement(BetRoomCodec.readTransferId(p), e, SettlementStage.FINISHED);
            default -> throw new IllegalStateException("unknown journal kind " + e.kind());
        }
    }

    private void addIntent(BetIntent intent, long seq, long epoch) {
        if (!open || intent.round() != round) {
            throw new IllegalStateException("intent for round " + intent.round() + " while round " + round
                    + (open ? " open" : " locked"));
        }
        if (byAction.containsKey(intent.actionId())) {
            throw new IllegalStateException("second intent for action " + intent.actionId());
        }
        if (byTransfer.containsKey(intent.transferId())) {
            throw new IllegalStateException("transfer id reused " + intent.transferId());
        }
        byTransfer.put(intent.transferId(), new Bet(intent, seq, epoch, Status.INTENT, 0, 0));
        byAction.put(intent.actionId(), intent.transferId());
        pending.add(intent.transferId());
    }

    private void resolve(UUID transferId, Status from, Status to) {
        Bet b = byTransfer.get(transferId);
        if (b == null) {
            throw new IllegalStateException("outcome " + to + " for unknown transfer " + transferId);
        }
        if (b.status() != from) {
            throw new IllegalStateException("outcome " + to + " for transfer " + transferId + " in " + b.status());
        }
        byTransfer.put(transferId, b.with(to));
        pending.remove(transferId);
    }

    private void lock(long r, long seq, long epoch) {
        if (!open || r != round) {
            throw new IllegalStateException("lock round " + r + " while round " + round + (open ? " open" : " locked"));
        }
        open = false;
        for (UUID t : pending) {
            Bet b = byTransfer.get(t);
            if (b.status() == Status.INTENT) {
                byTransfer.put(t, new Bet(b.intent(), b.intentSeq(), b.intentEpoch(), Status.EXCLUDING, seq, epoch));
            }
        }
    }

    private void openRound(long r) {
        if (open || r != round + 1 || hasUnresolved()) {
            throw new IllegalStateException("open round " + r + " while round " + round + (open ? " open" : " locked")
                    + ", unresolved " + (pending.size() + unsettled.size()));
        }
        round = r;
        open = true;
    }

    public Optional<Bet> byAction(UUID actionId) {
        return Optional.ofNullable(byAction.get(actionId)).map(byTransfer::get);
    }

    public Optional<Bet> byTransfer(UUID transferId) {
        return Optional.ofNullable(byTransfer.get(transferId));
    }

    public Collection<Bet> bets() {
        return Collections.unmodifiableCollection(byTransfer.values());
    }

    /** Vé chưa có kết quả cuối (INTENT hoặc EXCLUDING), theo thứ tự ghi. */
    public List<Bet> unresolved() {
        List<Bet> out = new ArrayList<>(pending.size());
        pending.forEach(t -> out.add(byTransfer.get(t)));
        return out;
    }

    public boolean hasUnresolved() {
        return !pending.isEmpty() || !unsettled.isEmpty();
    }

    public Optional<Settlement> settlement(UUID transferId) {
        return Optional.ofNullable(settlements.get(transferId));
    }

    Set<UUID> unsettled() {
        return Collections.unmodifiableSet(unsettled);
    }

    boolean canSettle(UUID transferId) {
        Bet bet = byTransfer.get(transferId);
        return bet != null && bet.status() == Status.HELD && (bet.intent().round() < round || !open);
    }

    private void startSettlement(BetRoomCodec.Payout payout, long seq, long epoch) {
        UUID transfer = payout.transferId();
        if (payout.amount() < 0 || !canSettle(transfer) || settlements.containsKey(transfer)) {
            throw new IllegalStateException("invalid settlement for " + transfer);
        }
        settlements.put(transfer, new Settlement(payout.amount(), SettlementStage.POSTING, seq, epoch));
        unsettled.add(transfer);
    }

    private void moveSettlement(UUID transfer, JournalEntry entry, SettlementStage to) {
        Settlement from = settlements.get(transfer);
        if (from == null || from.stage() == SettlementStage.FINISHED
                || (to == SettlementStage.COMPENSATING && from.stage() != SettlementStage.POSTING)) {
            throw new IllegalStateException("invalid settlement outcome for " + transfer);
        }
        settlements.put(transfer, new Settlement(from.payout(), to, entry.seq(), entry.epoch()));
        if (to == SettlementStage.FINISHED) {
            unsettled.remove(transfer);
        }
    }

    byte[] encode() {
        byte version = settlements.isEmpty() ? BetRoomCodec.VERSION : SNAPSHOT_WITH_SETTLEMENTS;
        return BetRoomCodec.write(version, out -> {
            out.writeLong(round);
            out.writeBoolean(open);
            out.writeInt(byTransfer.size());
            for (Bet b : byTransfer.values()) {
                BetIntent i = b.intent();
                BetRoomCodec.uuid(out, i.transferId());
                BetRoomCodec.uuid(out, i.actionId());
                out.writeLong(i.round());
                out.writeLong(i.userId());
                out.writeInt(i.currency());
                out.writeLong(i.amount());
                out.writeLong(b.intentSeq());
                out.writeLong(b.intentEpoch());
                out.writeByte(b.status().ordinal());
                out.writeLong(b.decisionSeq());
                out.writeLong(b.decisionEpoch());
            }
            if (version == SNAPSHOT_WITH_SETTLEMENTS) {
                out.writeInt(settlements.size());
                for (var entry : settlements.entrySet()) {
                    BetRoomCodec.uuid(out, entry.getKey());
                    Settlement s = entry.getValue();
                    out.writeLong(s.payout());
                    out.writeByte(s.stage().ordinal());
                    out.writeLong(s.seq());
                    out.writeLong(s.epoch());
                }
            }
        });
    }

    static BetLedger decode(byte[] bytes) {
        boolean legacy = bytes.length > 0 && bytes[0] == BetRoomCodec.VERSION;
        return BetRoomCodec.read(bytes, legacy ? BetRoomCodec.VERSION : SNAPSHOT_WITH_SETTLEMENTS, in -> {
            BetLedger l = new BetLedger();
            l.round = in.readLong();
            l.open = in.readBoolean();
            int n = in.readInt();
            for (int k = 0; k < n; k++) {
                BetIntent i = new BetIntent(BetRoomCodec.uuid(in), BetRoomCodec.uuid(in), in.readLong(), in.readLong(),
                        in.readInt(), in.readLong());
                long seq = in.readLong();
                long epoch = in.readLong();
                Status s = Status.values()[in.readByte()];
                Bet b = new Bet(i, seq, epoch, s, in.readLong(), in.readLong());
                l.byTransfer.put(i.transferId(), b);
                l.byAction.put(i.actionId(), i.transferId());
                if (!s.resolved()) {
                    l.pending.add(i.transferId());
                }
            }
            if (!legacy) {
                int count = in.readInt();
                for (int k = 0; k < count; k++) {
                    UUID transfer = BetRoomCodec.uuid(in);
                    Settlement settlement = new Settlement(in.readLong(), SettlementStage.values()[in.readByte()],
                            in.readLong(), in.readLong());
                    l.settlements.put(transfer, settlement);
                    if (settlement.stage() != SettlementStage.FINISHED) {
                        l.unsettled.add(transfer);
                    }
                }
            }
            return l;
        });
    }
}
