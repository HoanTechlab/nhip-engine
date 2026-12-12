package bzn.games;

import static org.assertj.core.api.Assertions.assertThat;

import bzn.cluster.room.BetIntent;
import java.util.SplittableRandom;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

@EnabledIfEnvironmentVariable(named = "BZN_P1_RTP", matches = "1")
class GameReturnSimulationTest {

    private static final int PLAYS = 10_000_000;
    private static final long BET = 100;
    private static final long SEED = 20261212;

    @Test
    void drawsTenMillionHandsAndRounds() {
        var random = new SplittableRandom(SEED);
        var bauCua = new BauCua(12_000, random::nextInt);
        var poker = new MiniPoker(random::nextInt);
        var bet = new BetIntent(new UUID(0, 1), new UUID(0, 2), 1, 1, 1, BET, 1, 1);
        long roundPaid = 0;
        long spinPaid = 0;
        long royals = 0;
        for (int i = 0; i < PLAYS; i++) {
            roundPaid += bauCua.payout(bet, bauCua.draw());
            var hand = poker.draw(1, BET);
            spinPaid += hand.payout();
            if (hand.jackpot()) {
                royals++;
            }
        }
        assertThat(roundPaid).isBetween(900_000_000L, 920_000_000L);
        assertThat(spinPaid).isBetween(910_000_000L, 980_000_000L);
        assertThat(royals).isBetween(30L, 115L);
        System.out.printf("GAME_RETURN seed=%d plays_per_game=%d total_bet_per_game=%d baucua_paid=%d "
                + "poker_paid_before_jackpots=%d royal_count=%d%n", SEED, PLAYS, PLAYS * BET, roundPaid, spinPaid,
                royals);
    }
}
