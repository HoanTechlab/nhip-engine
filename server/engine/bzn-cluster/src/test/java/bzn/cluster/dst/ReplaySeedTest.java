package bzn.cluster.dst;

import bzn.testkit.dst.Trace;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/**
 * Công cụ gỡ lỗi: phát lại một seed của T-S1-6 và ghi toàn bộ dấu vết ra {@code build/dst/}. Chỉ chạy khi có biến môi
 * trường, ví dụ {@code BZN_DST_SEED=5 BZN_DST_BUG=NONE ./gradlew :server:engine:bzn-cluster:test --tests
 * '*ReplaySeedTest*'}.
 */
class ReplaySeedTest {

    @Test
    @EnabledIfEnvironmentVariable(named = "BZN_DST_SEED", matches = "\\d+")
    void replay() throws IOException {
        long seed = Long.parseLong(System.getenv("BZN_DST_SEED"));
        var bug = RoomOwnershipScenario.Bug.valueOf(System.getenv().getOrDefault("BZN_DST_BUG", "NONE"));
        Trace.setTailSize(1_000_000);
        var outcome = new RoomOwnershipScenario().run(seed, RoomOwnershipScenario.Config.defaults(bug));
        Path out = Path.of("build", "dst", "room-ownership-seed-" + seed + ".txt");
        Files.createDirectories(out.getParent());
        Files.writeString(out, outcome.report());
        System.out.println(outcome.violation() + " -> " + out);
    }
}
