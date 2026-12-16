package bzn.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import bzn.core.time.Clock;
import bzn.gateway.session.RateLimiter;
import bzn.gateway.session.Session;
import java.util.ArrayList;
import org.junit.jupiter.api.Test;

class RoomMembershipTest {
    @Test
    void liveFramesAreTransientAndScopedToCurrentMembership() {
        var s = new Session("test", 12, "token", null, Long.MAX_VALUE, 2, new RateLimiter(8, 1, 0), Clock.system());
        var received = new ArrayList<Integer>();
        var out = new bzn.gateway.session.Outbound() {
            @Override public void send(byte[] frame) { received.add(frame.length); }
            @Override public void closeWith(int status, String reason) {}
            @Override public void close() {}
        };
        s.attach(out, new byte[1]);
        var request = new Object();
        assertThat(s.beginJoin(8, request, 1)).isTrue();
        s.finishJoin(8, request, true, "now", () -> {});
        s.live(8, new byte[2], java.util.Map.of("prior", -1L));
        s.live(9, new byte[3], java.util.Map.of("now", -1L));
        s.tokenIssued(105);
        s.live(8, new byte[7], java.util.Map.of("now", 105L));
        s.live(8, new byte[4], java.util.Map.of("now", 104L));
        s.detach(out);
        s.live(8, new byte[5], java.util.Map.of("now", -1L));
        assertThat(s.resume(out, "token", 0, seq -> new byte[6])).isTrue();
        assertThat(s.lastSeq()).isZero();
        assertThat(received).containsExactly(1, 4, 6);
    }

    @Test
    void aPriorMembershipCannotReadNewChatOrRemoveARejoinedMember() {
        var s = new Session("test", 12, "token", null, Long.MAX_VALUE, 8, new RateLimiter(8, 1, 0), Clock.system());
        var events = new ArrayList<String>();
        Runnable join = () -> events.add("join");
        Runnable leave = () -> events.add("leave");
        var request = new Object();
        assertThat(s.beginJoin(8, request, 1)).isTrue();
        s.finishJoin(8, request, true, "prior", join);
        s.emitRoom(8, new byte[0], java.util.Set.of("current"));
        assertThat(s.lastSeq()).isZero();
        s.leave(8, leave);
        assertThat(s.beginJoin(8, request, 1)).isTrue();
        s.finishJoin(8, request, true, "current", join);
        s.removed(8, "prior", leave, new byte[0]);
        s.emitRoom(8, new byte[0], java.util.Set.of("prior"));
        assertThat(s.lastSeq()).isZero();
        assertThat(s.membership(8)).isEqualTo("current");
        s.emitRoom(8, new byte[0], java.util.Set.of("current"));
        assertThat(s.lastSeq()).isOne();
        s.removed(8, "current", leave, new byte[0]);
        s.removed(8, "current", leave, new byte[0]);
        assertThat(s.lastSeq()).isEqualTo(2);
        assertThat(s.rooms()).isEmpty();
        assertThat(events).containsExactly("join", "leave", "join", "leave");
    }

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
