package bzn.wallet.pg;

import static org.assertj.core.api.Assertions.assertThat;

import bzn.wallet.api.WalletStatus;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class WalletLoadSamplesTest {

    @Test
    void roomDelaysSpreadTransfersAndCapAfterFiveRetries() {
        var id = new UUID(0, 73);
        assertThat(WalletLoadTest.retryDelayMs(false, id, 1)).isEqualTo(20);
        assertThat(WalletLoadTest.retryDelayMs(true, id, 1)).isEqualTo(273);
        assertThat(WalletLoadTest.retryDelayMs(true, id, 2)).isEqualTo(473);
        assertThat(WalletLoadTest.retryDelayMs(true, id, 5)).isEqualTo(3273);
        assertThat(WalletLoadTest.retryDelayMs(true, id, 64)).isEqualTo(3273);
        assertThat(WalletLoadTest.retryDelayMs(true, new UUID(0, 0x80000000L), 1)).isBetween(200L, 299L);
    }

    @Test
    void retriesAreAttemptsOfOneCommandWithIndependentReasons() {
        var s = new WalletLoadSamples();
        assertThat(s.retry(WalletStatus.OVERLOADED, true)).isTrue();
        assertThat(s.retry(WalletStatus.NOT_OWNER, false)).isTrue();
        assertThat(s.retry(WalletStatus.OUTCOME_UNKNOWN, false)).isTrue();
        assertThat(s.retry(WalletStatus.DUPLICATE, false)).isFalse();
        s.command(100, 75_000);
        s.completed(100, 75_000);
        var t = WalletLoadSamples.summarize(List.of(s));
        assertThat(t.commands()).isOne();
        assertThat(t.completed()).isOne();
        assertThat(t.attempts()).isEqualTo(4);
        assertThat(t.retriedCommands()).isOne();
        assertThat(t.unknown()).isOne();
        assertThat(t.overloaded()).isOne();
        assertThat(t.notOwner()).isOne();
        assertThat(t.duplicates()).isOne();
    }

    @Test
    void holdAndSettleFinishOneBusinessActionAndDoNotHideLongDelays() {
        var a = new WalletLoadSamples();
        var b = new WalletLoadSamples();
        a.command(20, 19_000);
        a.command(25_001, 24_981_000);
        a.completed(25_001, 25_000_000);
        b.command(25_002, 1_000);
        b.completed(25_002, 1_000);
        var samples = List.of(a, b);
        var t = WalletLoadSamples.summarize(samples);
        assertThat(t.commands()).isEqualTo(3);
        assertThat(WalletLoadSamples.completedBefore(samples, 25_002)).isOne();
        assertThat(WalletLoadSamples.lastResultMs(samples)).isEqualTo(25_002);
        assertThat(t.completed()).isEqualTo(2);
        assertThat(t.retriedCommands()).isZero();
        assertThat(WalletLoadSamples.window("lệnh", samples, 0, 25_002, false))
                .contains("ops=2 ", "p99=24981.00 ms");
        assertThat(WalletLoadSamples.window("nghiệp vụ", samples, 0, 25_002, true))
                .contains("ops=1 ", "p99=25000.00 ms");
        assertThat(WalletLoadSamples.window("đoạn tiếp", samples, 25_002, 25_003, true))
                .contains("ops=1 ", "p99=1.00 ms");
    }

    @Test
    void insufficientBalanceIsFinalWithoutCompletedBusinessAction() {
        var s = new WalletLoadSamples();
        assertThat(s.retry(WalletStatus.INSUFFICIENT_FUNDS, true)).isFalse();
        s.command(99, 8_000);
        var t = WalletLoadSamples.summarize(List.of(s));
        assertThat(t.commands()).isOne();
        assertThat(t.completed()).isZero();
        assertThat(t.attempts()).isOne();
        assertThat(t.retriedCommands()).isZero();
    }
}
