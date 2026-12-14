package bzn.cluster.room;

import bzn.cluster.room.BetLedger.Bet;
import bzn.cluster.room.RoomHost.BetStatus;
import bzn.cluster.room.RoomHost.PlaceBet;
import bzn.core.id.Uuid7Generator;
import bzn.core.time.Clock;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.ObjLongConsumer;

/** Luật và chuyển ván của phòng cược thủ công hoặc theo đồng hồ. Mọi ý định quay về chủ phòng. */
final class RoundRoom {
    private final RoundRules rules;
    private final Clock clock;
    private long sampledAt;
    private long sampleNanos;
    private long highWater;
    private final Uuid7Generator ids;
    private JournalRecord transition;
    private String ruleStage = "round.tick";
    private long plannedRound;
    private Map<UUID, Long> plannedPayouts = Map.of();

    RoundRoom(RoundRules rules, Clock clock, Uuid7Generator ids) {
        this.rules = rules;
        this.clock = clock;
        this.ids = ids;
    }

    void synchronize(BetLedger ledger, long observedAt) {
        if (!automatic()) {
            return;
        }
        if (ledger.closesAt() > 0 && ledger.rulesVersion() != rules.version()) {
            throw new IllegalStateException("Phiên bản luật khác cửa cược đã ghi");
        }
        if (ledger.resultVersion() != 0 && ledger.resultVersion() != rules.version()) {
            throw new IllegalStateException("Phiên bản luật khác kết quả đã ghi");
        }
        plannedPayouts = Map.of();
        plannedRound = 0;
        sampledAt = observedAt;
        sampleNanos = clock.nanos();
        highWater = Math.max(highWater, observedAt);
    }

    private long now() {
        long candidate = sampledAt <= 0 ? clock.millis()
                : Math.addExact(sampledAt, Math.max(0L, clock.nanos() - sampleNanos) / 1_000_000L);
        highWater = Math.max(highWater, candidate);
        return highWater;
    }

    RoundDeadline deadline(long room, BetLedger ledger) {
        if (ledger.open() && ledger.closesAt() > 0) {
            return new RoundDeadline(room, ledger.round(), RoundDeadline.Step.CLOSE, ledger.closesAt());
        }
        if (!ledger.open() && ledger.resultRound() == ledger.round()) {
            return new RoundDeadline(room, ledger.round(), RoundDeadline.Step.REOPEN, ledger.reopenAt());
        }
        return null;
    }

    boolean expired(BetLedger ledger) {
        return automatic() && ledger.open() && ledger.closesAt() > 0 && now() >= ledger.closesAt();
    }

    long waitMillis(RoundDeadline deadline) {
        long time = now();
        return deadline == null || deadline.due(time) ? 100 : Math.min(deadline.dueAt() - time, 100L);
    }

    private BetRoomCodec.Window window(long round) {
        ruleStage = "round.bettingMillis";
        long duration = rules.bettingMillis();
        if (duration <= 0 || rules.version() <= 0) {
            throw new IllegalStateException("Cấu hình cửa cược không hợp lệ");
        }
        return new BetRoomCodec.Window(round, Math.addExact(now(), duration), rules.version());
    }

    boolean automatic() {
        return rules != null;
    }

    boolean accepts(PlaceBet cmd) {
        return cmd.amount() > 0 && (automatic() ? rules.accepts(cmd.selection(), cmd.amount()) : cmd.selection() == 0);
    }

    boolean closing() {
        return transition != null && (transition.kind() == BetRoomCodec.BETS_LOCKED
                || transition.kind() == BetRoomCodec.ROUND_RESULT);
    }

    boolean shouldWait(BetLedger ledger, PlaceBet cmd) {
        return closing() || transition != null && cmd.round() == ledger.round() + 1;
    }

    /** Null nếu đúng ván đang nhận cược. Chỉ xét sau khi xử lý lệnh chờ khoá hoặc mở. */
    BetStatus rejection(BetLedger ledger, PlaceBet cmd) {
        if (cmd.round() < ledger.round() || cmd.round() == ledger.round() && !ledger.open()) {
            return BetStatus.CLOSED;
        }
        if (cmd.round() > ledger.round()) {
            return BetStatus.MOVED;
        }
        if (automatic() && !open(ledger)) {
            return missingWindow(ledger) ? BetStatus.UNAVAILABLE : BetStatus.CLOSED;
        }
        return null;
    }

    JournalRecord intent(BetLedger ledger, PlaceBet cmd) {
        var intent = new BetIntent(ids.next(), cmd.actionId(), cmd.round(), cmd.userId(), cmd.currency(),
                cmd.amount(), cmd.selection(), ledger.closesAt());
        return BetRoomCodec.intent(ids.next(), intent);
    }

    JournalRecord advance(BetLedger ledger, boolean settling) {
        if (transition != null) {
            return null;
        }
        if (ledger.open()) {
            transition = BetRoomCodec.locked(ids.next(), ledger.round());
        } else if (!ledger.hasUnresolved() && !settling && (!automatic() || ledger.resultRound() == ledger.round()
                && ledger.currentRoundHeldToSettle().isEmpty())) {
            long next = Math.incrementExact(ledger.round());
            transition = automatic() ? BetRoomCodec.opened(ids.next(), window(next)) : BetRoomCodec.opened(ids.next(), next);
        }
        return transition;
    }

    JournalRecord cancel(BetLedger ledger, long expectedRound) {
        if (!automatic() || transition != null || ledger.round() != expectedRound || missingWindow(ledger)
                || ledger.resultRound() == expectedRound || ledger.hasCurrentSettlement()) {
            return null;
        }
        transition = BetRoomCodec.result(ids.next(), new BetRoomCodec.Result(expectedRound, 0,
                Math.addExact(now(), 1_500), rules.version(), true));
        return transition;
    }

    boolean stillValid(BetLedger ledger, JournalRecord record) {
        long round = BetRoomCodec.readRound(record.payload());
        boolean valid = record.kind() == BetRoomCodec.BETS_LOCKED
                ? ledger.open() && round == ledger.round()
                : !ledger.open() && !ledger.hasUnresolved() && round == ledger.round() + 1;
        if (!valid) {
            complete(record);
        }
        return valid;
    }

    void complete(JournalRecord record) {
        if (transition == null || !transition.recordId().equals(record.recordId())) {
            throw new IllegalStateException("Chuyển ván sai thứ tự");
        }
        if (record.kind() == BetRoomCodec.ROUND_OPENED) {
            plannedPayouts = Map.of();
            plannedRound = 0;
        }
        transition = null;
    }

    private boolean missingWindow(BetLedger ledger) {
        return ledger.closesAt() == 0 || ledger.rulesVersion() != rules.version();
    }

    boolean open(BetLedger ledger) {
        return ledger.open() && !closing() && (!automatic() || ledger.closesAt() > now() && !missingWindow(ledger));
    }

    boolean canHandOff(BetLedger ledger) {
        return transition == null && !ledger.open() && (!automatic() || ledger.resultRound() == ledger.round()
                && ledger.currentRoundHeldToSettle().isEmpty());
    }

    boolean needsSettlement(BetLedger ledger) {
        return automatic() && !ledger.open() && !ledger.currentRoundHeldToSettle().isEmpty();
    }

    List<Integer> outcome(BetLedger ledger) {
        if (!automatic() || ledger.resultRound() == 0 || ledger.resultCancelled()) {
            return List.of();
        }
        return rules.outcome(ledger.resultValue());
    }

    /** Kế hoạch chỉ là bộ nhớ đệm. Sau đổi chủ phải dựng lại được từ ván đã khoá và kết quả. */
    long plannedPayout(BetLedger ledger, UUID transfer) {
        if (ledger.open() || ledger.resultRound() != ledger.round()) {
            throw new IllegalStateException("Chưa chốt kết quả");
        }
        if (plannedRound != ledger.round()) {
            var tickets = ledger.currentHeld();
            List<Long> amounts = ledger.resultCancelled()
                    ? tickets.stream().map(BetIntent::amount).toList()
                    : List.copyOf(rules.payouts(tickets, ledger.resultValue()));
            if (amounts.size() != tickets.size()) {
                throw new IllegalStateException("Luật không trả đủ số vé");
            }
            var plan = new HashMap<UUID, Long>();
            for (int i = 0; i < tickets.size(); i++) {
                UUID id = tickets.get(i).transferId();
                long amount = amounts.get(i);
                var stored = ledger.settlement(id);
                if (amount < 0 || stored.isPresent() && stored.get().payout() != amount) {
                    throw new IllegalStateException("Tiền trả sai hoặc khác số đã chốt cho vé " + id);
                }
                plan.put(id, amount);
            }
            plannedPayouts = Map.copyOf(plan);
            plannedRound = ledger.round();
        }
        return plannedPayouts.get(transfer);
    }

    String stage() {
        return ruleStage;
    }

    void tick(BetLedger ledger, boolean busy, Consumer<JournalRecord> append, Runnable advance,
              ObjLongConsumer<UUID> settle) {
        long now = now();
        ruleStage = "round.tick";
        if (ledger.closesAt() == 0) {
            if (!busy) {
                var window = window(ledger.round());
                append.accept(BetRoomCodec.window(ids.next(), window));
            }
            return;
        }
        if (ledger.rulesVersion() != rules.version()) {
            return; // Một replica chưa có luật đang dùng không được tự rút lại hoặc tính tiền.
        }
        if (ledger.open()) {
            if (now >= ledger.closesAt()) {
                advance.run();
            }
            return;
        }
        if (busy || ledger.hasUnresolved()) {
            return;
        }
        if (ledger.resultRound() != ledger.round()) {
            ruleStage = "round.draw";
            var result = new BetRoomCodec.Result(ledger.round(), rules.draw(), Math.addExact(now, 1_500), rules.version());
            append.accept(BetRoomCodec.result(ids.next(), result));
            return;
        }
        var unsettled = ledger.currentRoundHeldToSettle();
        for (Bet bet : unsettled) {
            ruleStage = "round.payout";
            long payout = plannedPayout(ledger, bet.intent().transferId());
            ruleStage = "round.settle";
            settle.accept(bet.intent().transferId(), payout);
        }
        ruleStage = "round.tick";
        if (unsettled.isEmpty() && now >= ledger.reopenAt()) {
            advance.run();
        }
    }
}
