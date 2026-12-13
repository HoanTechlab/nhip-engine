package bzn.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import bzn.core.time.Clock;
import bzn.gateway.session.RateLimiter;
import bzn.gateway.session.Session;
import java.util.ArrayList;
import org.junit.jupiter.api.Test;

class RoomMembershipTest {
    @Test
    void pendingJoinDoesNotGrantAccessAndLateRepliesCannotReopenRoom() {
        var s = new Session("test", 12, "token", null, Long.MAX_VALUE, 8, new RateLimiter(8, 1, 0), Clock.system());
        var events = new ArrayList<String>();
        Runnable join = () -> events.add("join");
        Runnable leave = () -> events.add("leave");
        var first = new Object();
        var second = new Object();
        assertThat(s.beginJoin(8, first, 1)).isTrue();
        assertThat(s.beginJoin(9, second, 1)).isFalse();
        assertThat(s.rooms()).isEmpty();
        s.leave(8, leave);
        assertThat(s.beginJoin(8, second, 1)).isTrue();
        s.finishJoin(8, first, true, join);
        s.finishJoin(8, second, false, join);
        assertThat(s.rooms()).isEmpty();
        assertThat(events).isEmpty();
        assertThat(s.beginJoin(8, first, 1)).isTrue();
        s.finishJoin(8, first, true, join);
        assertThat(s.rooms()).containsExactly(8L);
        assertThat(s.beginJoin(8, second, 1)).isTrue();
        s.finishJoin(8, second, true, join);
        s.leave(8, leave);
        assertThat(s.beginJoin(9, second, 1)).isTrue();
        s.close();
        s.finishJoin(9, second, true, join);
        assertThat(events).containsExactly("join", "leave");
        assertThat(s.rooms()).isEmpty();
    }
}
