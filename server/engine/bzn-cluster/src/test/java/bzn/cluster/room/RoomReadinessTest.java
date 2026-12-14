package bzn.cluster.room;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

class RoomReadinessTest {
    @Test
    void projectionsAreSeparatedByAuthenticatedUserWithoutMutatingStoredState() {
        var io = new RoomHarness(744);
        var rules = new StateRules.PlayerView() {
            public byte[] initialState() { return new byte[]{9}; }
            public byte[] view(byte[] state) { return new byte[]{0}; }
            public byte[] forPlayer(byte[] state, long user) { return new byte[]{(byte) user, ++state[0]}; }
            public Transition apply(byte[] state, long user, int command, byte[] data) {
                return new Transition(data, data);
            }
        };
        io.start(rules);
        assertThat(io.host.hasPrivateView()).isTrue();
        assertThat(io.host.publicState()).containsExactly(0);
        assertThat(io.host.playerState(12)).containsExactly(12, 10);
        assertThat(io.host.playerState(29)).containsExactly(29, 10);
        assertThat(io.host.publicState()).containsExactly(0);
    }

    @Test
    void aRecoveredHoldMustBeDurableBeforeANewBet() {
        var io = new RoomHarness(789);
        io.start(null);
        var first = new RoomHost.PlaceBet(io.ids.next(), 1, 21, 1, 10);
        io.host.placeBet(first, "A");
        io.persist();
        io.start(null);
        var hold = io.holds.remove();
        assertThat(io.host.betsOpen()).isFalse();
        assertThat(io.host.phase()).isNotEqualTo(RoomHost.Phase.SERVING);
        io.host.placeBet(new RoomHost.PlaceBet(io.ids.next(), 1, 22, 1, 10), "B");
        assertThat(io.pending).isNull();
        io.host.onHoldResult(hold.transferId(), HoldOutcome.UNKNOWN);
        io.timers.remove().run();
        assertThat(io.holds.remove()).isEqualTo(hold);
        io.host.onHoldResult(hold.transferId(), HoldOutcome.HELD);
        assertThat(io.host.betsOpen()).isFalse();
        assertThat(io.pending.kind()).isEqualTo(BetRoomCodec.BET_HELD);
        io.commit();
        assertThat(io.host.betsOpen()).isTrue();
        assertThat(io.host.phase()).isEqualTo(RoomHost.Phase.SERVING);
        assertThat(io.pending.kind()).isEqualTo(BetRoomCodec.BET_INTENT);
        assertThat(io.holds).isEmpty();
        io.commit();
        assertThat(io.holds.remove().userId()).isEqualTo(22);
    }

    @Test
    void compensationStaysPrivateUntilItsOwnOutcomeCommits() {
        var io = new RoomHarness(376);
        io.start(null);
        io.host.placeBet(new RoomHost.PlaceBet(io.ids.next(), 1, 21, 1, 10), "A");
        io.commit();
        var bet = io.holds.remove();
        io.host.onHoldResult(bet.transferId(), HoldOutcome.HELD);
        io.commit();
        io.host.advanceRound(null);
        io.commit();
        io.host.settleBet(bet.transferId(), 20, "game");
        io.persist();
        io.start(null);
        assertThat(io.host.phase()).isNotEqualTo(RoomHost.Phase.SERVING);
        assertThat(io.settlements.remove()).isEqualTo(new SettlementDecision(bet, 20, false));
        io.host.onSettlementResult(bet.transferId(), SettlementOutcome.EXPIRED);
        io.commit();
        assertThat(io.host.phase()).isNotEqualTo(RoomHost.Phase.SERVING);
        assertThat(io.settlements.remove()).isEqualTo(new SettlementDecision(bet, 20, true));
        io.host.onSettlementResult(bet.transferId(), SettlementOutcome.FINISHED);
        assertThat(io.host.phase()).isNotEqualTo(RoomHost.Phase.SERVING);
        io.commit();
        assertThat(io.host.phase()).isEqualTo(RoomHost.Phase.SERVING);
    }

    @Test
    void recoveredResultIsNotPublishedUntilItsHeldTicketIsSettled() {
        var io = new RoomHarness(345);
        var rules = new RoundRules() {
            int draws;
            public int version() { return 1; }
            public long bettingMillis() { return 1_000; }
            public boolean accepts(int selection, long amount) { return true; }
            public int draw() { draws++; return 7; }
            public long payout(BetIntent bet, int result) { return result == 7 ? bet.amount() * 2 : 0; }
        };
        io.start(rules);
        io.timers.remove().run();
        io.commit();
        io.host.placeBet(new RoomHost.PlaceBet(io.ids.next(), 1, 21, 1, 10), "A");
        io.commit();
        var bet = io.holds.remove();
        io.host.onHoldResult(bet.transferId(), HoldOutcome.HELD);
        io.commit();
        io.host.advanceRound(null);
        io.commit();
        io.timers.remove().run();
        assertThat(io.pending.kind()).isEqualTo(BetRoomCodec.ROUND_RESULT);
        io.persist();
        io.announcements.clear();
        io.start(rules);
        assertThat(io.host.phase()).isEqualTo(RoomHost.Phase.RECONCILING);
        io.timers.remove().run();
        assertThat(io.pending.kind()).isEqualTo(BetRoomCodec.SETTLEMENT);
        io.commit();
        assertThat(io.settlements.remove()).isEqualTo(new SettlementDecision(bet, 20, false));
        assertThat(io.announcements).isEmpty();
        io.host.onSettlementResult(bet.transferId(), SettlementOutcome.FINISHED);
        io.commit();
        assertThat(io.announcements).containsExactly(RoomHost.Phase.SERVING);
        assertThat(io.host.roundOutcome()).containsExactly(7);
        assertThat(rules.draws).isOne();
    }

    @Test
    void instantRecoveryCannotDrawAgainWhilePreviousPaymentIsUnknown() {
        var io = new RoomHarness(624);
        var rules = new InstantRules() {
            int draws;
            public boolean accepts(long amount) { return true; }
            public Draw draw(int currency, long amount) {
                return new Draw(List.of(++draws), 10, 0, false);
            }
        };
        io.start(rules);
        var first = new RoomHost.PlaySpin(io.ids.next(), 42, 1, 10);
        io.host.playSpin(first, "A");
        io.persist();
        io.start(rules);
        var spin = io.spins.remove();
        assertThat(io.host.phase()).isNotEqualTo(RoomHost.Phase.SERVING);
        io.host.playSpin(new RoomHost.PlaySpin(io.ids.next(), 42, 1, 10), "B");
        assertThat(io.pending).isNull();
        assertThat(rules.draws).isOne();
        io.host.onSpinResult(spin.transferId(), SpinOutcome.of(SpinOutcome.Status.PAID));
        assertThat(io.host.phase()).isNotEqualTo(RoomHost.Phase.SERVING);
        io.commit();
        assertThat(io.host.phase()).isEqualTo(RoomHost.Phase.SERVING);
        io.replies.clear();
        io.host.playSpin(first, "A");
        assertThat(((RoomHost.SpinReply) io.replies.remove()).intent()).isEqualTo(spin);
        assertThat(rules.draws).isOne();
    }
}
