package bzn.gateway.bus;

import bzn.core.time.Clock;
import io.nats.client.Connection;
import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

/** Kiểm đường tới bộ trả lời cấp vùng qua chính kết nối NATS đang dùng. */
public final class RegionalProbe implements BooleanSupplier, AutoCloseable {

    private static final Clock CLOCK = Clock.system();
    private static final Duration TIMEOUT = Duration.ofMillis(400);
    private static final long MAX_AGE = TimeUnit.MILLISECONDS.toNanos(1_500);
    private static final byte[] EMPTY = new byte[0];
    private final Connection nats;
    private final String subject;
    private final ScheduledExecutorService timer =
            Executors.newSingleThreadScheduledExecutor(Thread.ofVirtual().name("regional-probe").factory());
    private volatile long lastResponse;

    public RegionalProbe(Connection nats, String region) {
        this.nats = nats;
        subject = subject(region);
        timer.scheduleWithFixedDelay(this::ping, 0, 300, TimeUnit.MILLISECONDS);
    }

    private static String subject(String region) {
        if (!region.matches("[a-z0-9][a-z0-9-]{0,31}")) {
            throw new IllegalArgumentException("Mã vùng NATS không hợp lệ");
        }
        return "bzn." + region + ".health";
    }

    private void ping() {
        try {
            var reply = nats.requestWithTimeout(subject, EMPTY, TIMEOUT).get(TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
            lastResponse = reply != null && !reply.isStatusMessage() ? CLOCK.nanos() : 0;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception unavailable) {
            lastResponse = 0;
        }
    }

    @Override
    public boolean getAsBoolean() {
        long response = lastResponse;
        return nats.getStatus() == Connection.Status.CONNECTED && response != 0
                && CLOCK.nanos() - response < MAX_AGE;
    }

    @Override
    public void close() {
        timer.shutdownNow();
    }
}
