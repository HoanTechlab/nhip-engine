package bzn.cluster.dst;

import static org.assertj.core.api.Assertions.assertThat;

import bzn.cluster.dst.RoomOwnershipScenario.Bug;
import bzn.cluster.dst.RoomOwnershipScenario.Config;
import bzn.testkit.dst.Dst;
import bzn.testkit.dst.Dst.Outcome;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** T-S1-6: DST giành/giữ/trao phòng với lỗi node, mạng, DB. Số seed: {@code -PdstSeeds} (CI 1.000, đêm 10.000). */
class RoomOwnershipDstTest {

    private static final int SEEDS = Integer.getInteger("bzn.dst.seeds", 500);
    private final RoomOwnershipScenario scenario = new RoomOwnershipScenario();

    @Test
    void noInvariantViolationAcrossSeeds() {
        Config config = Config.defaults(Bug.NONE);
        Stats total = new Stats();
        long started = System.nanoTime();
        Outcome failure = null;
        for (long seed = 1; seed <= SEEDS; seed++) {
            Outcome o = scenario.run(seed, config);
            total.add(scenario.lastStats());
            if (o.failed()) {
                failure = o;
                break;
            }
        }
        System.out.printf("T-S1-6 %d seeds in %.1f s: %s%n", total.seeds, (System.nanoTime() - started) / 1e9,
                total);
        assertThat(failure == null ? null : failure.report()).isNull();
        // Kịch bản phải thật sự chạm các đường khó, không chỉ "không lỗi".
        assertThat(total.held).isPositive();
        assertThat(total.excluded).isPositive();
        assertThat(total.closed).isPositive();
        assertThat(total.handoffs).isPositive();
        assertThat(total.staleWalletCalls).isPositive();
        assertThat(total.lostAppends).isPositive();
        assertThat(total.unknownAppends).isPositive();
        assertThat(total.recoveriesFromSnapshot).isPositive();
    }

    @Test
    void sameSeedSameTrace() {
        Config config = Config.defaults(Bug.NONE);
        Outcome a = scenario.run(7, config);
        Outcome b = scenario.run(7, config);
        assertThat(a.traceHash()).isEqualTo(b.traceHash());
        assertThat(a.steps()).isEqualTo(b.steps()).isGreaterThan(5_000);
        assertThat(scenario.run(8, config).traceHash()).isNotEqualTo(a.traceHash());
    }

    @Test
    void findsMissingTombstone() {
        assertFindsAndShrinks(Bug.NO_TOMBSTONE);
    }

    @Test
    void findsAppendWithoutCommitTimeCheck() {
        assertFindsAndShrinks(Bug.UNCHECKED_APPEND);
    }

    private void assertFindsAndShrinks(Bug bug) {
        Config config = Config.defaults(bug);
        Optional<Outcome> found = Dst.explore(scenario, config, 1, Math.max(SEEDS, 200));
        assertThat(found).as("DST must find planted bug %s", bug).isPresent();
        Outcome replay = scenario.run(found.get().seed(), config);
        assertThat(replay.traceHash()).isEqualTo(found.get().traceHash());
        Dst.Minimal<Config> min = Dst.shrink(scenario, config, found.get(), Config::smaller, 20);
        System.out.printf("planted %s: seed %d after %d steps -> %s%n  shrunk to %s seed %d%n", bug,
                found.get().seed(), found.get().steps(), found.get().violation(), min.config(),
                min.outcome().seed());
    }
}
