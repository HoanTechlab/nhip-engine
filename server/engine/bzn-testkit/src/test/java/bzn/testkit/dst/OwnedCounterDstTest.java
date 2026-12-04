package bzn.testkit.dst;

import static org.assertj.core.api.Assertions.assertThat;

import bzn.testkit.dst.Dst.Outcome;
import bzn.testkit.dst.OwnedCounterScenario.Config;
import bzn.testkit.dst.OwnedCounterScenario.Variant;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** Nghiệm thu P0-05: DST tìm ra lỗi cài cố ý, tái hiện bằng seed, thu nhỏ được; bản đúng qua mọi seed. */
class OwnedCounterDstTest {

    private static final int SEEDS = Integer.getInteger("bzn.dst.seeds", 500);
    private final OwnedCounterScenario scenario = new OwnedCounterScenario();

    @Test
    void findsTheLeaseOnlyBugAndReplaysItFromTheSeed() {
        Config config = Config.defaults(Variant.LEASE_ONLY);
        Optional<Outcome> found = Dst.explore(scenario, config, 1, SEEDS);
        assertThat(found).as("DST must find the planted bug within %d seeds", SEEDS).isPresent();
        Outcome first = found.get();
        assertThat(first.violation()).startsWith("lost increments");

        Outcome replay = scenario.run(first.seed(), config);
        assertThat(replay.violation()).isEqualTo(first.violation());
        assertThat(replay.traceHash()).isEqualTo(first.traceHash());
        assertThat(replay.steps()).isEqualTo(first.steps());

        Dst.Minimal<Config> minimal = Dst.shrink(scenario, config, first, Config::smaller, 50);
        assertThat(minimal.outcome().failed()).isTrue();
        assertThat(minimal.config().durationMs()).isLessThanOrEqualTo(config.durationMs());
        Outcome again = scenario.run(minimal.outcome().seed(), minimal.config());
        assertThat(again.traceHash()).isEqualTo(minimal.outcome().traceHash());
        System.out.printf("planted bug: first seed %d after %d steps; shrunk to %s seed %d%n%s%n", first.seed(),
                first.steps(), minimal.config(), minimal.outcome().seed(), minimal.outcome().report());
    }

    @Test
    void fencedVersionHoldsTheInvariantForEverySeed() {
        Optional<Outcome> found = Dst.explore(scenario, Config.defaults(Variant.FENCED), 1, SEEDS);
        assertThat(found.map(Outcome::report)).isEmpty();
    }

    @Test
    void sameSeedSameTrace() {
        Config config = Config.defaults(Variant.FENCED);
        Outcome a = scenario.run(42, config);
        Outcome b = scenario.run(42, config);
        assertThat(a.traceHash()).isEqualTo(b.traceHash());
        assertThat(a.steps()).isEqualTo(b.steps()).isGreaterThan(1_000);
        assertThat(scenario.run(43, config).traceHash()).isNotEqualTo(a.traceHash());
    }
}
