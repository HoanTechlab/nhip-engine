package bzn.cluster.room;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class MatchingTest {
    private static final class Rules implements RoundRules {
        int draws;
        List<OpposingBets.Fill> fills;
        boolean malformed;
        @Override public int version() { return 4; }
        @Override public long bettingMillis() { return 1000; }
        @Override public boolean accepts(int selection, long amount) { return selection >= 0 && selection <= 3; }
        @Override public int draw() { draws++; return 0; }
        @Override public long payout(BetIntent bet, int result) { throw new AssertionError("Cần đủ vé"); }
        @Override public List<Long> payouts(List<BetIntent> bets, int result) {
            if (malformed) return List.of(120L, 55L, 0L, 50L, -1L);
            fills = OpposingBets.match(bets);
            return fills.stream().map(f -> f.evenOddsPayout(result)).toList();
        }
    }

    private static List<BetIntent> play(RoomHarness io, Rules rules) {
        io.start(rules);
        io.timers.remove().run();
        io.commit();
        List<BetIntent> bets = new ArrayList<>();
        for (int[] b : new int[][] {{60, 0, 1}, {40, 0, 1}, {75, 1, 1}, {50, 1, 2}, {25, 3, 1}}) {
            io.host.placeBet(new RoomHost.PlaceBet(io.ids.next(), 1, 10 + bets.size(), b[2], b[0], b[1]), "P");
            io.commit();
            bets.add(io.holds.remove());
        }
        for (var bet : bets.reversed()) {
            io.host.onHoldResult(bet.transferId(), HoldOutcome.HELD);
            io.commit();
        }
        return bets;
    }

    @Test
    void matchesInJournalOrderByPairAndCurrencyEvenAfterAPartialSettlement() {
        var rules = new Rules();
        var io = new RoomHarness(102);
        var bets = play(io, rules);
        io.host.advanceRound(null);
        io.commit();
        io.timers.remove().run();
        io.commit();
        io.timers.remove().run();
        assertThat(rules.fills).extracting(OpposingBets.Fill::matched).containsExactly(60L, 15L, 75L, 0L, 0L);
        assertThat(rules.fills).extracting(OpposingBets.Fill::refund).containsExactly(0L, 25L, 0L, 50L, 25L);
        io.commit();
        var first = io.settlements.remove();
        assertThat(first).isEqualTo(new SettlementDecision(bets.getFirst(), 120, false));
        // Ghi dở lô. Chủ mới phải tính trên cả các vé đã quyết định chốt.
        io.start(rules);
        assertThat(io.host.requestRoundCancellation(1)).isFalse();
        assertThat(io.settlements.remove()).isEqualTo(first);
        io.host.onSettlementResult(first.bet().transferId(), SettlementOutcome.FINISHED);
        io.commit();
        io.timers.remove().run();
        while (io.pending != null) io.commit();
        assertThat(io.settlements).extracting(SettlementDecision::payout).containsExactly(55L, 0L, 50L, 25L);
        assertThat(io.host.requestRoundCancellation(1)).isFalse();
        assertThat(rules.draws).isOne();
    }

    @Test
    void invalidFinalAmountStopsTheWholePlanBeforeFirstSettlement() {
        var rules = new Rules();
        var io = new RoomHarness(558);
        play(io, rules);
        rules.malformed = true;
        io.host.advanceRound(null);
        io.commit();
        io.timers.remove().run();
        io.commit();
        io.timers.remove().run();
        assertThat(io.host.phase()).isEqualTo(RoomHost.Phase.FAULTED);
        assertThat(io.settlements).isEmpty();
        assertThat(io.journal.stream().noneMatch(e -> e.kind() == BetRoomCodec.SETTLEMENT)).isTrue();
    }

    @Test
    void cancellingDuringHoldReleasesItEvenWhenResultArrivesBeforeCommit() {
        var io = new RoomHarness(721);
        io.start(new Rules());
        io.timers.remove().run();
        io.commit();
        io.host.placeBet(new RoomHost.PlaceBet(io.ids.next(), 1, 10, 1, 60, 0), "A");
        io.commit();
        var hold = io.holds.remove();
        assertThat(io.host.requestRoundCancellation(1)).isTrue();
        io.host.onHoldResult(hold.transferId(), HoldOutcome.HELD);
        io.commit();
        assertThat(io.cancels.remove().transferId()).isEqualTo(hold.transferId());
        io.host.onCancelResult(hold.transferId(), true);
        io.commit();
        assertThat(io.host.ledger().hasUnresolved()).isFalse();
        assertThat(io.settlements).isEmpty();
    }

    @Test
    void voidBeforeDrawIsDurableRefundsTheWholeStakeAndNeverDraws() {
        var rules = new Rules();
        var io = new RoomHarness(193);
        var bets = play(io, rules);
        assertThat(io.host.requestRoundCancellation(2)).isFalse();
        assertThat(io.host.requestRoundCancellation(1)).isTrue();
        assertThat(io.host.betsOpen()).isFalse();
        assertThat(io.host.requestRoundCancellation(1)).isFalse();
        io.persist();
        io.start(rules);
        assertThat(io.host.ledger().resultCancelled()).isTrue();
        assertThat(BetLedger.decode(io.host.ledger().encode()).resultCancelled()).isTrue();
        io.timers.remove().run();
        while (io.pending != null) io.commit();
        assertThat(io.settlements).extracting(SettlementDecision::payout)
                .containsExactlyElementsOf(bets.stream().map(BetIntent::amount).toList());
        assertThat(rules.draws).isZero();
        assertThat(rules.fills).isNull();
    }
}
