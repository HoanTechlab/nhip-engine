package bzn.testkit.dst;

import java.util.List;
import java.util.Optional;
import java.util.function.Function;

/** Chạy một kịch bản DST trên nhiều seed, phát lại một seed, và thu nhỏ cấu hình gây lỗi. */
public final class Dst {

    /** Một kịch bản: dựng mô phỏng từ seed và cấu hình, chạy, trả kết quả. Phải tất định. */
    @FunctionalInterface
    public interface Scenario<C> {
        Outcome run(long seed, C config);
    }

    public record Outcome(long seed, String violation, long steps, long traceHash, List<String> traceTail) {

        public boolean failed() {
            return violation != null;
        }

        public static Outcome of(Simulation sim, InvariantViolation v) {
            return new Outcome(sim.seed(), v == null ? null : v.getMessage(), sim.steps(), sim.trace().hash(),
                    sim.trace().tail());
        }

        public String report() {
            return "seed=" + seed + " steps=" + steps + " violation=" + violation + "\n  last events:\n    "
                    + String.join("\n    ", traceTail);
        }
    }

    public record Minimal<C>(C config, Outcome outcome) {
    }

    private Dst() {
    }

    /** Chạy các seed [firstSeed, firstSeed + seeds); trả lần lỗi đầu tiên nếu có. */
    public static <C> Optional<Outcome> explore(Scenario<C> scenario, C config, long firstSeed, int seeds) {
        for (long s = firstSeed; s < firstSeed + seeds; s++) {
            Outcome o = scenario.run(s, config);
            if (o.failed()) {
                return Optional.of(o);
            }
        }
        return Optional.empty();
    }

    /**
     * Thu nhỏ tham lam: thử lần lượt các cấu hình nhỏ hơn do {@code smaller} đưa ra; với mỗi cấu hình thử tối đa
     * {@code seedsPerCandidate} seed bắt đầu từ seed đang lỗi. Giữ cấu hình nhỏ nhất vẫn lỗi.
     */
    public static <C> Minimal<C> shrink(Scenario<C> scenario, C config, Outcome failing,
                                        Function<C, List<C>> smaller, int seedsPerCandidate) {
        C best = config;
        Outcome bestOutcome = failing;
        boolean progress = true;
        while (progress) {
            progress = false;
            for (C candidate : smaller.apply(best)) {
                Optional<Outcome> o = explore(scenario, candidate, bestOutcome.seed(), seedsPerCandidate);
                if (o.isPresent()) {
                    best = candidate;
                    bestOutcome = o.get();
                    progress = true;
                    break;
                }
            }
        }
        return new Minimal<>(best, bestOutcome);
    }
}
