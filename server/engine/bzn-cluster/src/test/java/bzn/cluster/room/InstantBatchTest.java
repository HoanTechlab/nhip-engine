package bzn.cluster.room;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import bzn.journal.RoomHead;
import java.util.List;
import org.junit.jupiter.api.Test;

class InstantBatchTest {
    private static final InstantRules RULES = new InstantRules() {
        public boolean accepts(long stake) { return stake == 10; }
        public Draw draw(int currency, long stake) { return new Draw(List.of(1), 2, 1, false); }
    };

    private static RoomHarness burst() {
        var sim = new RoomHarness(72);
        sim.limit = 64;
        sim.start(RULES);
        for (int i = 1; i <= 65; i++) {
            sim.host.playSpin(new RoomHost.PlaySpin(sim.ids.next(), i, 1, 10), i);
        }
        assertThat(sim.spins).isEmpty();
        sim.commit();
        assertThat(sim.spins).hasSize(1);
        assertThat(sim.rest).hasSize(63);
        return sim;
    }

    @Test
    void commitBeforePayingAndBeforeReplyingEvenAfterLostAck() {
        var sim = burst();
        sim.persist();
        sim.host.onAppended(new AppendOutcome.Unknown());
        sim.host.onRecovered(new Recovery(new RoomHead(1, "node1", 1, 65), null,
                sim.journal.subList(1, 65), false));
        assertThat(sim.spins).hasSize(65);
        assertThat(sim.spins.stream().map(SpinIntent::transferId)).doesNotHaveDuplicates();
        for (var spin : sim.spins) {
            sim.host.onSpinResult(spin.transferId(), SpinOutcome.of(SpinOutcome.Status.PAID));
            sim.host.onSpinResult(spin.transferId(), SpinOutcome.of(SpinOutcome.Status.PAID));
        }
        assertThat(sim.replies).isEmpty();
        sim.commit();
        assertThat(sim.replies).hasSize(1);
        assertThat(sim.rest).hasSize(63);
        assertThat(sim.pending.kind()).isEqualTo(BetRoomCodec.SPIN_RESOLVED);
        sim.commit();
        assertThat(sim.replies).hasSize(65);
        assertThat(sim.journal).hasSize(130);
        var last = sim.spins.getLast();
        sim.spins.clear();
        sim.start(RULES);
        sim.host.playSpin(new RoomHost.PlaySpin(last.actionId(), last.userId(), 1, 10), "retry");
        assertThat(sim.spins).isEmpty();
        assertThat(sim.replies).containsExactly(new RoomHost.SpinReply(RoomHost.SpinStatus.COMMITTED, last, 0));
    }

    @Test
    void rejectedBatchFreesEverySlotAndNeverCallsWallet() {
        var sim = burst();
        sim.pending = null;
        sim.rest = List.of();
        sim.host.onAppended(new AppendOutcome.Denied(false));
        assertThat(sim.spins).hasSize(1);
        assertThat(sim.replies).hasSize(64).allMatch(reply ->
                ((RoomHost.SpinReply) reply).status() == RoomHost.SpinStatus.UNAVAILABLE);
        sim.host.playSpin(new RoomHost.PlaySpin(sim.ids.next(), 42, 1, 10), "new");
        sim.commit();
        assertThat(sim.spins).hasSize(2);
    }

    @Test
    void partialBatchStopsBeforeWallet() {
        var sim = burst();
        sim.persist();
        sim.host.onAppended(new AppendOutcome.Unknown());
        assertThatThrownBy(() -> sim.host.onRecovered(new Recovery(new RoomHead(1, "node1", 1, 64),
                null, sim.journal.subList(1, 64), false))).isInstanceOf(IllegalStateException.class);
        assertThat(sim.spins).hasSize(1);
    }
}
