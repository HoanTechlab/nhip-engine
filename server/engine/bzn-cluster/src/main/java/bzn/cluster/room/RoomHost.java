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
import java.util.Arrays;
import java.util.HashSet;
import java.util.HexFormat;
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
     * {@code RECONCILING} cho phép kết thúc việc đã ghi và khoá ván, chưa nhận lệnh mới từ cổng.
     */
    public enum Phase { NEW, FENCING, RECOVERING, RECONCILING, SERVING, HANDING_OFF, STOPPED, HANDED_OFF, FAULTED }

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

    public record PlaySpin(UUID actionId, long userId, int currency, long amount, byte[] parameters) {
        public PlaySpin(UUID actionId, long userId, int currency, long amount) {
            this(actionId, userId, currency, amount, new byte[0]);
        }

        public PlaySpin {
            if (parameters.length > InstantRules.MAX_PARAMETERS) {
                throw new IllegalArgumentException("Tham số lượt vượt giới hạn");
            }
            parameters = parameters.clone();
        }

        @Override public byte[] parameters() { return parameters.clone(); }

        String parametersHash() {
            return parameters.length == 0 ? "" : HexFormat.of().formatHex(ReceiptCodec.hash(parameters));
        }

        @Override public boolean equals(Object other) {
            return other instanceof PlaySpin s && actionId.equals(s.actionId) && userId == s.userId
                    && currency == s.currency && amount == s.amount && Arrays.equals(parameters, s.parameters);
        }

        @Override public int hashCode() {
            return 31 * actionId.hashCode() + Arrays.hashCode(parameters);
        }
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
    static final int MAX_TICKETS = 100_000;
    private final Map<UUID, Integer> retryAttempts = new LinkedHashMap<>();

    private long retryDelay(UUID transfer) {
        int attempt = retryAttempts.merge(transfer, 1, (a, b) -> Math.min(5, a + b));
        return (RETRY_MS << (attempt - 1)) + Math.floorMod(transfer.hashCode(), 100);
    }

    private boolean atCapacity() {
        // Ngân sách theo lệnh đang xử lý, không phụ thuộc độ dài hàng đợi sau khi rút lô.
        int queued = uncommittedActions.size() + (instantRoom == null ? 0 : instantRoom.pendingCount());
        return queued + ledger.pendingMoney() >= MAX_PENDING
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

    /** Lưu ảnh chụp lúc trao phòng lỗi liên tiếp quá số lần này thì trả phòng không kèm ảnh (journal vẫn đủ). */
    static final int HANDOFF_SNAPSHOT_ATTEMPTS = 10;

    private final long roomId;
    private final RoomIo io;
    private final ReceiptArchive archive;
    private final Uuid7Generator ids;
    private final RoundRoom roundRoom;
    private final InstantRoom instantRoom;
    private final StateRoom stateRoom;
    private long tickGeneration;
    private Phase phase = Phase.NEW;
    private long epoch;
    private long lastSeq;
    private long lastSnapshotSeq;
    private BetLedger ledger = new BetLedger();
    private final ArrayDeque<JournalRecord> queue = new ArrayDeque<>();
    private List<JournalRecord> inFlight = List.of();
    private final Map<UUID, PlaceBet> uncommittedActions = new LinkedHashMap<>();
    private final Map<UUID, List<Object>> waiters = new LinkedHashMap<>();
    private final Map<UUID, SettlementWaiters> settlementWaiters = new LinkedHashMap<>();
    private final List<Deferred> deferred = new ArrayList<>();
    private final Set<UUID> walletInFlight = new HashSet<>();
    private final Set<UUID> outcomeQueued = new HashSet<>();
    private int handoffSnapshotFailures;
    private boolean draining;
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
        this.roundRoom = rules == null || rules instanceof RoundRules
                ? new RoundRoom((RoundRules) rules, clock, ids) : null;
        this.instantRoom = rules instanceof InstantRules instant ? new InstantRoom(instant, ids, io, roomId) : null;
        this.stateRoom = rules instanceof StateRules state ? new StateRoom(state, io) : null;
    }

    public boolean betsOpen() {
        return phase == Phase.SERVING && roundRoom != null && roundRoom.open(ledger);
    }

    public long roomId() {
        return roomId;
    }

    public Phase phase() {
        return phase;
    }

    private boolean active() {
        return phase == Phase.SERVING || phase == Phase.RECONCILING;
    }

    private boolean recoveryPending() {
        return ledger.hasUnresolved() || roundRoom != null && roundRoom.needsSettlement(ledger);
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
        return roundRoom == null ? List.of() : roundRoom.outcome(ledger);
    }

    public boolean hasCustomState() {
        return stateRoom != null;
    }

    public long stateVersion() {
        return stateRoom == null ? lastSeq : stateRoom.version();
    }

    public boolean hasPrivateView() {
        return stateRoom != null && stateRoom.privateView();
    }

    public byte[] playerState(long authenticatedUser) {
        return stateRoom.individual(authenticatedUser);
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
        int matched = 0;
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
            if (!inFlight.isEmpty()) {
                if (matched >= inFlight.size() || !e.recordId().equals(inFlight.get(matched).recordId())
                        || e.epoch() != epoch || e.kind() != inFlight.get(matched).kind()
                        || !java.util.Arrays.equals(e.payload(), inFlight.get(matched).payload())) {
                    throw new IllegalStateException("Nhật ký khác lô đang chờ");
                }
                matched++;
            }
        }
        if (lastSeq != r.head().lastSeq()) {
            throw new IllegalStateException("Nhật ký không đủ để phục hồi phòng " + roomId);
        }
        if (roundRoom != null) {
            roundRoom.synchronize(ledger, r.observedAt());
        }
        // Sau OPEN, chỉ chủ mới của phòng thủ công đã trả sạch mới được tự mở ván kế tiếp.
        // Phải chờ ROUND_OPENED ghi bền trước khi nhận vé. Bàn giao thông thường vẫn giữ nguyên ván.
        boolean resume = r.resumeAfterDrain() && roundRoom != null && !roundRoom.automatic()
                && !draining && !ledger.open() && !ledger.hasUnpaidHolds() && !recoveryPending();
        phase = resume || recoveryPending() ? Phase.RECONCILING : Phase.SERVING;
        if (!inFlight.isEmpty()) {
            var written = inFlight;
            inFlight = List.of();
            if (matched == written.size()) {
                written.forEach(this::afterCommit);
            } else if (matched == 0) {
                written.reversed().forEach(queue::addFirst);
            } else {
                throw new IllegalStateException("Nhật ký thiếu một phần lô");
            }
        }
        if (resume || roundRoom != null && roundRoom.expired(ledger)) {
            advanceRound(null);
        }
        resolvePending();
        answerResolvedWaiters();
        archiveIfDue();
        drainDeferred();
        pump();
        scheduleRound();
        // Chủ cũ có thể đã ghi thành công rồi dừng trước khi phát sự kiện.
        if (stateRoom != null && matched == 0 && stateRoom.version() > 0) {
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
            case NEW, FENCING, RECOVERING, RECONCILING -> {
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
        try {
            valid = roundRoom != null && roundRoom.accepts(cmd);
        } catch (IllegalArgumentException invalid) {
            valid = false;
        } catch (RuntimeException ruleError) {
            io.ruleRejected(roomId, "round.accepts", ruleError);
            io.reply(replyTo, unavailable(cmd));
            return;
        }
        if (!valid) {
            io.reply(replyTo, new BetReply(cmd.actionId(), BetStatus.INVALID, null, ledger.round()));
            return;
        }
        if (roundRoom.shouldWait(ledger, cmd)) {
            // Chờ BETS_LOCKED / ROUND_OPENED commit để trả lời dựa trên sự kiện bền.
            defer(cmd, replyTo);
            return;
        }
        BetStatus status = roundRoom.rejection(ledger, cmd);
        if (status != null) {
            io.reply(replyTo, new BetReply(cmd.actionId(), status, null, ledger.round()));
            return;
        }
        if (atCapacity() || ledger.roundSize() + uncommittedActions.size() >= MAX_TICKETS) {
            limited(cmd, replyTo);
            return;
        }
        JournalRecord record = roundRoom.intent(ledger, cmd);
        uncommittedActions.put(cmd.actionId(), cmd);
        waitForBet(cmd, replyTo);
        enqueue(record);
    }

    /** Chuyển ván: đang mở thì khoá cược; đã khoá và mọi vé đã có kết quả thì mở ván mới. */
    public void advanceRound(Object replyTo) {
        archive.afterReads(() -> advanceNow(replyTo), () -> {
            if (replyTo != null) {
                io.reply(replyTo, new RoundReply(true, ledger.round(), ledger.open()));
            }
        });
    }

    /**
     * Lệnh quản lý chạy trên hộp thư chủ. True chỉ cho biết đã nhận yêu cầu.
     * Chỉ công bố hoàn ván khi kết quả huỷ đã ghi bền. Sau khi có kết quả thì chốt tiếp như cũ.
     */
    public boolean requestRoundCancellation(long expectedRound) {
        if (phase != Phase.SERVING || roundRoom == null || !inFlight.isEmpty() || !queue.isEmpty()
                || archive.busy() || !settlementWaiters.isEmpty()) {
            return false;
        }
        var record = roundRoom.cancel(ledger, expectedRound);
        if (record == null) return false;
        enqueue(record);
        return true;
    }

    private void advanceNow(Object replyTo) {
        if (!active() || roundRoom == null) {
            if (replyTo != null) {
                io.reply(replyTo, new RoundReply(true, ledger.round(), ledger.open()));
            }
            return;
        }
        if (draining && !ledger.open()) {
            if (replyTo != null) io.reply(replyTo, new RoundReply(false, ledger.round(), false));
            return;
        }
        var record = roundRoom.advance(ledger, !settlementWaiters.isEmpty());
        if (record != null) {
            enqueue(record);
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
        if (roundRoom == null || !roundRoom.automatic() || !active()) {
            return;
        }
        long generation = ++tickGeneration;
        var deadline = roundRoom.deadline(roomId, ledger);
        io.later(roundRoom.waitMillis(deadline), () -> {
            if (!active() || tickGeneration != generation) {
                return;
            }
            tickGeneration++;
            var current = roundRoom.deadline(roomId, ledger);
            if (deadline != null && current != null && !deadline.equals(current)) {
                scheduleRound();
                return;
            }
            try {
                roundRoom.tick(ledger, !inFlight.isEmpty() || !queue.isEmpty(), this::enqueue,
                        () -> advanceRound(null), (id, payout) -> settleBet(id, payout, null));
            } catch (RuntimeException | Error failure) {
                fault(roundRoom.stage(), failure);
                return;
            }
            scheduleRound();
        });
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
        if (!active()) {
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
        if (roundRoom != null && roundRoom.automatic() && recorded == null
                && (ledger.resultRound() != ledger.round() || roundRoom.plannedPayout(ledger, transferId) != payout)) {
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
                && instantRoom != null && !instantRoom.queued(cmd.actionId())) {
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
            io.reply(replyTo, new SpinReply(phase == Phase.FAULTED || phase == Phase.RECONCILING
                    ? SpinStatus.UNAVAILABLE : SpinStatus.MOVED, null, 0));
            return;
        }
        if (instantRoom == null) {
            io.reply(replyTo, new SpinReply(SpinStatus.INVALID, null, 0));
            return;
        }
        JournalRecord record = instantRoom.prepare(cmd, replyTo, ledger, atCapacity());
        if (record != null) {
            enqueue(record);
        }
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
        if (!active() || spin == null || spin.outcome() != null || outcomeQueued.contains(transfer)) {
            return;
        }
        if (outcome.status() == SpinOutcome.Status.UNKNOWN) {
            io.later(retryDelay(transfer), () -> {
                if (active()) {
                    issueSpin(transfer);
                }
            });
        } else {
            outcomeQueued.add(transfer);
            enqueue(BetRoomCodec.resolvedSpin(ids.next(), transfer, outcome));
        }
    }

    public void onHoldResult(UUID transferId, HoldOutcome outcome) {
        walletInFlight.remove(transferId);
        if (!active()) {
            return; // phục hồi sẽ gọi lại ví với cùng transferId
        }
        Bet b = ledger.byTransfer(transferId).orElse(null);
        if (b != null && b.status() == Status.EXCLUDING) {
            // BETS_LOCKED đã commit trong lúc hold đang bay (cancel bị hoãn vì mã đang bận): giờ mới huỷ.
            issueCancel(transferId);
            return;
        }
        if (b == null || b.status() != Status.INTENT || outcomeQueued.contains(transferId) || roundRoom.closing()) {
            // Đã có kết quả, hoặc đã/sắp bị quyết định loại: BETS_LOCKED đang chờ ghi sẽ loại mọi vé chưa có
            // BET_HELD, và cancel sẽ lo phần ví. Ghi BET_HELD sau BETS_LOCKED là vi phạm luật phòng.
            return;
        }
        if (roundRoom.expired(ledger)) {
            advanceRound(null);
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
                if (active()) {
                    issueHold(transferId);
                }
            });
        }
    }

    public void onCancelResult(UUID transferId, boolean confirmed) {
        walletInFlight.remove(transferId);
        if (!active()) {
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
                if (active()) {
                    issueCancel(transferId);
                }
            });
        }
    }

    public void onSettlementResult(UUID transferId, SettlementOutcome outcome) {
        if (!walletInFlight.remove(transferId) || !active() || outcomeQueued.contains(transferId)) {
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
                if (active()) {
                    issueSettlement(transferId);
                }
            });
            case REJECTED -> answerSettlement(transferId, SettlementStatus.REJECTED);
        }
    }

    // ---------------------------------------------------------------- trao phòng có kế hoạch

    /** Nhận trạng thái từ cùng lượt quét với thế hệ chủ. Không tự tính tiền cho ván thủ công. */
    public void observeDrain(long seenEpoch, boolean requested) {
        if (seenEpoch != epoch || !active()) return;
        draining = requested;
        if (!draining || phase != Phase.SERVING) return;
        if (roundRoom != null && !roundRoom.automatic() && ledger.open()) {
            if (queue.isEmpty() && inFlight.isEmpty() && !archive.busy()) advanceRound(null);
            return;
        }
        handOff(true);
    }

    /**
     * Trao phòng ở ranh giới an toàn giữa hai ván: ván đã khoá, mọi vé đã có kết quả, không còn bản ghi chờ.
     * Trả false nếu chưa tới ranh giới. Các bước: HANDOFF_READY → ảnh chụp → trả phòng (owner_node = NULL);
     * node được chọn rào với thế hệ hiện tại để nhận.
     */
    public boolean handOff() {
        return handOff(false);
    }

    private boolean handOff(boolean forClosure) {
        if (phase != Phase.SERVING || archive.busy() || roundRoom != null && !roundRoom.canHandOff(ledger)
                || ledger.hasUnresolved() || !inFlight.isEmpty() || !queue.isEmpty()
                || !uncommittedActions.isEmpty() || !deferred.isEmpty()) {
            return false;
        }
        if (forClosure && (!settlementWaiters.isEmpty() || ledger.hasUnpaidHolds())) return false;
        phase = Phase.HANDING_OFF;
        inFlight = List.of(forClosure ? BetRoomCodec.drained(ids.next()) : BetRoomCodec.handoffReady(ids.next()));
        io.append(roomId, epoch, lastSeq, inFlight.getFirst());
        return true;
    }

    public void onSnapshotSaved(long seq, boolean ok) {
        if (seq == lastSeq) {
            onSnapshotSaved(ok);
        }
    }

    public void onSnapshotSaved(boolean ok) {
        if (phase != Phase.HANDING_OFF || !inFlight.isEmpty()) {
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
        if (inFlight.isEmpty() || (!active() && phase != Phase.HANDING_OFF)) {
            return;
        }
        switch (outcome) {
            case Committed c -> {
                var written = inFlight;
                if (c.seq() != lastSeq + written.size()) throw new IllegalStateException("Sai thứ tự lô");
                inFlight = List.of();
                for (var rec : written) {
                    apply(new JournalEntry(lastSeq + 1, epoch, rec.recordId(), rec.kind(), rec.payload()));
                    lastSeq++;
                }
                written.forEach(this::afterCommit);
                if (phase == Phase.RECONCILING && !recoveryPending()) {
                    phase = Phase.SERVING;
                    drainDeferred();
                    notifyRoundChanged();
                }
                pump();
            }
            case Denied d -> {
                var rejected = inFlight;
                inFlight = List.of();
                for (var refused : rejected) {
                    if (refused.kind() == StateRoom.CHANGED) {
                        stateRoom.abandon(CommandStatus.BUSY);
                    } else if (refused.kind() == BetRoomCodec.SPIN_INTENT) {
                        UUID action = BetRoomCodec.readSpin(refused.payload()).actionId();
                        instantRoom.denied(action, d.rateLimited());
                    } else {
                        UUID action = BetRoomCodec.readIntent(refused.payload()).actionId();
                        uncommittedActions.remove(action);
                        List<Object> targets = waiters.remove(action);
                        BetStatus status = d.rateLimited() ? BetStatus.RATE_LIMITED : BetStatus.UNAVAILABLE;
                        BetReply reply = new BetReply(action, status, null, ledger.round());
                        targets.forEach(target -> io.reply(target, reply));
                    }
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
        while (active() && inFlight.isEmpty() && !queue.isEmpty()) {
            JournalRecord next = queue.pollFirst();
            if (stillValid(next)) {
                int limit = switch (next.kind()) {
                    case BetRoomCodec.BET_INTENT, BetRoomCodec.BET_HELD, BetRoomCodec.BET_REJECTED,
                         BetRoomCodec.BET_EXCLUDED, BetRoomCodec.SETTLEMENT, BetRoomCodec.BET_SETTLED,
                         BetRoomCodec.SPIN_INTENT, BetRoomCodec.SPIN_RESOLVED ->
                            Math.min(64, io.appendLimit());
                    default -> 1;
                };
                if (limit > 1 && !queue.isEmpty() && queue.getFirst().kind() == next.kind()) {
                    List<JournalRecord> batch = new ArrayList<>(limit);
                    batch.add(next);
                    while (batch.size() < limit && !queue.isEmpty() && queue.getFirst().kind() == next.kind()) {
                        var tail = queue.removeFirst();
                        if (stillValid(tail)) batch.add(tail);
                    }
                    inFlight = List.copyOf(batch);
                } else {
                    inFlight = List.of(next);
                }
                if (inFlight.size() > 1) io.appendBatch(roomId, epoch, lastSeq, inFlight);
                else io.append(roomId, epoch, lastSeq, next);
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
            case BetRoomCodec.BETS_LOCKED, BetRoomCodec.ROUND_OPENED -> roundRoom.stillValid(ledger, rec);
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
                roundRoom.complete(rec);
                resolvePending();
                drainDeferred();
                notifyRoundChanged();
            }
            case BetRoomCodec.ROUND_OPENED -> {
                roundRoom.complete(rec);
                checkpoint(!roundRoom.automatic());
                drainDeferred();
                notifyRoundChanged();
            }
            case BetRoomCodec.ROUND_WINDOW -> notifyRoundChanged();
            case BetRoomCodec.ROUND_RESULT -> {
                if (ledger.resultCancelled()) {
                    roundRoom.complete(rec);
                    resolvePending();
                    drainDeferred();
                }
                notifyRoundChanged();
            }
            case BetRoomCodec.SPIN_INTENT -> {
                var intent = BetRoomCodec.readSpin(rec.payload());
                instantRoom.committed(intent.actionId());
                issueSpin(intent.transferId());
            }
            case BetRoomCodec.SPIN_RESOLVED -> {
                UUID transfer = BetRoomCodec.readResolvedSpin(rec.payload()).transferId();
                retryAttempts.remove(transfer);
                outcomeQueued.remove(transfer);
                var spin = ledger.spinByTransfer(transfer);
                instantRoom.resolved(spin);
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
        if (phase != Phase.RECONCILING && roundRoom != null && roundRoom.automatic()) {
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
            if (active()) {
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
        if (roundRoom.expired(ledger)) {
            if (!roundRoom.closing()) {
                advanceRound(null);
            }
            return;
        }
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
        if (phase != Phase.SERVING || deferred.isEmpty()) {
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
        inFlight = List.of();
        uncommittedActions.clear();
        if (stateRoom != null) {
            stateRoom.abandon(CommandStatus.BUSY);
        }
        for (var e : waiters.entrySet()) {
            BetReply r = new BetReply(e.getKey(), BetStatus.UNAVAILABLE, null, ledger.round());
            e.getValue().forEach(w -> io.reply(w, r));
        }
        waiters.clear();
        if (instantRoom != null) {
            instantRoom.abandon(SpinStatus.UNAVAILABLE);
        }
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
        if (instantRoom != null) {
            instantRoom.abandon(SpinStatus.MOVED);
        }
        List.copyOf(settlementWaiters.keySet()).forEach(t -> answerSettlement(t, SettlementStatus.MOVED));
        deferred.forEach(d -> io.reply(d.replyTo(), moved(d.cmd())));
        deferred.clear();
        retryAttempts.clear();
        queue.clear();
        inFlight = List.of();
        io.stopped(roomId, reason);
    }
}
