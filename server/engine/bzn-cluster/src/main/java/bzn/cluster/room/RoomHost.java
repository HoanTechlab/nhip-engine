package bzn.cluster.room;

import bzn.cluster.room.AppendOutcome.Committed;
import bzn.cluster.room.AppendOutcome.Denied;
import bzn.cluster.room.AppendOutcome.Lost;
import bzn.cluster.room.AppendOutcome.Unknown;
import bzn.cluster.room.BetLedger.Bet;
import bzn.cluster.room.BetLedger.SettlementStage;
import bzn.cluster.room.BetLedger.Status;
import bzn.core.id.Uuid7Generator;
import bzn.core.time.Clock;
import bzn.journal.JournalEntry;
import bzn.journal.ReceiptStore.Key;
import bzn.journal.Snapshot;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import java.util.Set;
import java.util.UUID;

/**
 * Chủ của một phòng trên một node (kế hoạch bản 2.1 mục 4.3, 5.2; ADR-0004..0006). Đơn luồng: mọi phương thức chạy
 * trên hộp thư của phòng. Vòng đời: rào → phục hồi → giải quyết việc dở → phục vụ; mất quyền thì dừng ngay. Lỗi bất ngờ
 * của luật hoặc của chính phòng thì cô lập ({@link Phase#FAULTED}, E1): ngừng nhận lệnh, báo động, giữ quyền chủ.
 * <ul>
 *   <li>Chỉ ghi được khi {@code owner_epoch} trong DB bằng đúng thế hệ của mình (kiểm tại nơi commit).</li>
 *   <li>Ghi journal trước, gọi ví sau: {@code hold} chỉ cho BET_INTENT đã commit, {@code cancel} chỉ cho vé mà
 *       BETS_LOCKED đã commit quyết định loại. Mọi lần thử lại dùng cùng {@code transferId}.</li>
 *   <li>Một lần ghi không rõ kết quả: đọc lại journal và nhận ra bản ghi của mình theo {@code recordId}.</li>
 *   <li>Trả lời "cuối cùng" cho client (HELD, REJECTED, EXCLUDED, CLOSED) chỉ dựa trên sự kiện đã commit, nên không
 *       bao giờ bị chủ sau làm trái.</li>
 * </ul>
 */
public final class RoomHost {

    /**
     * {@code FAULTED}: bị cô lập sau lỗi bất ngờ (E1). Không nhận lệnh, trả "chưa phục vụ được" để client gửi lại cùng
     * mã sau; vẫn giữ quyền chủ để không node nào nhận lại rồi lặp lỗi. Chỉ ra khỏi trạng thái này bằng {@link #stop}
     * (node dừng hoặc mất quyền); chủ sau phục hồi từ journal.
     */
    public enum Phase { NEW, FENCING, RECOVERING, SERVING, HANDING_OFF, STOPPED, HANDED_OFF, FAULTED }

    /**
     * Kết quả cho người đặt cược. Cuối cùng: HELD, REJECTED, EXCLUDED (vé bị loại khi khoá cược), CLOSED (ván đã
     * khoá, vé không được nhận). MOVED: phòng không phục vụ ở đây, gửi lại cùng actionId tới chủ hiện tại.
     */
    public enum BetStatus { HELD, REJECTED, EXCLUDED, CLOSED, MOVED, MISMATCH, INVALID, UNAVAILABLE, RATE_LIMITED }

    public record PlaceBet(UUID actionId, long round, long userId, int currency, long amount, int selection) {
        public PlaceBet(UUID actionId, long round, long userId, int currency, long amount) {
            this(actionId, round, userId, currency, amount, 0);
        }
    }

    public record PlaySpin(UUID actionId, long userId, int currency, long amount) {
    }

    public enum SpinStatus { COMMITTED, REJECTED, MOVED, MISMATCH, INVALID, UNAVAILABLE, RATE_LIMITED, EXPIRED }

    public record SpinReply(SpinStatus status, SpinIntent intent, long jackpot) implements Reply {
    }

    public enum CommandStatus { COMMITTED, INVALID, MISMATCH, STALE, BUSY, MOVED }

    public record CommandReply(CommandStatus status, long version, byte[] payload) implements Reply {
    }

    public sealed interface Reply {
    }

    public record BetReply(UUID actionId, BetStatus status, UUID transferId, long round) implements Reply {
    }

    /** Trả lời lệnh chuyển ván. {@code moved}: phòng không phục vụ ở đây. */
    public record RoundReply(boolean moved, long round, boolean open) implements Reply {
    }

    public enum SettlementStatus { FINISHED, MOVED, INVALID, MISMATCH, REJECTED, UNAVAILABLE }

    public record SettlementReply(UUID transferId, SettlementStatus status) implements Reply {
    }

    private record SettlementWaiters(long payout, List<Object> replies) {
    }

    private record Deferred(PlaceBet cmd, Object replyTo) {
    }

    static final long RETRY_MS = 200;
    static final int MAX_PENDING = 512;
    static final int MAX_WAITERS = 8;
    static final int MAX_TICKETS = 10_000;
    private final Map<UUID, Integer> retryAttempts = new LinkedHashMap<>();

    private long retryDelay(UUID transfer) {
        int attempt = retryAttempts.merge(transfer, 1, (a, b) -> Math.min(5, a + b));
        return (RETRY_MS << (attempt - 1)) + Math.floorMod(transfer.hashCode(), 100);
    }

    private boolean atCapacity() {
        // Ngân sách theo lệnh đang xử lý, không phụ thuộc độ dài hàng đợi sau khi rút lô.
        return uncommittedActions.size() + uncommittedSpins.size() + ledger.pendingMoney() >= MAX_PENDING
                || archive.enabled() && ledger.finishedCount() >= MAX_PENDING;
    }

    private void defer(PlaceBet cmd, Object replyTo) {
        if (deferred.size() >= MAX_PENDING) {
            limited(cmd, replyTo);
        } else {
            deferred.add(new Deferred(cmd, replyTo));
        }
    }

    private void limited(PlaceBet cmd, Object target) {
        io.reply(target, new BetReply(cmd.actionId(), BetStatus.RATE_LIMITED, null, ledger.round()));
    }

    private void waitForBet(PlaceBet cmd, Object target) {
        var list = waiters.computeIfAbsent(cmd.actionId(), k -> new ArrayList<>());
        if (list.size() < MAX_WAITERS) {
            list.add(target);
        } else {
            limited(cmd, target);
        }
    }

    private void waitForSpin(PlaySpin cmd, Object target) {
        var list = spinWaiters.computeIfAbsent(cmd.actionId(), k -> new ArrayList<>());
        if (list.size() < MAX_WAITERS) {
            list.add(target);
        } else {
            io.reply(target, new SpinReply(SpinStatus.RATE_LIMITED, null, 0));
        }
    }
    /** Lưu ảnh chụp lúc trao phòng lỗi liên tiếp quá số lần này thì trả phòng không kèm ảnh (journal vẫn đủ). */
    static final int HANDOFF_SNAPSHOT_ATTEMPTS = 10;

    private final long roomId;
    private final RoomIo io;
    private final ReceiptArchive archive;
    private final Uuid7Generator ids;
    private final Clock clock;
    private final RoundRules roundRules;
    private final InstantRules instantRules;
    private final StateRoom stateRoom;
    private final Map<UUID, PlaySpin> uncommittedSpins = new LinkedHashMap<>();
    private final Map<UUID, List<Object>> spinWaiters = new LinkedHashMap<>();
    private boolean tickScheduled;
    private Phase phase = Phase.NEW;
    private long epoch;
    private long lastSeq;
    private long lastSnapshotSeq;
    private BetLedger ledger = new BetLedger();
    private final ArrayDeque<JournalRecord> queue = new ArrayDeque<>();
    private JournalRecord inFlight;
    private final Map<UUID, PlaceBet> uncommittedActions = new LinkedHashMap<>();
    private final Map<UUID, List<Object>> waiters = new LinkedHashMap<>();
    private final Map<UUID, SettlementWaiters> settlementWaiters = new LinkedHashMap<>();
    private final List<Deferred> deferred = new ArrayList<>();
    private final Set<UUID> walletInFlight = new HashSet<>();
    private final Set<UUID> outcomeQueued = new HashSet<>();
    private boolean closing;
    private boolean opening;
    private int handoffSnapshotFailures;
    private String ruleStage = "round.tick";
    private String faultStage;
    private Throwable faultCause;

    public RoomHost(long roomId, RoomIo io, Uuid7Generator ids) {
        this(roomId, io, ids, null, null, null);
    }

    public RoomHost(long roomId, RoomIo io, Uuid7Generator ids, Clock clock, RoundRules roundRules,
                    InstantRules instantRules) {
        this(roomId, io, ids, clock, GameRules.of(roundRules, instantRules));
    }

    public RoomHost(long roomId, RoomIo io, Uuid7Generator ids, Clock clock, GameRules rules) {
        this.roomId = roomId;
        this.io = io;
        this.archive = new ReceiptArchive(roomId, io);
        this.ids = ids;
        this.clock = clock;
        this.roundRules = rules instanceof RoundRules round ? round : null;
        this.instantRules = rules instanceof InstantRules instant ? instant : null;
        this.stateRoom = rules instanceof StateRules state ? new StateRoom(state, io) : null;
    }

    public boolean betsOpen() {
        return phase == Phase.SERVING && stateRoom == null && instantRules == null && ledger.open() && !closing
                && (roundRules == null
                || ledger.closesAt() > clock.millis() && ledger.rulesVersion() == roundRules.version());
    }

    public long roomId() {
        return roomId;
    }

    public Phase phase() {
        return phase;
    }

    public long epoch() {
        return epoch;
    }

    public long lastSeq() {
        return lastSeq;
    }

    /** Bước gây cô lập phòng; {@code null} nếu phòng chưa bị cô lập. */
    public String faultStage() {
        return faultStage;
    }

    public void snapshotPresentationFailed(RuntimeException cause) {
        io.presentationFailed(roomId, "snapshot", cause);
    }

    public Throwable faultCause() {
        return faultCause;
    }

    /** Trạng thái đã commit (chỉ đọc; dùng cho test và báo cáo). */
    public BetLedger ledger() {
        return ledger;
    }

    public List<Integer> roundOutcome() {
        if (roundRules == null || ledger.resultRound() == 0) {
            return List.of();
        }
        return roundRules.outcome(ledger.resultValue());
    }

    public boolean hasCustomState() {
        return stateRoom != null;
    }

    public long stateVersion() {
        return stateRoom == null ? lastSeq : stateRoom.version();
    }

    public byte[] publicState() {
        return stateRoom.view();
    }

    public void command(UUID actionId, long user, long expectedVersion, int command, byte[] payload, Object replyTo) {
        if (stateRoom == null || phase != Phase.SERVING) {
            var status = stateRoom == null ? CommandStatus.INVALID
                    : phase == Phase.FAULTED ? CommandStatus.BUSY : CommandStatus.MOVED;
            io.reply(replyTo, new CommandReply(status, stateVersion(), new byte[0]));
            return;
        }
        if (archive.compacted() && payload.length <= StateRoom.MAX_BYTES && !stateRoom.known(actionId)) {
            var copy = payload.clone();
            archive.lookup(new Key(actionId, false), row -> {
                if (row == null) {
                    applyCommand(actionId, user, expectedVersion, command, copy, replyTo);
                } else {
                    io.reply(replyTo, ReceiptCodec.replayState(row, user, expectedVersion, command, copy, stateVersion()));
                }
            }, () -> io.reply(replyTo, new CommandReply(CommandStatus.BUSY, stateVersion(), new byte[0])));
            return;
        }
        applyCommand(actionId, user, expectedVersion, command, payload, replyTo);
    }

    private void applyCommand(UUID actionId, long user, long expectedVersion, int command, byte[] payload, Object replyTo) {
        if (phase != Phase.SERVING) {
            io.reply(replyTo, new CommandReply(CommandStatus.BUSY, stateVersion(), new byte[0]));
            return;
        }
        JournalRecord record;
        try {
            record = stateRoom.prepare(ids.next(), actionId, user, expectedVersion, command, payload, replyTo);
        } catch (RuntimeException ruleError) {
            // Luật lỗi khi tính trạng thái mới từ lệnh này: chưa ghi gì, chỉ từ chối lệnh (IllegalArgument đã là INVALID).
            io.ruleRejected(roomId, "state.apply", ruleError);
            io.reply(replyTo, new CommandReply(CommandStatus.BUSY, stateVersion(), new byte[0]));
            return;
        }
        if (record != null) {
            enqueue(record);
        }
    }

    private byte[] snapshot() {
        return archive.wrap(stateRoom == null ? ledger.encode() : stateRoom.snapshot());
    }

    private void apply(JournalEntry entry) {
        if (stateRoom == null) {
            ledger.apply(entry);
        } else {
            stateRoom.apply(entry);
        }
    }

    // ---------------------------------------------------------------- giành phòng

    /** Bắt đầu giành phòng: rào với thế hệ đã thấy. */
    public void claim(long seenEpoch) {
        if (phase != Phase.NEW) {
            throw new IllegalStateException("claim from " + phase);
        }
        phase = Phase.FENCING;
        io.fence(roomId, seenEpoch);
    }

    public void onFenced(OptionalLong newEpoch) {
        if (phase != Phase.FENCING) {
            return;
        }
        if (newEpoch.isEmpty()) {
            stop(Phase.STOPPED); // node khác đã giành trước, hoặc không rõ
            return;
        }
        epoch = newEpoch.getAsLong();
        phase = Phase.RECOVERING;
        io.recover(roomId, 0); // đọc SAU khi rào: thấy mọi thứ chủ cũ đã commit
    }

    public void onRecovered(Recovery r) {
        if (phase != Phase.RECOVERING) {
            return;
        }
        if (r.failed()) {
            io.later(RETRY_MS, () -> {
                if (phase == Phase.RECOVERING) {
                    io.recover(roomId, lastSeq);
                }
            });
            return;
        }
        if (r.head().ownerEpoch() != epoch) {
            stop(Phase.STOPPED); // đã bị rào trong lúc đọc
            return;
        }
        if (r.snapshot() != null && r.snapshot().seq() > lastSeq) {
            byte[] bytes = archive.restore(r.snapshot().state());
            if (stateRoom == null) {
                ledger = BetLedger.decode(bytes);
            } else {
                stateRoom.restore(bytes, r.snapshot().seq());
            }
            lastSeq = r.snapshot().seq();
            lastSnapshotSeq = lastSeq;
        }
        boolean inFlightCommitted = false;
        for (JournalEntry e : r.entries()) {
            if (e.seq() <= lastSeq) {
                continue;
            }
            if (e.seq() != lastSeq + 1) {
                throw new IllegalStateException("journal gap in room " + roomId + ": " + lastSeq + " -> " + e.seq());
            }
            if (e.epoch() > epoch) {
                stop(Phase.STOPPED); // chủ mới đã ghi
                return;
            }
            apply(e);
            lastSeq = e.seq();
            if (inFlight != null && e.recordId().equals(inFlight.recordId())) {
                inFlightCommitted = true;
            }
        }
        if (lastSeq != r.head().lastSeq()) {
            throw new IllegalStateException("Nhật ký không đủ để phục hồi phòng " + roomId);
        }
        phase = Phase.SERVING;
        if (inFlight != null) {
            JournalRecord rec = inFlight;
            inFlight = null;
            if (inFlightCommitted) {
                afterCommit(rec);
            } else {
                queue.addFirst(rec);
            }
        }
        resolvePending();
        answerResolvedWaiters();
        archiveIfDue();
        drainDeferred();
        pump();
        scheduleRound();
        // Chủ cũ có thể đã ghi thành công rồi dừng trước khi phát sự kiện.
        if (stateRoom != null && !inFlightCommitted && stateRoom.version() > 0) {
            io.stateChanged(this);
        }
        notifyRoundChanged();
    }

    // ---------------------------------------------------------------- lệnh nghiệp vụ

    public void placeBet(PlaceBet cmd, Object replyTo) {
        if (phase == Phase.SERVING && archive.compacted() && ledger.byAction(cmd.actionId()).isEmpty()
                && !uncommittedActions.containsKey(cmd.actionId())) {
            archive.lookup(new Key(cmd.actionId(), false), row -> {
                if (row == null) {
                    admitBet(cmd, replyTo);
                } else {
                    io.reply(replyTo, ReceiptCodec.replayBet(row, cmd, ledger.round()));
                }
            }, () -> io.reply(replyTo, unavailable(cmd)));
            return;
        }
        admitBet(cmd, replyTo);
    }

    private void admitBet(PlaceBet cmd, Object replyTo) {
        switch (phase) {
            case NEW, FENCING, RECOVERING -> {
                defer(cmd, replyTo);
                return;
            }
            case HANDING_OFF, STOPPED, HANDED_OFF -> {
                io.reply(replyTo, moved(cmd));
                return;
            }
            case FAULTED -> {
                io.reply(replyTo, unavailable(cmd));
                return;
            }
            case SERVING -> {
                // xử lý dưới đây
            }
        }
        var existing = ledger.byAction(cmd.actionId());
        if (existing.isPresent()) {
            Bet b = existing.get();
            if (!sameContent(b.intent(), cmd)) {
                io.reply(replyTo, new BetReply(cmd.actionId(), BetStatus.MISMATCH, null, ledger.round()));
            } else if (b.status().resolved()) {
                io.reply(replyTo, reply(b));
            } else {
                waitForBet(cmd, replyTo);
            }
            return;
        }
        PlaceBet queued = uncommittedActions.get(cmd.actionId());
        if (queued != null) {
            if (!queued.equals(cmd)) {
                io.reply(replyTo, new BetReply(cmd.actionId(), BetStatus.MISMATCH, null, ledger.round()));
            } else {
                waitForBet(cmd, replyTo);
            }
            return;
        }
        boolean valid;
        if (instantRules != null || stateRoom != null || cmd.amount() <= 0) {
            valid = false;
        } else if (roundRules == null) {
            valid = cmd.selection() == 0;
        } else {
            try {
                valid = roundRules.accepts(cmd.selection(), cmd.amount());
            } catch (IllegalArgumentException invalid) {
                valid = false;
            } catch (RuntimeException ruleError) {
                // Lỗi của luật khi xét đầu vào một lệnh chỉ từ chối lệnh đó; phòng vẫn phục vụ người khác.
                io.ruleRejected(roomId, "round.accepts", ruleError);
                io.reply(replyTo, unavailable(cmd));
                return;
            }
        }
        if (!valid) {
            io.reply(replyTo, new BetReply(cmd.actionId(), BetStatus.INVALID, null, ledger.round()));
            return;
        }
        if (closing || (opening && cmd.round() == ledger.round() + 1)) {
            // Chờ BETS_LOCKED / ROUND_OPENED commit để trả lời dựa trên sự kiện bền.
            defer(cmd, replyTo);
            return;
        }
        if (cmd.round() < ledger.round() || (cmd.round() == ledger.round() && !ledger.open())) {
            io.reply(replyTo, new BetReply(cmd.actionId(), BetStatus.CLOSED, null, ledger.round()));
            return;
        }
        if (cmd.round() > ledger.round()) {
            io.reply(replyTo, moved(cmd)); // ván mình chưa biết: có thể mình đã cũ
            return;
        }
        if (roundRules != null && !betsOpen()) {
            BetStatus status = ledger.closesAt() == 0 || ledger.rulesVersion() != roundRules.version()
                    ? BetStatus.UNAVAILABLE : BetStatus.CLOSED;
            io.reply(replyTo, new BetReply(cmd.actionId(), status, null, ledger.round()));
            return;
        }
        if (atCapacity() || ledger.roundSize() + uncommittedActions.size() >= MAX_TICKETS) {
            limited(cmd, replyTo);
            return;
        }
        BetIntent intent = new BetIntent(ids.next(), cmd.actionId(), cmd.round(), cmd.userId(), cmd.currency(),
                cmd.amount(), cmd.selection(), ledger.closesAt());
        uncommittedActions.put(cmd.actionId(), cmd);
        waitForBet(cmd, replyTo);
        enqueue(BetRoomCodec.intent(ids.next(), intent));
    }

    /** Chuyển ván: đang mở thì khoá cược; đã khoá và mọi vé đã có kết quả thì mở ván mới. */
    public void advanceRound(Object replyTo) {
        archive.afterReads(() -> advanceNow(replyTo), () -> {
            if (replyTo != null) {
                io.reply(replyTo, new RoundReply(true, ledger.round(), ledger.open()));
            }
        });
    }

    private void advanceNow(Object replyTo) {
        if (phase != Phase.SERVING || stateRoom != null || instantRules != null) {
            if (replyTo != null) {
                io.reply(replyTo, new RoundReply(true, ledger.round(), ledger.open()));
            }
            return;
        }
        if (ledger.open()) {
            if (!closing) {
                closing = true;
                enqueue(BetRoomCodec.locked(ids.next(), ledger.round()));
            }
        } else if (!opening && !ledger.hasUnresolved() && settlementWaiters.isEmpty()) {
            opening = true;
            enqueue(BetRoomCodec.opened(ids.next(), ledger.round() + 1));
        }
        if (replyTo != null) {
            io.reply(replyTo, new RoundReply(false, ledger.round(), ledger.open()));
        }
    }

    /**
     * Đồng hồ lấy từ runtime. Hạn và kết quả được ghi trước khi các bước sau đọc được. Luật ném lỗi trong nhịp ván thì
     * cô lập phòng (E1), không để nhịp ván dừng âm thầm trong khi phòng vẫn báo đang phục vụ.
     */
    private void scheduleRound() {
        if (roundRules == null || tickScheduled || phase != Phase.SERVING) {
            return;
        }
        tickScheduled = true;
        io.later(100, () -> {
            tickScheduled = false;
            if (phase != Phase.SERVING) {
                return;
            }
            try {
                tickRound();
            } catch (RuntimeException | Error failure) {
                fault(ruleStage, failure);
                return;
            }
            scheduleRound();
        });
    }

    private void tickRound() {
        long now = clock.millis();
        ruleStage = "round.tick";
        if (ledger.closesAt() == 0) {
            if (inFlight == null && queue.isEmpty()) {
                ruleStage = "round.bettingMillis";
                var window = new BetRoomCodec.Window(ledger.round(), now + roundRules.bettingMillis(),
                        roundRules.version());
                enqueue(BetRoomCodec.window(ids.next(), window));
            }
            return;
        }
        if (ledger.rulesVersion() != roundRules.version()) {
            return; // Một replica chưa có luật đang dùng không được tự rút lại hoặc tính tiền.
        }
        if (ledger.open()) {
            if (now >= ledger.closesAt()) {
                advanceRound(null);
            }
            return;
        }
        if (inFlight != null || !queue.isEmpty() || ledger.hasUnresolved()) {
            return;
        }
        if (ledger.resultRound() != ledger.round()) {
            ruleStage = "round.draw";
            var result = new BetRoomCodec.Result(ledger.round(), roundRules.draw(), now + 1_500);
            enqueue(BetRoomCodec.result(ids.next(), result));
            return;
        }
        var unsettled = ledger.currentRoundHeldToSettle();
        for (Bet bet : unsettled) {
            ruleStage = "round.payout";
            long payout = roundRules.payout(bet.intent(), ledger.resultValue());
            if (payout < 0) {
                // Chốt tự động không có người nhận INVALID: bỏ qua sẽ khiến vé chờ vô hạn.
                throw new IllegalStateException("Luật trả tiền thưởng âm cho vé " + bet.intent().transferId());
            }
            ruleStage = "round.settle";
            settleBet(bet.intent().transferId(), payout, null);
        }
        ruleStage = "round.tick";
        if (unsettled.isEmpty() && now >= ledger.reopenAt()) {
            advanceRound(null);
        }
    }

    /** Lệnh nội bộ của game sau khi chốt kết quả. Payout là tổng tiền trả, tính theo đơn vị tiền nhỏ nhất. */
    public void settleBet(UUID transferId, long payout, Object replyTo) {
        if (phase == Phase.SERVING && archive.compacted() && ledger.byTransfer(transferId).isEmpty()) {
            archive.lookup(new Key(transferId, true), row -> {
                if (row == null) {
                    admitSettlement(transferId, payout, replyTo);
                } else {
                    replySettlement(replyTo, ReceiptCodec.replaySettlement(row, payout));
                }
            }, () -> replySettlement(replyTo, new SettlementReply(transferId, SettlementStatus.UNAVAILABLE)));
            return;
        }
        admitSettlement(transferId, payout, replyTo);
    }

    private void admitSettlement(UUID transferId, long payout, Object replyTo) {
        if (phase != Phase.SERVING) {
            var status = phase == Phase.FAULTED ? SettlementStatus.UNAVAILABLE : SettlementStatus.MOVED;
            replySettlement(replyTo, new SettlementReply(transferId, status));
            return;
        }
        var recorded = ledger.settlement(transferId).orElse(null);
        var queued = settlementWaiters.get(transferId);
        if ((recorded != null && recorded.payout() != payout) || (queued != null && queued.payout() != payout)) {
            replySettlement(replyTo, new SettlementReply(transferId, SettlementStatus.MISMATCH));
            return;
        }
        if (recorded != null && recorded.stage() == SettlementStage.FINISHED) {
            replySettlement(replyTo, new SettlementReply(transferId, SettlementStatus.FINISHED));
            return;
        }
        if (payout < 0 || !ledger.canSettle(transferId)) {
            replySettlement(replyTo, new SettlementReply(transferId, SettlementStatus.INVALID));
            return;
        }
        if (queued != null && replyTo != null && queued.replies().size() >= MAX_WAITERS
                || queued == null && settlementWaiters.size() >= MAX_PENDING) {
            replySettlement(replyTo, new SettlementReply(transferId, SettlementStatus.UNAVAILABLE));
            return;
        }
        var waiting = settlementWaiters.computeIfAbsent(transferId,
                t -> new SettlementWaiters(payout, new ArrayList<>()));
        if (replyTo != null) {
            waiting.replies().add(replyTo);
        }
        if (recorded == null && queued == null) {
            enqueue(BetRoomCodec.settlement(ids.next(), transferId, payout));
        } else if (recorded != null && queued == null) {
            issueSettlement(transferId);
        }
    }

    private void replySettlement(Object replyTo, SettlementReply reply) {
        if (replyTo != null) {
            io.reply(replyTo, reply);
        }
    }

    public void playSpin(PlaySpin cmd, Object replyTo) {
        if (phase == Phase.SERVING && archive.compacted() && ledger.spinByAction(cmd.actionId()) == null
                && !uncommittedSpins.containsKey(cmd.actionId())) {
            archive.lookup(new Key(cmd.actionId(), false), row -> {
                if (row == null) {
                    admitSpin(cmd, replyTo);
                } else {
                    io.reply(replyTo, ReceiptCodec.replaySpin(row, cmd));
                }
            }, () -> io.reply(replyTo, new SpinReply(SpinStatus.UNAVAILABLE, null, 0)));
            return;
        }
        admitSpin(cmd, replyTo);
    }

    private void admitSpin(PlaySpin cmd, Object replyTo) {
        if (phase != Phase.SERVING) {
            io.reply(replyTo, new SpinReply(phase == Phase.FAULTED ? SpinStatus.UNAVAILABLE : SpinStatus.MOVED, null, 0));
            return;
        }
        var existing = ledger.spinByAction(cmd.actionId());
        if (existing != null) {
            var intent = existing.intent();
            if (intent.userId() != cmd.userId() || intent.currency() != cmd.currency()
                    || intent.amount() != cmd.amount()) {
                io.reply(replyTo, new SpinReply(SpinStatus.MISMATCH, null, 0));
            } else if (existing.outcome() != null) {
                io.reply(replyTo, spinReply(existing));
            } else {
                waitForSpin(cmd, replyTo);
            }
            return;
        }
        var queued = uncommittedSpins.get(cmd.actionId());
        if (queued != null && !queued.equals(cmd)) {
            io.reply(replyTo, new SpinReply(SpinStatus.MISMATCH, null, 0));
            return;
        }
        if (queued != null) {
            waitForSpin(cmd, replyTo);
            return;
        }
        boolean accepted;
        try {
            accepted = instantRules != null && cmd.amount() > 0 && instantRules.accepts(cmd.amount());
        } catch (IllegalArgumentException invalid) {
            accepted = false;
        } catch (RuntimeException ruleError) {
            io.ruleRejected(roomId, "instant.accepts", ruleError);
            io.reply(replyTo, new SpinReply(SpinStatus.UNAVAILABLE, null, 0));
            return;
        }
        if (!accepted) {
            io.reply(replyTo, new SpinReply(SpinStatus.INVALID, null, 0));
            return;
        }
        if (atCapacity()) {
            io.reply(replyTo, new SpinReply(SpinStatus.RATE_LIMITED, null, 0));
            return;
        }
        // Module có thể từ chối tham số chi tiết. Chỉ đưa lệnh vào hàng chờ khi đã có kết quả hợp lệ.
        InstantRules.Draw draw;
        try {
            draw = instantRules.draw(cmd.currency(), cmd.amount());
        } catch (IllegalArgumentException invalid) {
            io.reply(replyTo, new SpinReply(SpinStatus.INVALID, null, 0));
            return;
        } catch (RuntimeException ruleError) {
            // Chưa ghi gì: chỉ lượt này không chơi được, client gửi lại cùng mã sau.
            io.ruleRejected(roomId, "instant.draw", ruleError);
            io.reply(replyTo, new SpinReply(SpinStatus.UNAVAILABLE, null, 0));
            return;
        }
        var spin = new SpinIntent(ids.next(), cmd.actionId(), cmd.userId(), cmd.currency(), cmd.amount(), draw);
        var record = BetRoomCodec.spin(ids.next(), spin);
        uncommittedSpins.put(cmd.actionId(), cmd);
        waitForSpin(cmd, replyTo);
        enqueue(record);
    }

    private void issueSpin(UUID transfer) {
        var spin = ledger.spinByTransfer(transfer);
        if (spin != null && spin.outcome() == null && !outcomeQueued.contains(transfer)
                && walletInFlight.add(transfer)) {
            io.spin(Journaled.committed(spin.intent(), roomId, spin.seq(), spin.epoch()));
        }
    }

    public void onSpinResult(UUID transfer, SpinOutcome outcome) {
        walletInFlight.remove(transfer);
        var spin = ledger.spinByTransfer(transfer);
        if (phase != Phase.SERVING || spin == null || spin.outcome() != null || outcomeQueued.contains(transfer)) {
            return;
        }
        if (outcome.status() == SpinOutcome.Status.UNKNOWN) {
            io.later(retryDelay(transfer), () -> {
                if (phase == Phase.SERVING) {
                    issueSpin(transfer);
                }
            });
        } else {
            outcomeQueued.add(transfer);
            enqueue(BetRoomCodec.resolvedSpin(ids.next(), transfer, outcome));
        }
    }

    static SpinReply spinReply(BetLedger.Spin spin) {
        var status = switch (spin.outcome().status()) {
            case PAID -> SpinStatus.COMMITTED;
            case REJECTED -> SpinStatus.REJECTED;
            case MISMATCH -> SpinStatus.MISMATCH;
            case EXPIRED -> SpinStatus.EXPIRED;
            case UNKNOWN -> throw new IllegalStateException("unresolved spin reply");
        };
        return new SpinReply(status, spin.intent(), spin.outcome().jackpot());
    }

    private void answerSpin(UUID action, SpinReply reply) {
        var targets = spinWaiters.remove(action);
        if (targets != null) {
            targets.forEach(target -> io.reply(target, reply));
        }
    }

    public void onHoldResult(UUID transferId, HoldOutcome outcome) {
        walletInFlight.remove(transferId);
        if (phase != Phase.SERVING) {
            return; // phục hồi sẽ gọi lại ví với cùng transferId
        }
        Bet b = ledger.byTransfer(transferId).orElse(null);
        if (b != null && b.status() == Status.EXCLUDING) {
            // BETS_LOCKED đã commit trong lúc hold đang bay (cancel bị hoãn vì mã đang bận): giờ mới huỷ.
            issueCancel(transferId);
            return;
        }
        if (b == null || b.status() != Status.INTENT || outcomeQueued.contains(transferId) || closing) {
            // Đã có kết quả, hoặc đã/sắp bị quyết định loại: BETS_LOCKED đang chờ ghi sẽ loại mọi vé chưa có
            // BET_HELD, và cancel sẽ lo phần ví. Ghi BET_HELD sau BETS_LOCKED là vi phạm luật phòng.
            return;
        }
        switch (outcome) {
            case HELD -> {
                outcomeQueued.add(transferId);
                enqueue(BetRoomCodec.held(ids.next(), transferId));
            }
            case REJECTED -> {
                outcomeQueued.add(transferId);
                enqueue(BetRoomCodec.rejected(ids.next(), transferId));
            }
            case UNKNOWN -> io.later(retryDelay(transferId), () -> {
                if (phase == Phase.SERVING) {
                    issueHold(transferId);
                }
            });
        }
    }

    public void onCancelResult(UUID transferId, boolean confirmed) {
        walletInFlight.remove(transferId);
        if (phase != Phase.SERVING) {
            return;
        }
        Bet b = ledger.byTransfer(transferId).orElse(null);
        if (b == null || b.status() != Status.EXCLUDING || outcomeQueued.contains(transferId)) {
            return;
        }
        if (confirmed) {
            outcomeQueued.add(transferId);
            enqueue(BetRoomCodec.excluded(ids.next(), transferId));
        } else {
            io.later(retryDelay(transferId), () -> {
                if (phase == Phase.SERVING) {
                    issueCancel(transferId);
                }
            });
        }
    }

    public void onSettlementResult(UUID transferId, SettlementOutcome outcome) {
        if (!walletInFlight.remove(transferId) || phase != Phase.SERVING || outcomeQueued.contains(transferId)) {
            return;
        }
        var settlement = ledger.settlement(transferId).orElseThrow();
        switch (outcome) {
            case FINISHED -> {
                outcomeQueued.add(transferId);
                enqueue(BetRoomCodec.settled(ids.next(), transferId));
            }
            case EXPIRED -> {
                if (settlement.stage() != SettlementStage.POSTING) {
                    throw new IllegalStateException("unexpected expiry while compensating " + transferId);
                }
                outcomeQueued.add(transferId);
                enqueue(BetRoomCodec.expired(ids.next(), transferId));
            }
            case UNKNOWN -> io.later(retryDelay(transferId), () -> {
                if (phase == Phase.SERVING) {
                    issueSettlement(transferId);
                }
            });
            case REJECTED -> answerSettlement(transferId, SettlementStatus.REJECTED);
        }
    }

    // ---------------------------------------------------------------- trao phòng có kế hoạch

    /**
     * Trao phòng ở ranh giới an toàn giữa hai ván: ván đã khoá, mọi vé đã có kết quả, không còn bản ghi chờ.
     * Trả false nếu chưa tới ranh giới. Các bước: HANDOFF_READY → ảnh chụp → trả phòng (owner_node = NULL);
     * node được chọn rào với thế hệ hiện tại để nhận.
     */
    public boolean handOff() {
        if (phase != Phase.SERVING || archive.busy() || (instantRules == null && stateRoom == null && ledger.open())
                || ledger.hasUnresolved() || inFlight != null || !queue.isEmpty()
                || !uncommittedActions.isEmpty() || closing || opening || !deferred.isEmpty()
                || (roundRules != null && (ledger.resultRound() != ledger.round()
                        || !ledger.currentRoundHeldToSettle().isEmpty()))) {
            return false;
        }
        phase = Phase.HANDING_OFF;
        inFlight = BetRoomCodec.handoffReady(ids.next());
        io.append(roomId, epoch, lastSeq, inFlight);
        return true;
    }

    public void onSnapshotSaved(long seq, boolean ok) {
        if (seq == lastSeq) {
            onSnapshotSaved(ok);
        }
    }

    public void onSnapshotSaved(boolean ok) {
        if (phase != Phase.HANDING_OFF || inFlight != null) {
            return; // ảnh chụp định kỳ: lỗi không sao, lần sau chụp lại
        }
        if (ok || ++handoffSnapshotFailures >= HANDOFF_SNAPSHOT_ATTEMPTS) {
            // Ảnh chụp chỉ giúp chủ sau phục hồi nhanh; journal vẫn đủ. Không treo ở HANDING_OFF vì kho ảnh lỗi.
            io.release(roomId, epoch);
        } else {
            io.later(RETRY_MS, () -> {
                if (phase == Phase.HANDING_OFF) {
                    io.saveSnapshot(roomId, new Snapshot(lastSeq, epoch, snapshot()));
                }
            });
        }
    }

    /** Trả phòng xong (hoặc không rõ: node sẽ thấy mình vẫn là chủ mà không giữ phòng và trả lại). */
    public void onReleased(boolean ok) {
        if (phase == Phase.HANDING_OFF) {
            stop(Phase.HANDED_OFF);
        }
    }

    // ---------------------------------------------------------------- ghi journal

    public void onAppended(AppendOutcome outcome) {
        if (inFlight == null || (phase != Phase.SERVING && phase != Phase.HANDING_OFF)) {
            return;
        }
        switch (outcome) {
            case Committed c -> {
                JournalRecord rec = inFlight;
                inFlight = null;
                apply(new JournalEntry(c.seq(), epoch, rec.recordId(), rec.kind(), rec.payload()));
                lastSeq = c.seq();
                afterCommit(rec);
                pump();
            }
            case Denied d -> {
                JournalRecord refused = inFlight;
                inFlight = null;
                if (refused.kind() == StateRoom.CHANGED) {
                    stateRoom.abandon(CommandStatus.BUSY);
                } else if (refused.kind() == BetRoomCodec.SPIN_INTENT) {
                    UUID action = BetRoomCodec.readSpin(refused.payload()).actionId();
                    uncommittedSpins.remove(action);
                    var status = d.rateLimited() ? SpinStatus.RATE_LIMITED : SpinStatus.UNAVAILABLE;
                    answerSpin(action, new SpinReply(status, null, 0));
                } else {
                    UUID action = BetRoomCodec.readIntent(refused.payload()).actionId();
                    uncommittedActions.remove(action);
                    List<Object> targets = waiters.remove(action);
                    BetStatus status = d.rateLimited() ? BetStatus.RATE_LIMITED : BetStatus.UNAVAILABLE;
                    BetReply reply = new BetReply(action, status, null, ledger.round());
                    targets.forEach(target -> io.reply(target, reply));
                }
                pump();
            }
            case Lost l -> stop(Phase.STOPPED);
            case Unknown u -> {
                if (phase == Phase.HANDING_OFF) {
                    stop(Phase.STOPPED); // node nhận sẽ rào và đọc lại
                    return;
                }
                phase = Phase.RECOVERING;
                io.recover(roomId, lastSeq);
            }
        }
    }

    private void enqueue(JournalRecord rec) {
        queue.addLast(rec);
        pump();
    }

    private void pump() {
        while (phase == Phase.SERVING && inFlight == null && !queue.isEmpty()) {
            JournalRecord next = queue.pollFirst();
            if (stillValid(next)) {
                inFlight = next;
                io.append(roomId, epoch, lastSeq, inFlight);
            }
        }
    }

    /**
     * Kiểm lại ngay trước khi ghi, trên trạng thái đã commit mới nhất: bản ghi xếp hàng từ trước có thể đã hết hợp lệ
     * vì các bản ghi đứng trước nó. Bản ghi không hợp lệ bị bỏ (việc tương ứng sẽ được làm lại theo trạng thái mới).
     */
    private boolean stillValid(JournalRecord rec) {
        return switch (rec.kind()) {
            case BetRoomCodec.BET_INTENT -> {
                // Ý định chỉ được xếp khi ván mở và chưa có lệnh khoá, nên luôn đứng trước BETS_LOCKED.
                if (!ledger.open() || BetRoomCodec.readIntent(rec.payload()).round() != ledger.round()) {
                    throw new IllegalStateException("queued intent no longer valid in room " + roomId + ": " + rec);
                }
                yield true;
            }
            case BetRoomCodec.BET_HELD, BetRoomCodec.BET_REJECTED -> {
                UUID t = BetRoomCodec.readTransferId(rec.payload());
                boolean ok = ledger.byTransfer(t).map(b -> b.status() == Status.INTENT).orElse(false);
                if (!ok) {
                    retryAttempts.remove(t);
                    outcomeQueued.remove(t);
                }
                yield ok;
            }
            case BetRoomCodec.BET_EXCLUDED -> {
                UUID t = BetRoomCodec.readTransferId(rec.payload());
                boolean ok = ledger.byTransfer(t).map(b -> b.status() == Status.EXCLUDING).orElse(false);
                if (!ok) {
                    retryAttempts.remove(t);
                    outcomeQueued.remove(t);
                }
                yield ok;
            }
            case BetRoomCodec.BETS_LOCKED -> {
                boolean ok = ledger.open() && BetRoomCodec.readRound(rec.payload()) == ledger.round();
                if (!ok) {
                    closing = false;
                }
                yield ok;
            }
            case BetRoomCodec.ROUND_OPENED -> {
                boolean ok = !ledger.open() && !ledger.hasUnresolved()
                        && BetRoomCodec.readRound(rec.payload()) == ledger.round() + 1;
                if (!ok) {
                    opening = false;
                }
                yield ok;
            }
            default -> true;
        };
    }

    /** Việc làm sau khi một bản ghi của chính mình đã commit (đã áp vào ledger). */
    private void afterCommit(JournalRecord rec) {
        switch (rec.kind()) {
            case BetRoomCodec.BET_INTENT -> {
                BetIntent i = BetRoomCodec.readIntent(rec.payload());
                uncommittedActions.remove(i.actionId());
                issueHold(i.transferId());
            }
            case BetRoomCodec.BET_HELD, BetRoomCodec.BET_REJECTED, BetRoomCodec.BET_EXCLUDED -> {
                UUID t = BetRoomCodec.readTransferId(rec.payload());
                retryAttempts.remove(t);
                outcomeQueued.remove(t);
                ledger.byTransfer(t).ifPresent(this::answer);
            }
            case BetRoomCodec.BETS_LOCKED -> {
                closing = false;
                resolvePending();
                drainDeferred();
                notifyRoundChanged();
            }
            case BetRoomCodec.ROUND_OPENED -> {
                opening = false;
                checkpoint(roundRules == null);
                drainDeferred();
                notifyRoundChanged();
            }
            case BetRoomCodec.ROUND_WINDOW, BetRoomCodec.ROUND_RESULT -> notifyRoundChanged();
            case BetRoomCodec.SPIN_INTENT -> {
                var intent = BetRoomCodec.readSpin(rec.payload());
                uncommittedSpins.remove(intent.actionId());
                issueSpin(intent.transferId());
            }
            case BetRoomCodec.SPIN_RESOLVED -> {
                UUID transfer = BetRoomCodec.readResolvedSpin(rec.payload()).transferId();
                retryAttempts.remove(transfer);
                outcomeQueued.remove(transfer);
                var spin = ledger.spinByTransfer(transfer);
                answerSpin(spin.intent().actionId(), spinReply(spin));
                checkpoint();
            }
            case StateRoom.CHANGED -> {
                stateRoom.complete(true);
                io.stateChanged(this);
                checkpoint();
            }
            case BetRoomCodec.HANDOFF_READY -> io.saveSnapshot(roomId, new Snapshot(lastSeq, epoch, snapshot()));
            case BetRoomCodec.SETTLEMENT -> issueSettlement(BetRoomCodec.readPayout(rec.payload()).transferId());
            case BetRoomCodec.BET_EXPIRED -> {
                UUID transfer = BetRoomCodec.readTransferId(rec.payload());
                retryAttempts.remove(transfer);
                outcomeQueued.remove(transfer);
                issueSettlement(transfer);
            }
            case BetRoomCodec.BET_SETTLED -> {
                UUID transfer = BetRoomCodec.readTransferId(rec.payload());
                retryAttempts.remove(transfer);
                outcomeQueued.remove(transfer);
                answerSettlement(transfer, SettlementStatus.FINISHED);
                archiveIfDue();
            }
            default -> throw new IllegalStateException("unknown journal kind " + rec.kind());
        }
    }

    private void notifyRoundChanged() {
        if (roundRules != null) {
            io.stateChanged(this);
        }
    }

    private void checkpoint() {
        checkpoint(false);
    }

    private void checkpoint(boolean force) {
        if (!archiveIfDue() && (force || lastSeq - lastSnapshotSeq >= 512)) {
            lastSnapshotSeq = lastSeq;
            io.saveSnapshot(roomId, new Snapshot(lastSeq, epoch, snapshot()));
        }
    }

    /** Chỉ thu gọn sau xác nhận lưu bền. Khi bị ngắt ở giữa, chủ sau vẫn đọc được ảnh đầy đủ. */
    private boolean archiveIfDue() {
        if (!archive.enabled()) {
            return false;
        }
        if (archive.writing()) {
            return true;
        }
        if (stateRoom == null ? ledger.finishedCount() < ReceiptArchive.BATCH
                : stateRoom.receiptCount() < StateRoom.MAX_RECEIPTS / 2) {
            return false;
        }
        var rows = stateRoom == null ? ledger.terminalReceipts(256) : stateRoom.terminalReceipts(ReceiptArchive.BATCH);
        archive.store(epoch, lastSeq, rows, () -> {
            if (stateRoom == null) {
                rows.forEach(ledger::forget);
            } else {
                rows.forEach(stateRoom::forget);
            }
            if (phase == Phase.SERVING) {
                checkpoint(true);
            }
        });
        return true;
    }

    /** Gọi lại ví cho ý định, quyết định huỷ hoặc chốt còn dở, dùng cùng mã đã ghi. */
    private void resolvePending() {
        for (Bet b : ledger.unresolved()) {
            if (b.status() == Status.INTENT) {
                issueHold(b.intent().transferId());
            } else {
                issueCancel(b.intent().transferId());
            }
        }
        ledger.unsettled().forEach(this::issueSettlement);
        ledger.pendingSpins().forEach(this::issueSpin);
    }

    private void issueHold(UUID transferId) {
        Bet b = ledger.byTransfer(transferId).orElseThrow();
        if (b.status() != Status.INTENT || !walletInFlight.add(transferId)) {
            return;
        }
        io.hold(Journaled.committed(b.intent(), roomId, b.intentSeq(), b.intentEpoch()));
    }

    private void issueCancel(UUID transferId) {
        Bet b = ledger.byTransfer(transferId).orElseThrow();
        if (b.status() != Status.EXCLUDING || !walletInFlight.add(transferId)) {
            return;
        }
        ExcludeDecision decision = new ExcludeDecision(transferId, b.intent().userId());
        io.cancel(Journaled.committed(decision, roomId, b.decisionSeq(), b.decisionEpoch()));
    }

    private void issueSettlement(UUID transferId) {
        var settlement = ledger.settlement(transferId).orElseThrow();
        if (settlement.stage() == SettlementStage.FINISHED || outcomeQueued.contains(transferId)
                || !walletInFlight.add(transferId)) {
            return;
        }
        BetIntent bet = ledger.byTransfer(transferId).orElseThrow().intent();
        var decision = new SettlementDecision(bet, settlement.payout(),
                settlement.stage() == SettlementStage.COMPENSATING);
        io.settle(Journaled.committed(decision, roomId, settlement.seq(), settlement.epoch()));
    }

    private void answerSettlement(UUID transferId, SettlementStatus status) {
        var waiting = settlementWaiters.remove(transferId);
        if (waiting != null) {
            var reply = new SettlementReply(transferId, status);
            waiting.replies().forEach(target -> io.reply(target, reply));
        }
    }

    private void drainDeferred() {
        if (deferred.isEmpty()) {
            return;
        }
        List<Deferred> again = new ArrayList<>(deferred);
        deferred.clear();
        again.forEach(d -> placeBet(d.cmd(), d.replyTo()));
    }

    private void answerResolvedWaiters() {
        for (UUID actionId : List.copyOf(waiters.keySet())) {
            ledger.byAction(actionId).filter(b -> b.status().resolved()).ifPresent(this::answer);
        }
    }

    private void answer(Bet b) {
        List<Object> ws = waiters.remove(b.intent().actionId());
        if (ws != null) {
            BetReply r = reply(b);
            ws.forEach(w -> io.reply(w, r));
        }
    }

    private BetReply reply(Bet b) {
        BetStatus s = switch (b.status()) {
            case HELD -> BetStatus.HELD;
            case REJECTED -> BetStatus.REJECTED;
            case EXCLUDED -> BetStatus.EXCLUDED;
            case INTENT, EXCLUDING -> throw new IllegalStateException("not resolved: " + b);
        };
        return new BetReply(b.intent().actionId(), s, b.intent().transferId(), b.intent().round());
    }

    private BetReply moved(PlaceBet cmd) {
        return new BetReply(cmd.actionId(), BetStatus.MOVED, null, ledger.round());
    }

    private BetReply unavailable(PlaceBet cmd) {
        return new BetReply(cmd.actionId(), BetStatus.UNAVAILABLE, null, ledger.round());
    }

    private static boolean sameContent(BetIntent i, PlaceBet c) {
        return i.round() == c.round() && i.userId() == c.userId() && i.currency() == c.currency()
                && i.amount() == c.amount() && i.selection() == c.selection();
    }

    /**
     * Cô lập phòng sau một lỗi bất ngờ của luật hoặc của chính phòng (E1). Phòng ngừng nhận lệnh nhưng GIỮ quyền chủ:
     * nếu trả phòng, node khác sẽ nhận lại, chạy lại đúng chỗ hỏng và lặp lỗi mãi. Mọi người đang chờ nhận trả lời
     * "chưa phục vụ được" (không phải kết quả cuối) để gửi lại cùng mã sau. Phần đã commit giữ nguyên; bản ghi đang ghi
     * dở và kết quả ví đến sau bị bỏ qua, chủ sau đọc lại journal và hỏi lại ví với cùng mã. Gọi nhiều lần không sao.
     */
    public void fault(String stage, Throwable cause) {
        if (phase == Phase.STOPPED || phase == Phase.HANDED_OFF || phase == Phase.FAULTED) {
            return;
        }
        phase = Phase.FAULTED;
        archive.stop();
        faultStage = stage;
        faultCause = cause;
        retryAttempts.clear();
        queue.clear();
        inFlight = null;
        uncommittedActions.clear();
        uncommittedSpins.clear();
        if (stateRoom != null) {
            stateRoom.abandon(CommandStatus.BUSY);
        }
        for (var e : waiters.entrySet()) {
            BetReply r = new BetReply(e.getKey(), BetStatus.UNAVAILABLE, null, ledger.round());
            e.getValue().forEach(w -> io.reply(w, r));
        }
        waiters.clear();
        List.copyOf(spinWaiters.keySet())
                .forEach(id -> answerSpin(id, new SpinReply(SpinStatus.UNAVAILABLE, null, 0)));
        List.copyOf(settlementWaiters.keySet()).forEach(t -> answerSettlement(t, SettlementStatus.UNAVAILABLE));
        deferred.forEach(d -> io.reply(d.replyTo(), unavailable(d.cmd())));
        deferred.clear();
        io.faulted(roomId, epoch, stage, cause);
        try {
            notifyRoundChanged(); // cửa cược hiện là đóng: không báo sẵn sàng giả
        } catch (RuntimeException presentation) {
            cause.addSuppressed(presentation);
        }
    }

    /** Dừng phòng: trả MOVED cho mọi người đang chờ; client gửi lại cùng actionId tới chủ mới. */
    public void stop(Phase reason) {
        if (phase == Phase.STOPPED || phase == Phase.HANDED_OFF) {
            return;
        }
        phase = reason;
        archive.stop();
        if (stateRoom != null) {
            stateRoom.complete(false);
        }
        for (var e : waiters.entrySet()) {
            BetReply r = new BetReply(e.getKey(), BetStatus.MOVED, null, ledger.round());
            e.getValue().forEach(w -> io.reply(w, r));
        }
        waiters.clear();
        List.copyOf(spinWaiters.keySet()).forEach(id -> answerSpin(id, new SpinReply(SpinStatus.MOVED, null, 0)));
        List.copyOf(settlementWaiters.keySet()).forEach(t -> answerSettlement(t, SettlementStatus.MOVED));
        deferred.forEach(d -> io.reply(d.replyTo(), moved(d.cmd())));
        deferred.clear();
        retryAttempts.clear();
        queue.clear();
        inFlight = null;
        io.stopped(roomId, reason);
    }
}
