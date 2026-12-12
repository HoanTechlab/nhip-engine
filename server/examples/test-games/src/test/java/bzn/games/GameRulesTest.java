package bzn.games;

import static org.assertj.core.api.Assertions.assertThat;

import bzn.cluster.room.BetIntent;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class GameRulesTest {

    @Test
    void bauCuaReplaysTheThreeFacesAndCalculatesOnlyIntegerPayouts() {
        int[] faces = {0, 1, 0};
        var cursor = new AtomicInteger();
        var game = new BauCua(10_000, bound -> {
            assertThat(bound).isEqualTo(6);
            return faces[cursor.getAndIncrement()];
        });
        int result = game.draw();
        assertThat(BauCua.dice(result)).containsExactly(1, 2, 1);
        assertThat(game.payout(bet(1), result)).isEqualTo(2_960);
        assertThat(game.payout(bet(2), result)).isEqualTo(1_980);
        assertThat(game.payout(bet(3), result)).isZero();
        assertThat(game.accepts(0, 1_000)).isFalse();
    }

    @Test
    void miniPokerDrawsFiveDistinctCardsAndRecognizesPayoutAndJackpot() {
        int[] firstTickets = {0, 750_000, 900_000, 993_500, 998_000, 999_000, 999_620, 999_860, 999_985, 999_993};
        long[] vinPayouts = {0, 250, 500, 800, 1_300, 2_000, 5_000, 15_000, 100_000, 0};
        var hands = MiniPoker.Hand.values();
        for (int i = 0; i < hands.length; i++) {
            int ticket = firstTickets[i];
            var game = new MiniPoker(bound -> bound == 1_000_000 ? ticket : bound - 1);
            var drawn = game.draw(1, 100);
            assertThat(drawn.values()).hasSize(5).doesNotHaveDuplicates();
            assertThat(MiniPoker.classify(drawn.values())).isEqualTo(hands[i]);
            assertThat(drawn.payout()).isEqualTo(vinPayouts[i]);
            assertThat(drawn.jackpot()).isEqualTo(hands[i] == MiniPoker.Hand.ROYAL);
            assertThat(drawn.contribution()).isOne();
        }
        assertThat(MiniPoker.classify(List.of(0, 13, 26, 39, 12))).isEqualTo(MiniPoker.Hand.QUADS);
    }

    private static BetIntent bet(int selection) {
        return new BetIntent(UUID.randomUUID(), UUID.randomUUID(), 1, 10, 1, 1_000, selection, 10_000);
    }
}
