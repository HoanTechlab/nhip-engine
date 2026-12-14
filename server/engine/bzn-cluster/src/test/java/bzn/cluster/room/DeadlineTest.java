package bzn.cluster.room;

import static org.assertj.core.api.Assertions.assertThat;

import bzn.journal.JournalEntry;
import java.util.List;
import org.junit.jupiter.api.Test;

class DeadlineTest {
    private static final class Rules implements RoundRules {
        int draws;
        public long bettingMillis() { return 500; }
        public int version() { return 7; }
        public boolean accepts(int selection, long amount) { return true; }
        public int draw() { return ++draws; }
        public long payout(BetIntent bet, int result) { return bet.amount(); }
    }

    @Test
    void holdArrivingAtDeadlineBeforeTimerCannotWin() {
        var io = new RoomHarness(77);
        io.start(new Rules());
        io.timers.remove().run();
        io.commit();
        io.host.placeBet(new RoomHost.PlaceBet(io.ids.next(), 1, 4, 1, 100), "P");
        io.commit();
        var t = io.holds.remove().transferId();
        io.now += 500;
        io.host.onHoldResult(t, HoldOutcome.HELD);
        assertThat(io.pending.kind()).isEqualTo(BetRoomCodec.BETS_LOCKED);
        io.commit();
        assertThat(io.cancels.remove().transferId()).isEqualTo(t);
        io.host.onCancelResult(t, true);
        io.commit();
        assertThat(io.host.ledger().byTransfer(t).orElseThrow().status()).isEqualTo(BetLedger.Status.EXCLUDED);
        assertThat(io.settlements).isEmpty();
    }

    @Test
    void duplicateCallbackAndCrashAfterDrawCannotExtendNextRound() {
        var io = new RoomHarness(190);
        var rules = new Rules();
        io.start(rules);
        var callback = io.timers.remove();
        callback.run();
        io.commit();
        callback.run();
        assertThat(io.timers).hasSize(1);
        io.now += 500;
        io.timers.remove().run();
        io.commit();
        io.timers.remove().run();
        assertThat(io.pending.kind()).isEqualTo(BetRoomCodec.ROUND_RESULT);
        io.persist();
        io.now += 1_700;
        io.start(rules);
        io.timers.remove().run();
        assertThat(io.pending.kind()).isEqualTo(BetRoomCodec.ROUND_OPENED);
        io.persist();
        long originalClose = io.now + 500;
        io.now += 150;
        io.start(rules);
        assertThat(io.host.ledger().closesAt()).isEqualTo(originalClose);
        assertThat(io.host.ledger().rulesVersion()).isEqualTo(7);
        assertThat(rules.draws).isOne();
    }

    @Test
    void databaseTimeTakesPrecedenceAndARewoundClockNeverReopensBets() {
        var io = new RoomHarness(780);
        var round = new RoundRoom(new Rules(), io.clock, io.ids);
        var ledger = new BetLedger();
        long database = io.now + 30_000;
        var record = BetRoomCodec.window(io.ids.next(), new BetRoomCodec.Window(1, database + 1_000, 7));
        ledger.apply(new JournalEntry(1, 1, record.recordId(), record.kind(), record.payload()));
        round.synchronize(ledger, database);
        assertThat(round.open(ledger)).isTrue();
        io.now += 1_000;
        assertThat(round.open(ledger)).isFalse();
        io.now -= 60_000;
        assertThat(round.open(ledger)).isFalse();
        var next = new RoundRoom(new Rules(), io.clock, io.ids);
        next.synchronize(ledger, database + 1_200);
        assertThat(next.expired(ledger)).isTrue();
        assertThat(next.deadline(9, ledger)).isEqualTo(round.deadline(9, ledger));
    }

    @Test
    void recoveredExpiredIntentIsCancelledWithoutSendingHoldAgain() {
        var io = new RoomHarness(444);
        var rules = new Rules();
        io.start(rules);
        io.timers.remove().run();
        io.commit();
        io.host.placeBet(new RoomHost.PlaceBet(io.ids.next(), 1, 4, 1, 100), "P");
        var transfer = BetRoomCodec.readIntent(io.pending.payload()).transferId();
        io.persist();
        io.now += 501;
        io.start(rules);
        assertThat(io.holds).isEmpty();
        assertThat(io.pending.kind()).isEqualTo(BetRoomCodec.BETS_LOCKED);
        io.commit();
        assertThat(io.cancels.remove().transferId()).isEqualTo(transfer);
    }

    @Test
    void upgradeRefusesAnOpenTicketAndRequiresCompletedSettlement() {
        var io = new RoomHarness(881);
        var rules = new Rules();
        io.start(rules);
        io.timers.remove().run();
        io.commit();
        io.host.placeBet(new RoomHost.PlaceBet(io.ids.next(), 1, 5, 1, 100), "P");
        io.commit();
        var transfer = io.holds.remove().transferId();
        var ledger = io.host.ledger();
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> ledger.checkUpgrade(7, true))
                .isInstanceOf(IllegalStateException.class);
        io.host.onHoldResult(transfer, HoldOutcome.HELD);
        io.commit();
        io.host.advanceRound(null);
        io.commit();
        io.timers.remove().run();
        io.commit();
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> ledger.checkUpgrade(7, true))
                .isInstanceOf(IllegalStateException.class);
        io.host.settleBet(transfer, 100, "T");
        io.commit();
        io.host.onSettlementResult(transfer, SettlementOutcome.FINISHED);
        io.commit();
        ledger.upgrade(7, true);
        assertThat(ledger.round()).isEqualTo(2);
        assertThat(ledger.closesAt()).isZero();
        assertThat(ledger.resultRound()).isZero();
        assertThat(ledger.settlement(transfer)).isPresent();
    }

    @Test
    void nonDefaultSpinVersionSurvivesIntentSnapshotAndArchive() {
        var io = new RoomHarness(330);
        var rules = new InstantRules() {
            public int version() { return 12; }
            public boolean accepts(long amount) { return true; }
            public Draw draw(int currency, long amount) { return new Draw(List.of(1, 2, 3), 7, 1, false); }
        };
        io.start(rules);
        var cmd = new RoomHost.PlaySpin(io.ids.next(), 88, 1, 33);
        io.host.playSpin(cmd, "P");
        assertThat(BetRoomCodec.readSpin(io.pending.payload()).rulesVersion()).isEqualTo(12);
        io.commit();
        var original = io.spins.remove();
        io.host.onSpinResult(original.transferId(), SpinOutcome.of(SpinOutcome.Status.PAID));
        io.commit();
        var image = io.host.ledger().encode();
        var recovered = BetLedger.decode(image).spinByAction(cmd.actionId());
        assertThat(recovered.intent()).isEqualTo(original);
        assertThat(ReceiptCodec.replaySpin(ReceiptCodec.spin(recovered), cmd).intent()).isEqualTo(original);
    }
}
