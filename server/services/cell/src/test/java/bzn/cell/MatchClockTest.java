package bzn.cell;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import bzn.cluster.room.StateRules;
import bzn.protocol.client.v1alpha1.StateCommand;
import bzn.protocol.common.v1alpha1.ErrorCode;
import java.util.SplittableRandom;
import org.junit.jupiter.api.Test;

class MatchClockTest {
    @Test void bounds() {
        assertThatThrownBy(() -> new StateRules.Turn(0, 1, 100)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new StateRules.Turn(1, -1, 100)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new StateRules.Turn(1, 1, 99)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new StateRules.Turn(1, 0, 86_400_001)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test void commandNeedsTheRightTurnPlayerAndVersionBeforeDeadline() throws Exception {
        var cmd = StateCommand.newBuilder().setTurn(3).setExpectedVersion(8).build();
        var stale = ErrorCode.ERROR_CODE_STALE_STATE;
        assertThat(MatchClock.check(null, 4, 2, 25, cmd, 8, 3, 25, 8, false, false)).isNull();
        assertThat(MatchClock.check(null, 4, 2, 26, cmd, 8, 3, 25, 8, false, false))
                .isEqualTo(ErrorCode.ERROR_CODE_PERMISSION_DENIED);
        assertThat(MatchClock.check(null, 4, 2, 25, cmd, 8, 3, 25, 8, true, false)).isEqualTo(stale);
        assertThat(MatchClock.check(null, 4, 2, 25, cmd, 9, 3, 25, 8, false, false)).isEqualTo(stale);
        assertThat(MatchClock.check(null, 4, 2, 25, cmd, 9, 3, 0, 9, false, false)).isEqualTo(stale);
        assertThat(MatchClock.check(null, 4, 2, 25, cmd, 7, 3, 0, 7, false, false)).isEqualTo(stale);
        assertThat(MatchClock.check(null, 4, 2, 25, cmd, 8, 4, 0, 8, false, false)).isEqualTo(stale);
    }

    @Test void exactClockAndBoundedCatchUp() {
        for (int hz : new int[]{20, 30, 60}) {
            long due = MatchClock.offset(1, hz);
            for (int tick = 0; tick < 3600 * hz; tick++) {
                var slice = MatchClock.slice(due, due, tick, hz);
                if (slice.steps() != 1) throw new AssertionError("Sai bước " + tick);
                due = slice.nextDue();
            }
            assertThat(due).isEqualTo(3600000 + MatchClock.offset(1, hz));
            for (int seed = 0; seed < 10000; seed++) {
                var random = new SplittableRandom(seed);
                long tick = random.nextLong(1_000_000_000L);
                long now = due + random.nextInt(5000);
                var slice = MatchClock.slice(now, due, tick, hz);
                assertThat(slice.steps()).isBetween(1, 4);
                assertThat(slice.nextDue() - now).isBetween(1L, MatchClock.offset(1, hz));
                assertThat((tick + slice.steps()) * 4 / hz - tick * 4 / hz).isBetween(0L, 1L);
            }
        }
    }
}
