package bzn.gateway.session;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class AbuseWindowTest {

    private static final long MS = 1_000_000L;

    @Test
    void allowedFramesInBetweenDoNotForgiveViolations() {
        var window = new AbuseWindow(10_000 * MS, 500);
        long now = 0;
        int recorded = 0;
        boolean exceeded = false;
        // Mỗi lần nạp token cho qua một khung rồi 100 khung bị chặn: cách đếm cũ xoá số đếm ở khung hợp lệ.
        while (!exceeded && recorded < 1_000) {
            for (int i = 0; i < 100 && !exceeded; i++) {
                exceeded = window.exceeded(now);
                recorded++;
            }
            now += 5 * MS;
        }
        assertThat(exceeded).isTrue();
        assertThat(recorded).isEqualTo(501);
    }

    @Test
    void countRestartsInNextWindow() {
        var window = new AbuseWindow(10_000 * MS, 3);
        assertThat(window.exceeded(0)).isFalse();
        assertThat(window.exceeded(1_000 * MS)).isFalse();
        assertThat(window.exceeded(9_999 * MS)).isFalse();
        assertThat(window.exceeded(10_000 * MS)).isFalse();
        assertThat(window.exceeded(10_001 * MS)).isFalse();
        assertThat(window.exceeded(10_002 * MS)).isFalse();
        assertThat(window.exceeded(10_003 * MS)).isTrue();
    }

    @Test
    void rejectsInvalidLimits() {
        assertThatThrownBy(() -> new AbuseWindow(0, 1)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new AbuseWindow(1, 0)).isInstanceOf(IllegalArgumentException.class);
    }
}
