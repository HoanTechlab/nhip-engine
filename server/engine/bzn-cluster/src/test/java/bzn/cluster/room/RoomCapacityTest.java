package bzn.cluster.room;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class RoomCapacityTest {
    @Test
    void fullRoomStillLocksCancelsAndDrains() {
        var io = new RoomHarness(1);
        io.start(null);
        var first = new RoomHost.PlaceBet(io.ids.next(), 1, 77, 1, 100);
        for (int i = 0; i <= RoomHost.MAX_WAITERS; i++) {
            io.host.placeBet(first, i);
        }
        for (int i = 1; i <= RoomHost.MAX_PENDING; i++) {
            io.host.placeBet(new RoomHost.PlaceBet(io.ids.next(), 1, 77, 1, 100), i);
        }
        assertThat(io.replies).hasSize(2).allMatch(r -> ((RoomHost.BetReply) r).status()
                == RoomHost.BetStatus.RATE_LIMITED);
        io.replies.clear();
        io.host.advanceRound(null);
        while (io.pending != null) {
            io.commit();
        }
        assertThat(io.holds).hasSize(RoomHost.MAX_PENDING);
        for (var bet : io.holds) {
            io.host.onHoldResult(bet.transferId(), HoldOutcome.UNKNOWN);
        }
        assertThat(io.cancels).hasSize(RoomHost.MAX_PENDING);
        for (var cancel : io.cancels) {
            io.host.onCancelResult(cancel.transferId(), true);
            io.commit();
        }
        assertThat(io.host.ledger().hasUnresolved()).isFalse();
        assertThat(io.replies).hasSize(RoomHost.MAX_PENDING + RoomHost.MAX_WAITERS - 1)
                .allMatch(r -> ((RoomHost.BetReply) r).status() == RoomHost.BetStatus.EXCLUDED);
        io.host.advanceRound(null);
        io.commit();
        assertThat(io.host.betsOpen()).isTrue();
    }
}
