package bzn.games.spy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import bzn.social.SocialTurns;
import java.util.Base64;
import java.util.List;
import org.junit.jupiter.api.Test;

final class SocialTurnsTest {
    private static final List<Long> IDS = List.of(21L, 22L, 23L);

    @Test void noReplacementAndNoMutation() {
        assertThat(SocialTurns.draw(IDS, 3, n -> n - 1)).containsExactly(23L, 22L, 21L);
        assertThat(SocialTurns.rotate(IDS, 2)).containsExactly(23L, 21L, 22L);
        assertThatIllegalArgumentException().isThrownBy(() -> SocialTurns.draw(IDS, 4, n -> 0));
        assertThatIllegalArgumentException().isThrownBy(() -> SocialTurns.draw(IDS, 1, n -> n));
        assertThatIllegalArgumentException().isThrownBy(() -> SocialTurns.draw(List.of(1L, 1L), 1, n -> 0));
    }

    @Test void exactRosterAndOrderedTies() {
        assertThat(SocialTurns.allConfirmed(IDS, List.of(23L, 21L, 22L))).isTrue();
        assertThat(SocialTurns.allConfirmed(IDS, List.of(23L, 21L, 21L))).isFalse();
        assertThat(SocialTurns.allConfirmed(IDS, List.of(23L, 21L, 24L))).isFalse();
        assertThat(SocialTurns.allConfirmed(List.of(), List.of())).isFalse();
        var tally = SocialTurns.tally(IDS, List.of(23L, 21L));
        assertThat(tally.leaders()).containsExactly(21L, 23L);
        assertThat(tally.counts().values()).containsExactly(1, 0, 1);
        assertThat(SocialTurns.tally(IDS, List.of()).leaders()).isEmpty();
        assertThatIllegalArgumentException().isThrownBy(() -> SocialTurns.tally(IDS, List.of(77L)));
    }

    @Test void resumeVersionFiveWithOnePendingBallot() {
        // Dữ liệu nhị phân và kết quả sau hạn lấy từ gói luật 5 tại d58dfeb.
        var old = Base64.getDecoder().decode(
                "CiYIAhABGgMXFRYiBAgBEBciBAgBEBUiBAgBEBYqAxcVFjABUAJYARIDFRYXGgEXIgdCw7p0IGJpKglCw7p0IGNow6wyBAgVEBc4BUAD");
        var after = Base64.getDecoder().decode(
                "CAQQARoCFRYiBAgBEBciBAgBEBUiBAgBEBY6EggBGgQIFxABGgIIFRoCCBYgF0IZCAESARcaB0LDunQgYmkiCULDunQgY2jDrFACWAE=");
        var rules = new SpyRules(List.of(), n -> { throw new AssertionError("Không rút lại vai"); });
        assertThat(rules.readsVersion(5)).isTrue();
        assertThat(rules.view(rules.timeout(old))).isEqualTo(after);
    }
}
