package bzn.gateway.dev;

import bzn.core.time.Clock;
import bzn.gateway.Gateway;
import bzn.gateway.GatewayConfig;
import bzn.gateway.support.FakeRoom;
import bzn.gateway.support.MultiCurrencyWallet;
import bzn.gateway.support.TestKeys;
import bzn.protocol.common.v1alpha1.Balance;
import bzn.protocol.common.v1alpha1.Currency;
import bzn.testkit.containers.BznContainers;
import com.google.protobuf.ByteString;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.nats.client.Connection;
import io.nats.client.Nats;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import org.testcontainers.containers.GenericContainer;

/**
 * Môi trường dev cho test client TypeScript (S4): NATS thật trong container (chỉ 127.0.0.1), hai gateway A và B
 * (port 0, chỉ 127.0.0.1), ví và phòng giả mặc định, và một máy chủ HTTP điều khiển nhỏ (loopback, port
 * ngẫu nhiên). Chạy bằng {@code ./gradlew :server:services:gateway:devHarness}.
 *
 * <p>In đúng một dòng máy đọc được {@code DEV_HARNESS_READY {json}} khi sẵn sàng. Thoát và dừng container khi
 * stdin đóng (tiến trình cha Node đóng stdin để dừng) hoặc khi nhận SIGTERM. Không bao giờ để container sót lại.
 *
 * <p>Điều khiển (GET hoặc POST, tham số trên query): {@code /health}, {@code /state},
 * {@code /token?user=&ttlMs=}, {@code /balance?user=&currency=VIN|XU&amount=&publish=true|false},
 * {@code /balance/raw?user=&currency=&amount=&epoch=&version=} (chỉ phát sự kiện, không đổi ví),
 * {@code /room/event?room=&payload=}, {@code /gateway/{A|B}/abort}, {@code /gateway/{A|B}/drain}.
 */
public final class DevHarness {

    private static final long TOKEN_TTL_MS = 600_000;

    private final GenericContainer<?> nats = BznContainers.nats();
    private Connection fixtureConn;
    private FakeRoom room;
    private MultiCurrencyWallet wallet;
    private org.testcontainers.postgresql.PostgreSQLContainer pg;
    private RoundFixture round;
    private final TestKeys keys = new TestKeys("k-dev");
    private final Map<String, Gateway> gateways = new HashMap<>();
    private HttpServer http;
    private final ExecutorService httpThreads = Executors.newVirtualThreadPerTaskExecutor();
    private final AtomicBoolean stopped = new AtomicBoolean();
    private final CountDownLatch done = new CountDownLatch(1);

    private DevHarness(boolean withRound, boolean withJournal, int players, int rooms, int lanes, int nodes) throws Exception {
        try {
            nats.start();
            String natsUrl = BznContainers.natsUrl(nats);
            fixtureConn = Nats.connect(natsUrl);
            if (withRound) {
                pg = rooms > 0 ? BznContainers.postgresDurable(2, "256MB") : BznContainers.postgres()
                        .withCommand("postgres", "-c", "fsync=on", "-c", "synchronous_commit=on");
                pg.start();
                round = new RoundFixture();
                round.start(fixtureConn, pg.getJdbcUrl(), pg.getUsername(), pg.getPassword(), withJournal, players, rooms, lanes, nodes);
            } else {
                room = new FakeRoom(fixtureConn);
                wallet = new MultiCurrencyWallet(fixtureConn);
            }
            for (String name : new String[] {"A", "B"}) {
                GatewayConfig.Builder b = GatewayConfig.builder(natsUrl, keys.publicJwks());
                b.port = 0;
                b.gatewayId = "dev-" + name;
                b.heartbeatMs = 2_000;
                b.idleTimeoutMs = 10_000;
                b.requestTimeoutMs = withRound ? 4_000 : 1_500;
                b.resumeRetentionMs = 60_000;
                b.drainWaitMs = 2_000;
                gateways.put(name, Gateway.start(b.build(), Clock.system()));
            }
            http = HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0);
            http.setExecutor(httpThreads);
            http.createContext("/", this::handle);
            http.start();
        } catch (Exception e) {
            try {
                shutdown();
            } catch (RuntimeException cleanup) {
                e.addSuppressed(cleanup);
            }
            throw e;
        }
    }

    // ------------------------------------------------------------------ điều khiển

    private void handle(HttpExchange ex) throws IOException {
        String body;
        int status = 200;
        try {
            body = route(ex.getRequestURI().getPath(), query(ex.getRequestURI().getRawQuery()));
        } catch (IllegalArgumentException e) {
            status = 400;
            body = "{\"error\":\"" + e.getMessage() + "\"}";
        } catch (Exception e) {
            status = 500;
            body = "{\"error\":\"" + e + "\"}";
        }
        byte[] out = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("content-type", "text/plain; charset=utf-8");
        ex.sendResponseHeaders(status, out.length);
        ex.getResponseBody().write(out);
        ex.close();
    }

    private static Map<String, String> query(String raw) {
        Map<String, String> q = new HashMap<>();
        if (raw == null) {
            return q;
        }
        for (String pair : raw.split("&")) {
            int i = pair.indexOf('=');
            if (i > 0) {
                q.put(java.net.URLDecoder.decode(pair.substring(0, i), StandardCharsets.UTF_8),
                        java.net.URLDecoder.decode(pair.substring(i + 1), StandardCharsets.UTF_8));
            }
        }
        return q;
    }

    private static String need(Map<String, String> q, String name) {
        String v = q.get(name);
        if (v == null) {
            throw new IllegalArgumentException("thiếu tham số " + name);
        }
        return v;
    }

    private static Currency currency(String text) {
        return switch (text) {
            case "VIN" -> Currency.CURRENCY_VIN;
            case "XU" -> Currency.CURRENCY_XU;
            default -> throw new IllegalArgumentException("loại tiền không hợp lệ: " + text);
        };
    }

    private static String json(Balance b) {
        return "{\"currency\":\"" + (b.getCurrency() == Currency.CURRENCY_VIN ? "VIN" : "XU") + "\",\"amount\":\""
                + b.getAmount() + "\",\"epoch\":\"" + b.getEpoch() + "\",\"version\":\"" + b.getVersion() + "\"}";
    }

    private synchronized String route(String path, Map<String, String> q) throws Exception {
        switch (path) {
            case "/health":
                return "ok";
            case "/state": {
                StringBuilder sb = new StringBuilder("{");
                boolean first = true;
                for (var e : gateways.entrySet()) {
                    sb.append(first ? "" : ",").append('"').append(e.getKey()).append("\":{\"sessions\":")
                            .append(e.getValue().sessionCount()).append(",\"connections\":")
                            .append(e.getValue().connectionCount()).append('}');
                    first = false;
                }
                return sb.append('}').toString();
            }
            case "/token":
                return keys.token(Long.parseLong(need(q, "user")),
                        Long.parseLong(q.getOrDefault("ttlMs", Long.toString(TOKEN_TTL_MS))));
            default:
                break;
        }
        if (path.startsWith("/gateway/")) {
            return handleGateway(path);
        }
        if (round != null) {
            return switch (path) {
                case "/round/room" -> Long.toString(round.roomId());
                case "/round/pause-hold" -> {
                    round.pauseNextHold();
                    yield "done";
                }
                case "/round/handoff" -> {
                    round.handoff();
                    yield "done";
                }
                case "/round/ledger" -> round.ledger();
                case "/round/wallet-audit" -> round.walletAudit();
                case "/round/traffic" -> round.traffic();
                case "/round/soak-room" -> round.soakRoom(Long.parseLong(need(q, "room")));
                case "/round/suspend-clock-player" -> {
                    round.suspendClockPlayer();
                    yield "done";
                }
                case "/round/lose-clock-owner" -> {
                    round.loseClockOwner(Long.parseLong(need(q, "room")));
                    yield "done";
                }
                case "/round/clocks" -> {
                    round.clocksEnabled = Boolean.parseBoolean(need(q, "enabled"));
                    yield "done";
                }
                case "/round/hosted" -> {
                    round.enableHosted();
                    yield "done";
                }
                case "/round/teams" -> {
                    round.teams(Boolean.parseBoolean(need(q, "enabled")));
                    yield "done";
                }
                case "/round/season" -> {
                    round.startSeason();
                    yield "done";
                }
                case "/round/idle" -> {
                    round.idle(Long.parseLong(need(q, "room")), Long.parseLong(need(q, "user")));
                    yield "done";
                }
                case "/round/pause-table" -> {
                    round.pauseTable();
                    yield "done";
                }
                case "/round/recover-table" -> {
                    round.recoverTable();
                    yield "done";
                }
                case "/round/table-ledger" -> round.tableLedger();
                default -> throw new IllegalArgumentException("đường dẫn lạ: " + path);
            };
        }
        return fakeFixtureCall(path, q);
    }

    private String fakeFixtureCall(String path, Map<String, String> q) {
        switch (path) {
            case "/balance": {
                Balance b = wallet.set(Long.parseLong(need(q, "user")), currency(need(q, "currency")),
                        Long.parseLong(need(q, "amount")), Boolean.parseBoolean(q.getOrDefault("publish", "true")));
                // Một lần round trip NATS để chắc chắn sự kiện (nếu có) đã tới server trước khi test đi tiếp.
                flushNats();
                return json(b);
            }
            case "/balance/raw": {
                Balance b = Balance.newBuilder().setCurrency(currency(need(q, "currency")))
                        .setAmount(Long.parseLong(need(q, "amount"))).setEpoch(Long.parseLong(need(q, "epoch")))
                        .setVersion(Long.parseLong(need(q, "version"))).build();
                wallet.publish(Long.parseLong(need(q, "user")), b);
                flushNats();
                return json(b);
            }
            case "/room/event": {
                long roomId = Long.parseLong(need(q, "room"));
                long version = room.version(roomId, false) + 1;
                // Thân sự kiện phòng giả: "<phiên bản>|<nội dung>"; client giải mã phiên bản từ đây.
                String payload = version + "|" + q.getOrDefault("payload", "");
                room.publishEvent(roomId, ByteString.copyFromUtf8(payload));
                flushNats();
                return Long.toString(version);
            }
            default:
                throw new IllegalArgumentException("đường dẫn lạ: " + path);
        }
    }

    private String handleGateway(String path) {
        String[] parts = path.split("/");
        if (parts.length == 4 && parts[1].equals("gateway")) {
            Gateway g = gateways.get(parts[2]);
            if (g == null) {
                throw new IllegalArgumentException("gateway lạ: " + parts[2]);
            }
            switch (parts[3]) {
                case "abort" -> g.abort();
                case "drain" -> g.close();
                default -> throw new IllegalArgumentException("hành động lạ: " + parts[3]);
            }
            return "done";
        }
        throw new IllegalArgumentException("đường dẫn lạ: " + path);
    }

    private void flushNats() {
        try {
            fixtureConn.flush(java.time.Duration.ofSeconds(2));
        } catch (java.util.concurrent.TimeoutException | InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    // ------------------------------------------------------------------ vòng đời

    private String readyLine() {
        return "DEV_HARNESS_READY {\"gatewayA\":" + gateways.get("A").port() + ",\"gatewayB\":" + gateways.get("B").port()
                + ",\"control\":" + http.getAddress().getPort() + ",\"nats\":" + nats.getMappedPort(4222)
                + ",\"runId\":\"" + BznContainers.RUN_ID + "\"}";
    }

    @SuppressWarnings("try")
    private void shutdown() {
        if (!stopped.compareAndSet(false, true)) {
            return;
        }
        try {
            if (http != null) {
                http.stop(0);
            }
            httpThreads.shutdownNow();
        } catch (RuntimeException ignored) {
            // đang tắt
        }
        for (Gateway g : gateways.values()) {
            try {
                g.abort();
            } catch (RuntimeException ignored) {
                // đã dừng
            }
        }
        try (var broker = nats; var conn = fixtureConn; var database = pg; var fixture = round) {
            // Các tài nguyên tự đóng ở cuối khối.
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            System.out.println("DEV_HARNESS_STOPPED");
            System.out.flush();
            done.countDown();
        }
    }

    public static void main(String[] args) throws Exception {
        DevHarness h;
        try {
            boolean journal = args.length > 0 && args[0].equals("journal");
            int players = args.length > 1 ? Integer.parseInt(args[1]) : 3;
            int rooms = args.length > 2 ? Integer.parseInt(args[2]) : 0;
            int nodes = args.length > 4 ? Integer.parseInt(args[4]) : 1;
            int lanes = args.length > 3 ? Integer.parseInt(args[3]) : 1;
            if (players < 3 || players > (rooms > 0 ? 1024 : 64) || rooms < 0 || rooms > Math.min(players, 256)
                    || lanes < 1 || lanes > 8 || nodes < 1 || nodes > 2 || nodes > 1 && rooms == 0)
                throw new IllegalArgumentException("Cấu hình thử phòng không hợp lệ");
            h = new DevHarness(journal || (args.length > 0 && args[0].equals("round")), journal, players, rooms, lanes, nodes);
        } catch (Exception e) {
            e.printStackTrace();
            System.exit(1);
            return;
        }
        Runtime.getRuntime().addShutdownHook(new Thread(h::shutdown, "harness-shutdown"));
        System.out.println(h.readyLine());
        System.out.flush();
        // stdin đóng (tiến trình cha thoát hoặc chủ động đóng) thì dừng hẳn.
        Thread watcher = new Thread(() -> {
            try {
                while (System.in.read() != -1) {
                    // bỏ qua dữ liệu
                }
            } catch (IOException ignored) {
                // coi như đóng
            }
            h.shutdown();
        }, "stdin-watcher");
        watcher.setDaemon(true);
        watcher.start();
        h.done.await();
        System.exit(0);
    }
}
