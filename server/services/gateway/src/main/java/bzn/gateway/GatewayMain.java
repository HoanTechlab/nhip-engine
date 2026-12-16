package bzn.gateway;

import bzn.core.time.Clock;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * Chạy gateway độc lập (dùng cho đo tải). Cấu hình qua thuộc tính JVM {@code bzn.gw.*} hoặc biến môi trường
 * {@code BZN_GW_*}: NATS_URL, JWKS_FILE (bắt buộc), PORT (mặc định 0 = cổng ngẫu nhiên), ISSUER, AUDIENCE,
 * GATEWAY_ID, TRANSPORT, IO_THREADS, RATE_BURST, RATE_PER_SECOND, MAX_CONNECTIONS, MAX_SESSIONS_PER_USER,
 * IDLE_TIMEOUT_MS, STATS_FILE, JWKS_RELOAD_MS.
 * REGION bật kiểm đường tới bộ trả lời NATS ở vùng đã cấu hình.
 * Luôn bind 127.0.0.1. In một dòng {@code GATEWAY_READY port=N transport=T} khi sẵn sàng.
 */
public final class GatewayMain {

    private GatewayMain() {
    }

    private static String get(String name, String def) {
        String v = System.getProperty("bzn.gw." + name.toLowerCase(java.util.Locale.ROOT));
        if (v == null) {
            v = System.getenv("BZN_GW_" + name);
        }
        return v != null ? v : def;
    }

    public static void main(String[] args) throws Exception {
        String natsUrl = get("NATS_URL", null);
        String jwksFile = get("JWKS_FILE", null);
        if (natsUrl == null || jwksFile == null) {
            System.err.println("thiếu NATS_URL hoặc JWKS_FILE");
            System.exit(2);
        }
        var jwks = new JwksFile(Path.of(jwksFile));
        GatewayConfig.Builder b = GatewayConfig.builder(natsUrl, jwks.initial());
        b.port = Integer.parseInt(get("PORT", "0"));
        b.issuer = get("ISSUER", b.issuer);
        b.audience = get("AUDIENCE", b.audience);
        b.gatewayId = get("GATEWAY_ID", b.gatewayId);
        b.transport = GatewayConfig.TransportKind.valueOf(get("TRANSPORT", "AUTO"));
        b.ioThreads = Integer.parseInt(get("IO_THREADS", String.valueOf(b.ioThreads)));
        b.rateBurst = Integer.parseInt(get("RATE_BURST", String.valueOf(b.rateBurst)));
        b.ratePerSecond = Integer.parseInt(get("RATE_PER_SECOND", String.valueOf(b.ratePerSecond)));
        b.maxConnections = Integer.parseInt(get("MAX_CONNECTIONS", String.valueOf(b.maxConnections)));
        b.maxSessionsPerUser = Integer.parseInt(get("MAX_SESSIONS_PER_USER", String.valueOf(b.maxSessionsPerUser)));
        b.idleTimeoutMs = Integer.parseInt(get("IDLE_TIMEOUT_MS", String.valueOf(b.idleTimeoutMs)));
        b.requestTimeoutMs = Integer.parseInt(get("REQUEST_TIMEOUT_MS", String.valueOf(b.requestTimeoutMs)));
        String statsFile = get("STATS_FILE", null);
        int reloadMs = Integer.parseInt(get("JWKS_RELOAD_MS", "1000"));

        Gateway gw = Gateway.start(b.build(), Clock.system(), get("REGION", null),
                Boolean.parseBoolean(get("MANAGEMENT", "false")));
        var reloader = Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform().daemon().name("jwks-reload").factory());
        if (reloadMs > 0) {
            reloader.scheduleWithFixedDelay(() -> jwks.reload(gw), reloadMs, reloadMs, TimeUnit.MILLISECONDS);
        }
        CountDownLatch stop = new CountDownLatch(1);
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            reloader.shutdownNow();
            // Ghi số đo trước khi rút êm để không lẫn với việc đóng hàng loạt.
            if (statsFile != null) {
                try {
                    Files.writeString(Path.of(statsFile), gw.metrics().summary() + "\nsessions=" + gw.sessionCount()
                            + " connections=" + gw.connectionCount() + "\n");
                } catch (java.io.IOException e) {
                    System.err.println("không ghi được stats: " + e);
                }
            }
            gw.close();
            stop.countDown();
        }));
        System.out.println("GATEWAY_READY port=" + gw.port() + " transport=" + gw.transportName());
        System.out.flush();
        // Điều khiển qua stdin cho công cụ đo tải: "reset" xoá biểu đồ độ trễ, "stats" in số đo, "stop" thoát.
        Thread control = new Thread(() -> {
            try (var in = new java.io.BufferedReader(new java.io.InputStreamReader(System.in))) {
                for (String line; (line = in.readLine()) != null; ) {
                    switch (line.trim()) {
                        case "reset" -> {
                            gw.metrics().resetLatencies();
                            System.out.println("RESET_OK");
                        }
                        case "stats" -> {
                            Runtime rt = Runtime.getRuntime();
                            System.out.println("STATS_BEGIN\n" + gw.metrics().report()
                                    + "sessions=" + gw.sessionCount() + "\nconnections=" + gw.connectionCount()
                                    + "\nuser_subscriptions=" + gw.userSubscriptions()
                                    + "\nroom_subscriptions=" + gw.roomSubscriptions()
                                    + "\ncommands=" + gw.metrics().commands.sum()
                                    + "\nreplies=" + gw.metrics().replies.sum()
                                    + "\ntimeouts=" + gw.metrics().requestTimeouts.sum()
                                    + "\nheap_used_mb=" + (rt.totalMemory() - rt.freeMemory()) / (1024 * 1024)
                                    + "\nthreads=" + Thread.activeCount() + "\nSTATS_END");
                        }
                        case "stop" -> System.exit(0);
                        default -> { }
                    }
                    System.out.flush();
                }
            } catch (java.io.IOException e) {
                System.err.println("stdin đóng: " + e);
            }
        }, "control");
        control.setDaemon(true);
        control.start();
        stop.await();
    }
}
