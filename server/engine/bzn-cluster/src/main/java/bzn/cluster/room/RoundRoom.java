package bzn.cluster.room;

import bzn.cluster.room.BetLedger.Bet;
import bzn.cluster.room.RoomHost.BetStatus;
import bzn.cluster.room.RoomHost.PlaceBet;
import bzn.core.id.Uuid7Generator;
import bzn.core.time.Clock;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.ObjLongConsumer;

/** Luật và chuyển ván của phòng cược thủ công hoặc theo đồng hồ. Mọi ý định quay về chủ phòng. */
final class RoundRoom {
    private final RoundRules rules;
    private final Clock clock;
    private final Uuid7Generator ids;
    private JournalRecord transition;
    private String ruleStage = "round.tick";

    RoundRoom(RoundRules rules, Clock clock, Uuid7Generator ids) {
        this.rules = rules;
        this.clock = clock;
        this.ids = ids;
    }

    boolean automatic() {
        return rules != null;
    }

    boolean accepts(PlaceBet cmd) {
        return cmd.amount() > 0 && (automatic() ? rules.accepts(cmd.selection(), cmd.amount()) : cmd.selection() == 0);
    }

    boolean closing() {
        return transition != null && transition.kind() == BetRoomCodec.BETS_LOCKED;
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
        } else if (!ledger.hasUnresolved() && !settling) {
            transition = BetRoomCodec.opened(ids.next(), ledger.round() + 1);
        }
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
        transition = null;
    }

    private boolean missingWindow(BetLedger ledger) {
        return ledger.closesAt() == 0 || ledger.rulesVersion() != rules.version();
    }

    boolean open(BetLedger ledger) {
        return ledger.open() && !closing() && (!automatic() || ledger.closesAt() > clock.millis() && !missingWindow(ledger));
    }

    boolean canHandOff(BetLedger ledger) {
        return transition == null && !ledger.open() && (!automatic() || ledger.resultRound() == ledger.round()
                && ledger.currentRoundHeldToSettle().isEmpty());
    }

    boolean needsSettlement(BetLedger ledger) {
        return automatic() && !ledger.open() && !ledger.currentRoundHeldToSettle().isEmpty();
    }

    List<Integer> outcome(BetLedger ledger) {
        if (!automatic() || ledger.resultRound() == 0) {
            return List.of();
        }
        return rules.outcome(ledger.resultValue());
    }

    String stage() {
        return ruleStage;
    }

    void tick(BetLedger ledger, boolean busy, Consumer<JournalRecord> append, Runnable advance,
              ObjLongConsumer<UUID> settle) {
        long now = clock.millis();
        ruleStage = "round.tick";
        if (ledger.closesAt() == 0) {
            if (!busy) {
                ruleStage = "round.bettingMillis";
                var window = new BetRoomCodec.Window(ledger.round(), now + rules.bettingMillis(),
                        rules.version());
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
            var result = new BetRoomCodec.Result(ledger.round(), rules.draw(), now + 1_500);
            append.accept(BetRoomCodec.result(ids.next(), result));
            return;
        }
        var unsettled = ledger.currentRoundHeldToSettle();
        for (Bet bet : unsettled) {
            ruleStage = "round.payout";
            long payout = rules.payout(bet.intent(), ledger.resultValue());
            if (payout < 0) {
                // Chốt tự động không có người nhận INVALID: bỏ qua sẽ khiến vé chờ vô hạn.
                throw new IllegalStateException("Luật trả tiền thưởng âm cho vé " + bet.intent().transferId());
            }
            ruleStage = "round.settle";
            settle.accept(bet.intent().transferId(), payout);
        }
        ruleStage = "round.tick";
        if (unsettled.isEmpty() && now >= ledger.reopenAt()) {
            advance.run();
        }
    }
}
