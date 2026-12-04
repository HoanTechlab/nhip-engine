package bzn.core.id;

import bzn.core.time.Clock;
import java.security.SecureRandom;
import java.util.UUID;
import java.util.random.RandomGenerator;

/**
 * Sinh UUIDv7 tăng dần trong một tiến trình (RFC 9562, phương pháp 1: 12 bit {@code rand_a} làm bộ đếm).
 * Nếu đồng hồ lùi hoặc bộ đếm tràn trong cùng mili giây, mã tiếp tục tăng từ mốc cũ thay vì lùi lại.
 */
public final class Uuid7Generator {

    private static final int COUNTER_MAX = 0x0FFF;

    private final Clock clock;
    private final RandomGenerator random;
    private long lastMillis = -1;
    private int counter;

    public Uuid7Generator(Clock clock, RandomGenerator random) {
        this.clock = clock;
        this.random = random;
    }

    public static Uuid7Generator system() {
        return new Uuid7Generator(Clock.system(), new SecureRandom());
    }

    public synchronized UUID next() {
        long now = clock.millis();
        if (now > lastMillis) {
            lastMillis = now;
            counter = random.nextInt(COUNTER_MAX / 2);
        } else if (counter < COUNTER_MAX) {
            counter++;
        } else {
            lastMillis++;
            counter = random.nextInt(COUNTER_MAX / 2);
        }
        return Uuid7.of(lastMillis, counter, random.nextLong());
    }
}
