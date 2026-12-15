package bzn.cluster.room;

import bzn.journal.JournalEntry;
import bzn.journal.StoredReceipt;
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
    private static final byte SNAPSHOT_WITH_GAMES = 3;
    private static final byte SNAPSHOT_VARIABLE_SPINS = 4;
    private static final byte SNAPSHOT_RULES = 6;
    private static final byte SNAPSHOT_PARAMETERS = 7;
    private static final byte SNAPSHOT_CANCELLED = 8;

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
    private final List<UUID> roundBets = new ArrayList<>();
    private final Map<UUID, Settlement> settlements = new LinkedHashMap<>();
    private final Set<UUID> unsettled = new LinkedHashSet<>();
    public record Spin(SpinIntent intent, long seq, long epoch, SpinOutcome outcome) {
    }

    private final Map<UUID, Spin> spins = new LinkedHashMap<>();
    private final Map<UUID, UUID> spinActions = new LinkedHashMap<>();
    private final Set<UUID> spinning = new LinkedHashSet<>();
    private final Set<UUID> finished = new LinkedHashSet<>();
    private BetRoomCodec.Window window;
    private BetRoomCodec.Result result;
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
            case BetRoomCodec.ROUND_OPENED -> {
                if (BetRoomCodec.hasWindow(p)) {
                    var next = BetRoomCodec.readOpening(p);
                    openRound(next.round());
                    startWindow(next);
                } else {
                    openRound(BetRoomCodec.readRound(p));
                }
            }
            case BetRoomCodec.HANDOFF_READY -> { }
            case RuleUpgrade.CHANGED -> RuleUpgrade.target(p, this);
            case BetRoomCodec.SETTLEMENT -> startSettlement(BetRoomCodec.readPayout(p), e.seq(), e.epoch());
            case BetRoomCodec.BET_EXPIRED -> moveSettlement(BetRoomCodec.readTransferId(p), e, SettlementStage.COMPENSATING);
            case BetRoomCodec.BET_SETTLED -> moveSettlement(BetRoomCodec.readTransferId(p), e, SettlementStage.FINISHED);
            case BetRoomCodec.ROUND_WINDOW -> startWindow(BetRoomCodec.readWindow(p));
            case BetRoomCodec.ROUND_RESULT -> {
                var drawn = BetRoomCodec.readResult(p);
                if (window == null || drawn.round() != round || resultRound() == round || open && !drawn.cancelled()) {
                    throw new IllegalStateException("invalid result for round " + round);
                }
                if (drawn.reopenAt() <= 0 || (drawn.cancelled() || BetRoomCodec.hasWindow(p))
                        && drawn.rulesVersion() != rulesVersion()) {
                    throw new IllegalStateException("Sai phiên bản hoặc hạn của kết quả ván");
                }
                if (drawn.cancelled()) {
                    if (drawn.value() != 0 || hasCurrentSettlement()) {
                        throw new IllegalStateException("Không thể huỷ khi đã chốt vé");
                    }
                    if (open) lock(round, e.seq(), e.epoch());
                }
                result = drawn;
            }
            case BetRoomCodec.SPIN_INTENT -> addSpin(new Spin(BetRoomCodec.readSpin(p), e.seq(), e.epoch(), null));
            case BetRoomCodec.SPIN_RESOLVED -> finishSpin(BetRoomCodec.readResolvedSpin(p));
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
        roundBets.add(intent.transferId());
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

    void checkUpgrade(int previous, boolean automatic) {
        if (hasUnresolved() || byTransfer.values().stream().anyMatch(b -> b.status() == Status.HELD
                && !settlements.containsKey(b.intent().transferId()))) {
            throw new IllegalStateException("Phòng còn công việc tiền chưa xong");
        }
        if (automatic && (window != null && window.rulesVersion() != previous
                || open && !roundBets.isEmpty() || !open && resultRound() != round)) {
            throw new IllegalStateException("Chưa tới ranh giới nâng luật ván");
        }
    }

    void upgrade(int previous, boolean automatic) {
        checkUpgrade(previous, automatic);
        if (automatic) {
            if (!open) {
                openRound(Math.incrementExact(round));
            } else if (window != null) {
                round = Math.incrementExact(round);
            }
            window = null;
            result = null;
        }
    }

    private void openRound(long r) {
        if (open || r != round + 1 || hasUnresolved()) {
            throw new IllegalStateException("open round " + r + " while round " + round + (open ? " open" : " locked")
                    + ", unresolved " + (pending.size() + unsettled.size()));
        }
        round = r;
        roundBets.forEach(this::markFinished);
        roundBets.clear();
        window = null;
        open = true;
    }

    private void startWindow(BetRoomCodec.Window next) {
        if (!open || next.round() != round || window != null || next.closesAt() <= 0 || next.rulesVersion() <= 0) {
            throw new IllegalStateException("invalid betting window for round " + round);
        }
        window = next;
    }

    public long closesAt() {
        return window == null ? 0 : window.closesAt();
    }

    int rulesVersion() {
        return window == null ? 0 : window.rulesVersion();
    }

    public long resultRound() {
        return result == null ? 0 : result.round();
    }

    public boolean resultCancelled() {
        return result != null && result.cancelled();
    }

    public int resultVersion() {
        return result == null ? 0 : result.rulesVersion();
    }

    public int resultValue() {
        return result == null ? 0 : result.value();
    }

    long reopenAt() {
        return result == null ? 0 : result.reopenAt();
    }

    public Spin spinByAction(UUID action) {
        return spins.get(spinActions.get(action));
    }

    Spin spinByTransfer(UUID transfer) {
        return spins.get(transfer);
    }

    Set<UUID> pendingSpins() {
        return Collections.unmodifiableSet(spinning);
    }

    private void addSpin(Spin spin) {
        var intent = spin.intent();
        if (spinActions.putIfAbsent(intent.actionId(), intent.transferId()) != null
                || spins.putIfAbsent(intent.transferId(), spin) != null) {
            throw new IllegalStateException("duplicate spin " + intent.actionId());
        }
        if (spin.outcome() == null) {
            spinning.add(intent.transferId());
        }
    }

    private void finishSpin(BetRoomCodec.ResolvedSpin resolved) {
        Spin spin = spins.get(resolved.transferId());
        if (spin == null || !spinning.remove(resolved.transferId())) {
            throw new IllegalStateException("unexpected spin outcome " + resolved.transferId());
        }
        finished.add(resolved.transferId());
        spins.put(resolved.transferId(), new Spin(spin.intent(), spin.seq(), spin.epoch(), resolved.value()));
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

    boolean hasUnpaidHolds() {
        return byTransfer.values().stream().anyMatch(b -> b.status() == Status.HELD
                && !settlements.containsKey(b.intent().transferId()));
    }

    int pendingMoney() {
        return pending.size() + spinning.size() + unsettled.size();
    }

    int roundSize() {
        return roundBets.size();
    }

    boolean hasCurrentSettlement() {
        return roundBets.stream().anyMatch(settlements::containsKey);
    }

    List<BetIntent> currentHeld() {
        return roundBets.stream().map(byTransfer::get).filter(b -> b.status() == Status.HELD)
                .map(Bet::intent).toList();
    }

    List<Bet> currentRoundHeldToSettle() {
        return roundBets.stream().map(byTransfer::get)
                .filter(b -> b.status() == Status.HELD && !settlements.containsKey(b.intent().transferId()))
                .limit(RoomHost.MAX_PENDING).toList();
    }

    /** Vé chưa có kết quả cuối (INTENT hoặc EXCLUDING), theo thứ tự ghi. */
    public List<Bet> unresolved() {
        List<Bet> out = new ArrayList<>(pending.size());
        pending.forEach(t -> out.add(byTransfer.get(t)));
        return out;
    }

    public boolean hasUnresolved() {
        return !pending.isEmpty() || !unsettled.isEmpty() || !spinning.isEmpty();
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
        if (payout.amount() < 0 || !canSettle(transfer) || settlements.containsKey(transfer)
                || resultCancelled() && resultRound() == byTransfer.get(transfer).intent().round()
                && payout.amount() != byTransfer.get(transfer).intent().amount()) {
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
            markFinished(transfer);
        }
    }

    private void markFinished(UUID transfer) {
        var bet = byTransfer.get(transfer);
        if (bet.intent().round() >= round || !bet.status().resolved()) {
            return;
        }
        var settlement = settlements.get(transfer);
        if (bet.status() != Status.HELD || settlement != null && settlement.stage() == SettlementStage.FINISHED) {
            finished.add(transfer);
        }
    }

    int finishedCount() {
        return finished.size();
    }

    List<StoredReceipt> terminalReceipts(int limit) {
        return finished.stream().limit(limit).map(transfer -> {
            Spin spin = spins.get(transfer);
            return spin != null ? ReceiptCodec.spin(spin)
                    : ReceiptCodec.bet(byTransfer.get(transfer), settlements.get(transfer));
        }).toList();
    }

    void forget(StoredReceipt row) {
        var transfer = row.transferId();
        if (!finished.remove(transfer)) {
            throw new IllegalStateException("Không được bỏ vé chưa xong");
        }
        if (row.kind() == BetRoomCodec.SPIN_INTENT) {
            spins.remove(transfer);
            spinActions.remove(row.actionId());
        } else {
            byTransfer.remove(transfer);
            byAction.remove(row.actionId());
            settlements.remove(transfer);
        }
    }

    byte[] encode() {
        boolean games = window != null || result != null || !spins.isEmpty();
        byte version = snapshotVersion(games);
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
                if (games) {
                    out.writeInt(i.selection());
                    out.writeLong(i.betClosesAt());
                }
            }
            if (version != BetRoomCodec.VERSION) {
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
            if (games) {
                out.writeBoolean(window != null);
                if (window != null) {
                    out.writeLong(window.closesAt());
                    out.writeInt(window.rulesVersion());
                }
                out.writeBoolean(result != null);
                if (result != null) {
                    out.writeLong(result.round());
                    out.writeInt(result.value());
                    out.writeLong(result.reopenAt());
                    if (version >= SNAPSHOT_RULES) {
                        out.writeInt(result.rulesVersion());
                    }
                }
                out.writeInt(spins.size());
                for (Spin spin : spins.values()) {
                    if (version >= SNAPSHOT_PARAMETERS) {
                        BetRoomCodec.writeParameterizedSpin(out, spin.intent());
                    } else if (version == SNAPSHOT_RULES) {
                        BetRoomCodec.writeVersionedSpin(out, spin.intent());
                    } else {
                        BetRoomCodec.writeSpin(out, spin.intent(), version == SNAPSHOT_WITH_GAMES);
                    }
                    out.writeLong(spin.seq());
                    out.writeLong(spin.epoch());
                    out.writeBoolean(spin.outcome() != null);
                    if (spin.outcome() != null) {
                        BetRoomCodec.writeSpinOutcome(out, spin.outcome());
                    }
                }
            }
        });
    }

    private byte snapshotVersion(boolean games) {
        if (!games) {
            return settlements.isEmpty() ? BetRoomCodec.VERSION : SNAPSHOT_WITH_SETTLEMENTS;
        }
        if (resultCancelled()) {
            return SNAPSHOT_CANCELLED;
        }
        if (spins.values().stream().anyMatch(s -> !s.intent().parametersHash().isEmpty())) {
            return SNAPSHOT_PARAMETERS;
        }
        if (resultVersion() > 0 || spins.values().stream().anyMatch(s -> s.intent().rulesVersion() != 1)) {
            return SNAPSHOT_RULES;
        }
        return spins.values().stream().allMatch(s -> BetRoomCodec.legacyFormat(s.intent()))
                ? SNAPSHOT_WITH_GAMES : SNAPSHOT_VARIABLE_SPINS;
    }

    static BetLedger decode(byte[] bytes) {
        byte version = bytes.length == 0 ? 0 : bytes[0];
        if (version < BetRoomCodec.VERSION || version > SNAPSHOT_VARIABLE_SPINS
                && version != SNAPSHOT_RULES && version != SNAPSHOT_PARAMETERS && version != SNAPSHOT_CANCELLED) {
            throw new IllegalStateException("unsupported snapshot version " + version);
        }
        boolean games = version >= SNAPSHOT_WITH_GAMES;
        return BetRoomCodec.read(bytes, version, in -> {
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
                long decisionSeq = in.readLong();
                long decisionEpoch = in.readLong();
                if (games) {
                    i = new BetIntent(i.transferId(), i.actionId(), i.round(), i.userId(), i.currency(), i.amount(),
                            in.readInt(), in.readLong());
                }
                Bet b = new Bet(i, seq, epoch, s, decisionSeq, decisionEpoch);
                l.byTransfer.put(i.transferId(), b);
                l.byAction.put(i.actionId(), i.transferId());
                if (i.round() == l.round) {
                    l.roundBets.add(i.transferId());
                }
                if (!s.resolved()) {
                    l.pending.add(i.transferId());
                }
            }
            if (version != BetRoomCodec.VERSION) {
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
            if (games) {
                if (in.readBoolean()) {
                    l.window = new BetRoomCodec.Window(l.round, in.readLong(), in.readInt());
                }
                if (in.readBoolean()) {
                    l.result = new BetRoomCodec.Result(in.readLong(), in.readInt(), in.readLong(),
                            version >= SNAPSHOT_RULES ? in.readInt() : 0, version == SNAPSHOT_CANCELLED);
                }
                int count = in.readInt();
                for (int k = 0; k < count; k++) {
                    SpinIntent intent = switch (version) {
                        case SNAPSHOT_PARAMETERS, SNAPSHOT_CANCELLED -> BetRoomCodec.readParameterizedSpin(in);
                        case SNAPSHOT_RULES -> BetRoomCodec.readVersionedSpin(in);
                        default -> BetRoomCodec.readSpin(in, version == SNAPSHOT_WITH_GAMES);
                    };
                    long seq = in.readLong();
                    long epoch = in.readLong();
                    l.addSpin(new Spin(intent, seq, epoch, in.readBoolean() ? BetRoomCodec.readSpinOutcome(in) : null));
                }
            }
            l.byTransfer.keySet().forEach(l::markFinished);
            l.spins.forEach((id, spin) -> {
                if (spin.outcome() != null) {
                    l.finished.add(id);
                }
            });
            return l;
        });
    }
}
