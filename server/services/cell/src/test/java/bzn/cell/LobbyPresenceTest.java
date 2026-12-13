package bzn.cell;

import static org.assertj.core.api.Assertions.assertThat;

import bzn.protocol.internal.lobby.v1alpha1.GatewayPresence;
import bzn.protocol.internal.lobby.v1alpha1.OnlineSession;
import org.junit.jupiter.api.Test;

class LobbyPresenceTest {
    private static GatewayPresence snapshot(String id, int generation, int part, boolean last, long user) {
        return GatewayPresence.newBuilder().setInstance(id).setGeneration(generation).setPart(part).setLast(last)
                .addSessions(OnlineSession.newBuilder().setUserId(user).addRooms(51)).build();
    }

    @Test
    void deduplicatesAcrossGatewaysAndExpiresIncompleteUpdates() {
        var p = new LobbyPresence();
        p.accept(snapshot("a", 1, 0, true, 8), 0);
        p.accept(snapshot("b", 1, 0, false, 8), 0);
        p.accept(snapshot("b", 1, 1, true, 9), 0);
        assertThat(p.counts(0).online()).isEqualTo(2);
        assertThat(p.counts(0).rooms()).containsEntry(51L, 2);
        p.accept(snapshot("b", 2, 0, false, 11), 1_000_000_000L);
        p.accept(snapshot("b", 2, 2, true, 12), 1_000_000_000L);
        p.accept(snapshot("b", 1, 0, true, 13), 1_000_000_000L);
        assertThat(p.counts(2_000_000_000L).online()).isEqualTo(2);
        p.accept(snapshot("a", 2, 0, true, 8), 4_000_000_000L);
        assertThat(p.counts(6_000_000_000L).online()).isEqualTo(1);
        assertThat(p.counts(10_000_000_000L).rooms()).isEmpty();
    }
}
