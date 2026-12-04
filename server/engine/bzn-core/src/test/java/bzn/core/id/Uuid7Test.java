package bzn.core.id;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.constraints.LongRange;
import org.junit.jupiter.api.Test;

class Uuid7Test {

    @Test
    void generatedIdsAreV7AndStrictlyIncreasingEvenWhenTheClockGoesBack() {
        AtomicLong now = new AtomicLong(1_764_806_400_000L);
        Uuid7Generator gen = new Uuid7Generator(now::get, new Random(1));
        List<UUID> ids = new ArrayList<>();
        for (int i = 0; i < 20_000; i++) {
            if (i == 10_000) {
                now.addAndGet(-5_000); // đồng hồ lùi
            } else if (i % 7 == 0) {
                now.incrementAndGet();
            }
            ids.add(gen.next());
        }
        for (int i = 1; i < ids.size(); i++) {
            assertThat(Uuid7.isV7(ids.get(i))).isTrue();
            assertThat(ids.get(i).compareTo(ids.get(i - 1)))
                    .as("signed compare is fine below 2^47 ms").isPositive();
        }
    }

    @Test
    void timestampRoundTrips() {
        long ms = 1_764_806_400_123L;
        UUID id = new Uuid7Generator(() -> ms, new Random(2)).next();
        assertThat(Uuid7.timestampMillis(id)).isEqualTo(ms);
        assertThat(Uuid7.lowerBound(ms).compareTo(id)).isNegative();
        assertThat(Uuid7.lowerBound(ms + 1).compareTo(id)).isPositive();
    }

    @Property
    void derivedIdKeepsTimestampAndIsDeterministic(@ForAll @LongRange(min = 0, max = Uuid7.MAX_MILLIS) long ms,
                                                    @ForAll long seed) {
        UUID base = new Uuid7Generator(() -> ms, new Random(seed)).next();
        UUID win = Uuid7.derive(base, "win");
        assertThat(Uuid7.isV7(win)).isTrue();
        assertThat(Uuid7.timestampMillis(win)).isEqualTo(ms);
        assertThat(Uuid7.derive(base, "win")).isEqualTo(win);
        assertThat(Uuid7.derive(base, "expiry-comp")).isNotEqualTo(win).isNotEqualTo(base);
    }

    @Test
    void rejectsNonV7Input() {
        assertThatThrownBy(() -> Uuid7.derive(UUID.randomUUID(), "win")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Uuid7.timestampMillis(UUID.nameUUIDFromBytes(new byte[] {1})))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
