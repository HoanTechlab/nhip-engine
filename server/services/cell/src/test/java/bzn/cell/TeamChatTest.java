package bzn.cell;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class TeamChatTest {
    private static final List<Long> PLAYERS = List.of(10L, 7L, 4L);

    @Test
    void gameMayGroupPlayersIndependentlyOfSeatOrder() {
        assertThat(TeamChat.validate(PLAYERS, Map.of(4L, 1, 7L, 2, 10L, 2), 2))
                .containsExactly(2, 2, 1);
    }

    @Test
    void badRosterCannotFallBackToSeatOrderAndRevealAnotherTeam() {
        for (var bad : List.of(Map.of(10L, 1, 7L, 2),
                Map.of(10L, 1, 7L, 1, 4L, 1),
                Map.of(10L, 1, 7L, 2, 4L, 3),
                Map.of(10L, 1, 7L, 2, 5L, 2),
                Map.of(10L, 1, 7L, 2, 4L, 1, 8L, 1))) {
            assertThatThrownBy(() -> TeamChat.validate(PLAYERS, bad, 2))
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }
}
