package bzn.wallet.pg;

import static org.assertj.core.api.Assertions.assertThat;

import bzn.wallet.api.TxState;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class DrillWindowsTest {
    @Test void hoursAreBoundedAndLateSamplesStayInTheOriginalWindow() {
        var samples = new DrillWindows(7200, 10200);
        long end = TimeUnit.SECONDS.toNanos(7200);
        long cut = TimeUnit.SECONDS.toNanos(300);
        samples.api(0, 19999);
        samples.finish(cut - 20_000_000, cut, DrillMix.SPIN_XU);
        samples.api(end - 1, 20_000);
        samples.finish(end - 1, end, DrillMix.HOLD_VIN);
        String report = samples.json(10200, 512, new FixedRateLoad.Dispatches(73_440_000, 2, 0, 73_439_998), 1, 0);
        assertThat(report).contains("\"businessInWindow\":1", "\"businessCompleted\":2",
                "\"offset\":0,\"seconds\":300,\"completed\":0,\"samples\":1,\"apiSamples\":1,\"p99\":20.000,\"apiP99\":19.999",
                "\"offset\":300,\"seconds\":300,\"completed\":1,\"samples\":0",
                "\"offset\":6900,\"seconds\":300,\"completed\":0,\"samples\":1");
        assertThat(report.split("\"offset\"")).hasSize(25);
    }

    @Test void balancedScheduleHasBothCurrenciesInEveryGroupAndTracksCompletedActions() {
        for (long first : new long[]{0, 50, 3_059_950, 3_060_000, 73_439_950}) {
            var samples = new DrillWindows(1, 50);
            for (long seq = first; seq < first + 50; seq++) {
                var type = DrillMix.balanced(seq);
                long target = (seq - first) * 20_000_000;
                samples.api(target, 100);
                if (!type.spin) samples.api(target, 100);
                samples.finish(target, target + 200_000, type);
            }
            assertThat(samples.json(50, 512, new FixedRateLoad.Dispatches(50, 50, 0, 0), 65, 0))
                    .contains("\"apiSamples\":65", "\"spinVin\":28,\"spinXu\":7,\"holdVin\":12,\"holdXu\":3");
        }
    }

    @Test void neverRoundsDownAcrossThreshold() {
        var lat = new DrillWindows.Latency();
        for (int i = 0; i < 98; i++) lat.add(19_999);
        lat.add(20_000);
        lat.add(90_000_000);
        assertThat(lat.percentile(990)).isEqualTo(20_000);
        assertThat(lat.percentile(999)).isEqualTo(90_000_000);
    }

    @Test void streamsEachExpectedDecisionOnce() throws Exception {
        try (var receipts = new DrillReceipts(20_001)) {
            for (int i = 0; i < 20_001; i++) receipts.add(new UUID(0, i), TxState.POSTED);
            assertThat(receipts.next()).hasSize(20_000);
            assertThat(receipts.next()).containsExactly(java.util.Map.entry(new UUID(0, 20_000), TxState.POSTED));
            assertThat(receipts.next()).isEmpty();
            assertThat(receipts.count()).isEqualTo(20_001);
        }
    }
}
