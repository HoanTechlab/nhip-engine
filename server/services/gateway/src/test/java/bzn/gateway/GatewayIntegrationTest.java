package bzn.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import bzn.core.time.Clock;
import bzn.gateway.support.FakeRoom;
import bzn.gateway.support.FakeWallet;
import bzn.gateway.support.TestClient;
import bzn.gateway.support.TestKeys;
import bzn.identity.IdentityHttpServer;
import bzn.identity.IdentityService;
import bzn.protocol.client.v1alpha1.AuthResponse;
import bzn.protocol.client.v1alpha1.BalanceEvent;
import bzn.protocol.client.v1alpha1.BalancesGetRequest;
import bzn.protocol.client.v1alpha1.BalancesGetResponse;
import bzn.protocol.client.v1alpha1.Envelope;
import bzn.protocol.client.v1alpha1.HelloRequest;
import bzn.protocol.client.v1alpha1.HelloResponse;
import bzn.protocol.client.v1alpha1.ResumeResponse;
import bzn.protocol.client.v1alpha1.RoomSnapshotRequest;
import bzn.protocol.client.v1alpha1.RoomSnapshotResponse;
import bzn.protocol.client.v1alpha1.SystemOp;
import bzn.protocol.client.v1alpha1.WalletOp;
import bzn.protocol.common.v1alpha1.ErrorCode;
import bzn.testkit.containers.BznContainers;
import com.google.protobuf.ByteString;
import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.gen.ECKeyGenerator;
import com.nimbusds.jose.util.JSONObjectUtils;
import io.nats.client.Connection;
import io.nats.client.Nats;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.postgresql.ds.PGSimpleDataSource;
import org.testcontainers.containers.GenericContainer;

/**
 * Test tích hợp gateway với NATS thật (container loopback) và phòng/ví giả. Gồm T-S2-2 (gateway chết, đổi gateway,
 * resume thất bại, đồng bộ lại) và các tính chất còn lại của S2.
 */
class GatewayIntegrationTest {

    private static final AtomicLong IDS = new AtomicLong(1000);

    private static GenericContainer<?> natsContainer;
    private static String natsUrl;
    private static Connection fixtureConn;
    private static FakeRoom room;
    private static FakeWallet wallet;
    private static TestKeys keys;

    private final List<Gateway> gateways = new ArrayList<>();
    private final List<TestClient> clients = new ArrayList<>();

    @BeforeAll
    static void startNats() throws Exception {
        natsContainer = BznContainers.nats();
        natsContainer.start();
        natsUrl = BznContainers.natsUrl(natsContainer);
        fixtureConn = Nats.connect(natsUrl);
        room = new FakeRoom(fixtureConn);
        wallet = new FakeWallet(fixtureConn);
        keys = new TestKeys("k-2026-12");
    }

    @AfterAll
    static void stopNats() throws Exception {
        try {
            if (fixtureConn != null) {
                fixtureConn.close();
            }
        } finally {
            natsContainer.stop();
        }
    }

    @AfterEach
    void cleanup() {
        clients.forEach(TestClient::close);
        gateways.forEach(Gateway::abort);
    }

    private Gateway gateway(Consumer<GatewayConfig.Builder> tweak) throws Exception {
        return gateway(tweak, Clock.system());
    }

    private Gateway gateway(Consumer<GatewayConfig.Builder> tweak, Clock clock) throws Exception {
        GatewayConfig.Builder b = GatewayConfig.builder(natsUrl, keys.publicJwks());
        b.port = 0;
        b.gatewayId = "gw-" + IDS.incrementAndGet();
        b.requestTimeoutMs = 1500;
        b.resumeRetentionMs = 30_000;
        b.drainWaitMs = 2000;
        tweak.accept(b);
        Gateway g = Gateway.start(b.build(), clock);
        gateways.add(g);
        return g;
    }

    @Test
    void negotiateOldAndNewClientsBeforeAuthentication() throws Exception {
        var g = gateway(b -> b.maxFrameBytes = 16384);
        for (var range : new int[][] {{0, 0, 1}, {1, 0, 1}, {1, 2, 2}, {2, 0, 2}, {1, 7, 2},
                {2, 1, 0}, {3, 4, 0}, {-1, 0, 0}}) {
            var c = client(g);
            var req = HelloRequest.newBuilder().setProtocolVersion(range[0]).setMaxProtocolVersion(range[1]).build();
            var reply = c.call(SystemOp.SYSTEM_OP_HELLO_VALUE, 0, req.toByteString());
            if (range[2] == 0) {
                assertThat(reply.getError().getCode()).isEqualTo(ErrorCode.ERROR_CODE_VERSION_UNSUPPORTED);
            } else {
                assertThat(reply.hasError()).isFalse();
                var selected = HelloResponse.parseFrom(reply.getBody());
                assertThat(selected.getProtocolVersion()).isEqualTo(range[2]);
                assertThat(selected.getMaxFrameBytes()).isEqualTo(16384);
            }
        }
    }

    private TestClient client(Gateway g) {
        TestClient c = TestClient.connect(g.port());
        clients.add(c);
        return c;
    }

    private static long newId() {
        return IDS.incrementAndGet();
    }

    /** HELLO + AUTH, rồi một lệnh qua NATS để chắc chắn gateway đã đăng ký sự kiện user trên NATS server. */
    private AuthResponse loginSynced(TestClient c, long user) {
        AuthResponse a = c.login(keys.token(user, 60_000));
        c.call(WalletOp.WALLET_OP_BALANCES_GET_VALUE, 0, BalancesGetRequest.getDefaultInstance().toByteString());
        return a;
    }

    private Envelope join(TestClient c, long roomId) {
        return c.call(SystemOp.SYSTEM_OP_ROOM_JOIN_VALUE, roomId, ByteString.EMPTY);
    }

    private static BalancesGetResponse balances(Envelope reply) throws Exception {
        return BalancesGetResponse.parseFrom(reply.getBody());
    }

    // ---------------------------------------------------------------- cơ bản

    @Test
    void picksATransportAndBindsLoopbackOnly() throws Exception {
        Gateway g = gateway(b -> { });
        assertThat(g.transportName()).isIn("IO_URING", "EPOLL", "NIO");
        // Port chỉ nghe trên 127.0.0.1: nối bằng địa chỉ loopback được.
        TestClient c = client(g);
        assertThat(c.hello().hasError()).isFalse();
        // Cấu hình bind ra mọi giao diện bị từ chối.
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class, () -> {
            GatewayConfig.Builder b = GatewayConfig.builder(natsUrl, keys.publicJwks());
            b.bindHost = "0.0.0.0";
            b.build();
        });
    }

    @Test
    void identityHttpKeyRotationAndDrainKeepPlayerInRooms(@TempDir Path dir) throws Exception {
        try (var pg = BznContainers.postgres(); var http = HttpClient.newHttpClient()) {
            pg.start();
            var ds = new PGSimpleDataSource();
            ds.setURL(pg.getJdbcUrl());
            ds.setUser(pg.getUsername());
            ds.setPassword(pg.getPassword());
            var otp = new ConcurrentHashMap<UUID, String>();
            byte[] otpKey = new byte[32];
            new SecureRandom().nextBytes(otpKey);
            var k1 = new ECKeyGenerator(Curve.P_256).keyID("identity-1").generate();
            var k2 = new ECKeyGenerator(Curve.P_256).keyID("identity-2").generate();
            Clock clock = Clock.system();
            var first = new IdentityService(ds, clock, (user, id, code) -> otp.put(id, code),
                    otpKey, new JWKSet(k1), k1.getKeyID(), TestKeys.ISSUER, TestKeys.AUDIENCE);
            var rotated = new IdentityService(ds, clock, (user, id, code) -> otp.put(id, code),
                    otpKey, new JWKSet(List.of(k1.toPublicJWK(), k2)), k2.getKeyID(), TestKeys.ISSUER, TestKeys.AUDIENCE);
            try (var oldHttp = new IdentityHttpServer(first, clock, 0, "https://example.test", true);
                 var newHttp = new IdentityHttpServer(rotated, clock, 0, "https://example.test", true)) {
                var publicKeys = getIdentity(http, oldHttp.port(), "/jwks");
                assertThat(getIdentity(http, oldHttp.port(), "/health").statusCode()).isEqualTo(200);
                assertThat(JWKSet.parse(publicKeys.body()).getKeyByKeyId(k1.getKeyID()).isPrivate()).isFalse();
                var signedUp = postIdentity(http, oldHttp.port(), "/register",
                        Map.of("username", "player-one", "password", "local-test-identity-password"), null, "https://example.test");
                assertThat(signedUp.statusCode()).isEqualTo(202);
                String challenge = (String) JSONObjectUtils.parse(signedUp.body()).get("challengeId");
                var verified = postIdentity(http, oldHttp.port(), "/verify",
                        Map.of("challengeId", challenge, "code", otp.get(UUID.fromString(challenge))), null, "https://example.test");
                assertThat(verified.statusCode()).isEqualTo(200);
                assertThat(verified.headers().firstValue("Set-Cookie").orElseThrow())
                        .contains("HttpOnly", "Secure", "SameSite=Strict", "Path=/identity");
                assertThat(JSONObjectUtils.parse(verified.body())).containsOnlyKeys("accessToken", "accessExpiresAtMs");
                String token = (String) JSONObjectUtils.parse(verified.body()).get("accessToken");
                String cookie = cookieFrom(verified);
                assertThat(postIdentity(http, oldHttp.port(), "/refresh", Map.of(), cookie, "https://other.test").statusCode())
                        .isEqualTo(403);

                Path file = dir.resolve("jwks.json");
                Files.writeString(file, publicKeys.body());
                var keysA = new JwksFile(file);
                var keysB = new JwksFile(file);
                Gateway g1 = identityGateway(keysA.initial());
                Gateway g2 = identityGateway(keysB.initial());
                TestClient c1 = client(g1);
                long player = c1.login(token).getUserId();
                long one = newId();
                long two = newId();
                assertThat(join(c1, one).hasError()).isFalse();
                assertThat(join(c1, two).hasError()).isFalse();
                Files.writeString(file, "{\"keys\":[]}");
                keysA.reload(g1);
                assertThat(c1.auth(token).getUserId()).isEqualTo(player);

                Files.writeString(file, getIdentity(http, newHttp.port(), "/jwks").body());
                keysA.reload(g1);
                keysB.reload(g2);
                var refreshed = postIdentity(http, newHttp.port(), "/refresh", Map.of(), cookie, "https://example.test");
                assertThat(refreshed.statusCode()).isEqualTo(200);
                String next = (String) JSONObjectUtils.parse(refreshed.body()).get("accessToken");
                assertThat(c1.auth(next).getUserId()).isEqualTo(player);
                g1.drain();
                assertThat(c1.nextEvent(2000).getOp()).isEqualTo(SystemOp.SYSTEM_OP_SERVER_DRAINING_VALUE);
                assertThat(c1.awaitClosed(3000)).isEqualTo(1001);
                TestClient c2 = client(g2);
                assertThat(c2.login(next).getUserId()).isEqualTo(player);
                for (long room : List.of(one, two)) {
                    assertThat(join(c2, room).hasError()).isFalse();
                    assertThat(c2.call(SystemOp.SYSTEM_OP_ROOM_SNAPSHOT_VALUE, room, ByteString.EMPTY).hasError()).isFalse();
                }
                assertThat(postIdentity(http, newHttp.port(), "/logout", Map.of(), cookieFrom(refreshed), "https://example.test")
                        .statusCode()).isEqualTo(204);
                assertThat(postIdentity(http, newHttp.port(), "/refresh", Map.of(), cookieFrom(refreshed), "https://example.test")
                        .statusCode()).isEqualTo(401);
            }
        }
    }

    private Gateway identityGateway(JWKSet jwks) throws Exception {
        GatewayConfig.Builder builder = GatewayConfig.builder(natsUrl, jwks);
        builder.port = 0;
        builder.ioThreads = 2;
        builder.gatewayId = "identity-" + newId();
        Gateway gateway = Gateway.start(builder.build(), Clock.system());
        gateways.add(gateway);
        return gateway;
    }

    private static HttpResponse<String> getIdentity(HttpClient client, int port, String path) throws Exception {
        return client.send(HttpRequest.newBuilder(identityUri(port, path)).timeout(Duration.ofSeconds(5)).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> postIdentity(HttpClient client, int port, String path, Map<String, Object> body,
                                                     String cookie, String origin) throws Exception {
        var request = HttpRequest.newBuilder(identityUri(port, path)).timeout(Duration.ofSeconds(5))
                .header("Origin", origin).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(JSONObjectUtils.toJSONString(body)));
        if (cookie != null) {
            request.header("Cookie", cookie);
        }
        return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static URI identityUri(int port, String path) {
        return URI.create("http://127.0.0.1:" + port + "/identity" + path);
    }

    private static String cookieFrom(HttpResponse<String> response) {
        return response.headers().firstValue("Set-Cookie").orElseThrow().split(";", 2)[0];
    }

    @Test
    void rejectsEverythingButHandshakeBeforeAuth() throws Exception {
        Gateway g = gateway(b -> { });
        TestClient c = client(g);
        Envelope r = c.call(2001, 5, ByteString.EMPTY);
        assertThat(r.getError().getCode()).isEqualTo(ErrorCode.ERROR_CODE_UNAUTHENTICATED);
        assertThat(c.awaitClosed(3000)).isNotNull();

        // PING được phép trước AUTH.
        TestClient c2 = client(g);
        Envelope pong = c2.call(SystemOp.SYSTEM_OP_PING_VALUE, 0, ByteString.EMPTY);
        assertThat(pong.getOp()).isEqualTo(SystemOp.SYSTEM_OP_PONG_VALUE);
    }

    @Test
    void rejectsBadJwts() throws Exception {
        Gateway g = gateway(b -> { });
        long now = System.currentTimeMillis();
        String[] bad = {
                keys.token(1, TestKeys.ISSUER, TestKeys.AUDIENCE, now - 60_000),
                keys.token(1, "someone-else", TestKeys.AUDIENCE, now + 60_000),
                keys.token(1, TestKeys.ISSUER, "other-service", now + 60_000),
                TestKeys.hmacToken(1),
                new TestKeys("k-2026-12").token(1, 60_000), // cùng kid nhưng khoá khác: chữ ký sai
                "not-a-jwt",
        };
        for (String token : bad) {
            TestClient c = client(g);
            c.hello();
            Envelope r = c.call(SystemOp.SYSTEM_OP_AUTH_VALUE, 0,
                    bzn.protocol.client.v1alpha1.AuthRequest.newBuilder().setAccessToken(token).build().toByteString());
            assertThat(r.getError().getCode()).as(token).isEqualTo(ErrorCode.ERROR_CODE_UNAUTHENTICATED);
            assertThat(c.awaitClosed(3000)).isNotNull();
        }
        assertThat(g.metrics().authFailures.sum()).isEqualTo(bad.length);
    }

    @Test
    void routesCommandsAndPassesIdentityHeaders() throws Exception {
        Gateway g = gateway(b -> { });
        long user = newId();
        long roomId = newId();
        String tp = "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01";
        TestClient c = TestClient.connect(g.port(), tp);
        clients.add(c);
        AuthResponse a = loginSynced(c, user);
        assertThat(join(c, roomId).hasError()).isFalse();

        Envelope r = c.call(FakeRoom.OP_ECHO, roomId, ByteString.copyFromUtf8("bet-1"));
        assertThat(r.getBody().toStringUtf8()).isEqualTo("bet-1");
        assertThat(r.getRoom()).isEqualTo(roomId);

        FakeRoom.Received got = room.received.stream().filter(x -> x.op() == FakeRoom.OP_ECHO && x.room() == roomId)
                .findFirst().orElseThrow();
        assertThat(got.user()).isEqualTo(Long.toString(user));
        assertThat(got.session()).isEqualTo(a.getSessionId());
        assertThat(got.traceparent()).isEqualTo(tp);

        // Lỗi nghiệp vụ của phòng đi nguyên vẹn về client.
        Envelope rej = c.call(FakeRoom.OP_REJECT, roomId, ByteString.EMPTY);
        assertThat(rej.getError().getCode()).isEqualTo(ErrorCode.ERROR_CODE_INSUFFICIENT_FUNDS);

        // Lệnh không gắn phòng bị từ chối.
        assertThat(c.call(FakeRoom.OP_ECHO, 0, ByteString.EMPTY).getError().getCode())
                .isEqualTo(ErrorCode.ERROR_CODE_INVALID_ARGUMENT);

        // Ảnh chụp phòng.
        Envelope snap = c.call(SystemOp.SYSTEM_OP_ROOM_SNAPSHOT_VALUE, roomId,
                RoomSnapshotRequest.getDefaultInstance().toByteString());
        assertThat(RoomSnapshotResponse.parseFrom(snap.getBody()).getRoomId()).isEqualTo(roomId);
        assertThat(g.metrics().total.count()).isPositive();
    }

    @Test
    void timeoutGivesOutcomeUnknownAndNoResponderGivesUnavailable() throws Exception {
        Gateway g = gateway(b -> b.requestTimeoutMs = 300);
        long user = newId();
        long roomId = newId();
        TestClient c = client(g);
        loginSynced(c, user);
        join(c, roomId);

        // Lệnh có thể đổi trạng thái, phòng không trả lời: kết quả chưa rõ (không được báo lỗi chắc chắn).
        Envelope r = c.call(FakeRoom.OP_SILENT, roomId, ByteString.EMPTY);
        assertThat(r.getError().getCode()).isEqualTo(ErrorCode.ERROR_CODE_OUTCOME_UNKNOWN);

        // Ví không có ai nhận: lệnh chắc chắn chưa chạy.
        wallet.pause();
        try {
            Envelope w = c.call(WalletOp.WALLET_OP_BALANCES_GET_VALUE, 0, ByteString.EMPTY);
            assertThat(w.getError().getCode()).isEqualTo(ErrorCode.ERROR_CODE_UNAVAILABLE);
            assertThat(w.getError().getRetryAfterMs()).isPositive();
        } finally {
            wallet.start();
        }
    }

    @Test
    void rateLimitsPerSession() throws Exception {
        Gateway g = gateway(b -> {
            b.rateBurst = 5;
            b.ratePerSecond = 2;
        });
        TestClient c = client(g);
        loginSynced(c, newId());
        int limited = 0;
        for (int i = 0; i < 30; i++) {
            Envelope r = c.call(SystemOp.SYSTEM_OP_PING_VALUE, 0, ByteString.EMPTY);
            if (r.hasError() && r.getError().getCode() == ErrorCode.ERROR_CODE_RATE_LIMITED) {
                assertThat(r.getError().getRetryAfterMs()).isPositive();
                limited++;
            }
        }
        assertThat(limited).isGreaterThan(15);
    }

    @Test
    void floodInterleavedWithRefillsIsClosed() throws Exception {
        // Đồng hồ đơn điệu tiến 20 µs mỗi lần đọc: cứ vài chục khung bị chặn lại có một token, khung đó qua được.
        // Trước đây khung hợp lệ xoá số đếm nên kết nối gửi tràn không bao giờ bị ngắt.
        var ticks = new AtomicLong();
        Clock stepping = new Clock() {
            @Override
            public long millis() {
                return Clock.system().millis();
            }

            @Override
            public long nanos() {
                return ticks.addAndGet(20_000);
            }
        };
        Gateway g = gateway(b -> {
            b.rateBurst = 4;
            b.ratePerSecond = 200;
        }, stepping);
        TestClient c = client(g);
        loginSynced(c, newId());
        Envelope ping = Envelope.newBuilder().setOp(SystemOp.SYSTEM_OP_PING_VALUE).setRid(1).build();
        try {
            for (int i = 0; i < 5_000; i++) {
                c.sendRaw(ping);
            }
        } catch (RuntimeException closedWhileSending) {
            // Gateway đã đóng kết nối giữa chừng.
        }
        assertThat(c.awaitClosed(10_000)).isEqualTo(1008);
        assertThat(g.metrics().rateAbuseClosed.sum()).isEqualTo(1);
    }

    @Test
    void connectionCapRejectsAfterHandshakeAndFreesSlotOnClose() throws Exception {
        Gateway g = gateway(b -> b.maxConnections = 2);
        TestClient first = client(g);
        first.hello();
        client(g).hello();
        TestClient extra = client(g);
        assertThat(extra.awaitClosed(5000)).isEqualTo(1013);
        assertThat(g.metrics().connectionsRejected.sum()).isEqualTo(1);

        first.drop();
        long deadline = System.nanoTime() + 5_000_000_000L;
        TestClient next = null;
        while (System.nanoTime() < deadline) {
            next = client(g);
            if (next.awaitClosed(300) == null) {
                break;
            }
        }
        assertThat(next).isNotNull();
        assertThat(loginSynced(next, newId()).getSessionId()).isNotEmpty();
    }

    @Test
    void sessionCapKeepsLiveDevicesAndEvictsDetachedSessions() throws Exception {
        Gateway g = gateway(b -> b.maxSessionsPerUser = 2);
        long user = newId();
        TestClient a = client(g);
        AuthResponse first = loginSynced(a, user);
        loginSynced(client(g), user);

        TestClient third = client(g);
        third.hello();
        Envelope rejected = third.call(SystemOp.SYSTEM_OP_AUTH_VALUE, 0,
                bzn.protocol.client.v1alpha1.AuthRequest.newBuilder().setAccessToken(keys.token(user, 60_000)).build()
                        .toByteString());
        assertThat(rejected.getError().getCode()).isEqualTo(ErrorCode.ERROR_CODE_RATE_LIMITED);
        assertThat(rejected.getError().getRetryAfterMs()).isPositive();
        assertThat(third.awaitClosed(3000)).isEqualTo(1013);
        assertThat(g.metrics().sessionsRejected.sum()).isEqualTo(1);

        // Phiên rớt mạng đang chờ nối lại nhường chỗ cho thiết bị mới.
        a.drop();
        long deadline = System.nanoTime() + 5_000_000_000L;
        while (g.registryForTest().get(first.getSessionId()).isAttached() && System.nanoTime() < deadline) {
            Thread.sleep(20);
        }
        loginSynced(client(g), user);
        assertThat(g.registryForTest().get(first.getSessionId())).isNull();
        assertThat(g.sessionCount()).isEqualTo(2);
        TestClient late = client(g);
        late.hello();
        Envelope resume = late.resume(first.getSessionId(), first.getResumeToken(), 0);
        assertThat(resume.getError().getCode()).isEqualTo(ErrorCode.ERROR_CODE_RESUME_FAILED);
    }

    @Test
    void idleClientIsDisconnected() throws Exception {
        Gateway g = gateway(b -> b.idleTimeoutMs = 400);
        TestClient c = client(g);
        loginSynced(c, newId());
        assertThat(c.awaitClosed(5000)).isNotNull();
        assertThat(g.metrics().idleClosed.sum()).isPositive();
    }

    // ---------------------------------------------------------------- sự kiện

    @Test
    void oneRoomSubscriptionPerGatewayFansOutToAllSessionsWithPerSessionSeq() throws Exception {
        Gateway g = gateway(b -> { });
        long roomId = newId();
        TestClient c1 = client(g);
        TestClient c2 = client(g);
        loginSynced(c1, newId());
        loginSynced(c2, newId());
        join(c1, roomId);
        join(c2, roomId);
        assertThat(g.roomSubscriptions()).isEqualTo(1);

        for (int i = 1; i <= 3; i++) {
            room.publishEvent(roomId, ByteString.copyFromUtf8("e" + i));
        }
        for (TestClient c : List.of(c1, c2)) {
            for (int i = 1; i <= 3; i++) {
                Envelope e = c.nextEvent(3000);
                assertThat(e).isNotNull();
                assertThat(e.getSeq()).isEqualTo(i);
                assertThat(e.getBody().toStringUtf8()).isEqualTo("e" + i);
                assertThat(e.getRoom()).isEqualTo(roomId);
            }
        }
        // Rời phòng: không còn ai nghe thì gỡ subscription.
        c1.call(SystemOp.SYSTEM_OP_ROOM_LEAVE_VALUE, roomId, ByteString.EMPTY);
        c2.call(SystemOp.SYSTEM_OP_ROOM_LEAVE_VALUE, roomId, ByteString.EMPTY);
        assertThat(g.roomSubscriptions()).isZero();
    }

    @Test
    void balanceEventsReachEveryDeviceOfTheUser() throws Exception {
        Gateway g = gateway(b -> { });
        long user = newId();
        TestClient c1 = client(g);
        TestClient c2 = client(g);
        loginSynced(c1, user);
        loginSynced(c2, user);
        assertThat(g.userSubscriptions()).isEqualTo(1);
        wallet.set(user, 700);
        for (TestClient c : List.of(c1, c2)) {
            Envelope e = c.nextEvent(3000);
            assertThat(e.getOp()).isEqualTo(WalletOp.WALLET_OP_BALANCE_EVENT_VALUE);
            assertThat(BalanceEvent.parseFrom(e.getBody()).getBalance().getAmount()).isEqualTo(700);
        }
    }

    // ---------------------------------------------------------------- resume

    @Test
    void resumeOnSameGatewayReplaysExactlyTheMissedEvents() throws Exception {
        Gateway g = gateway(b -> { });
        long user = newId();
        long roomId = newId();
        TestClient c1 = client(g);
        AuthResponse a = loginSynced(c1, user);
        join(c1, roomId);
        for (int i = 1; i <= 3; i++) {
            room.publishEvent(roomId, ByteString.copyFromUtf8("seen-" + i));
        }
        long lastSeen = 0;
        for (int i = 1; i <= 3; i++) {
            lastSeen = c1.nextEvent(3000).getSeq();
        }
        assertThat(lastSeen).isEqualTo(3);

        c1.drop(); // rớt mạng ngắn
        for (int i = 1; i <= 3; i++) {
            room.publishEvent(roomId, ByteString.copyFromUtf8("missed-" + i));
        }
        wallet.set(user, 4242);

        TestClient c2 = client(g);
        c2.hello();
        Envelope r = c2.resume(a.getSessionId(), a.getResumeToken(), lastSeen);
        assertThat(r.hasError()).as(r.getError().getMessage()).isFalse();
        assertThat(ResumeResponse.parseFrom(r.getBody()).getNextSeq()).isEqualTo(8);

        // Đúng 4 sự kiện lỡ (3 của phòng + 1 số dư), seq 4..7 liên tục, không phát lại 1..3.
        List<Envelope> replay = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            replay.add(c2.nextEvent(3000));
        }
        assertThat(replay).doesNotContainNull();
        assertThat(replay.stream().map(Envelope::getSeq).toList()).containsExactly(4L, 5L, 6L, 7L);
        assertThat(replay.stream().filter(e -> e.getOp() == FakeRoom.OP_EVENT)
                .map(e -> e.getBody().toStringUtf8()).toList()).containsExactly("missed-1", "missed-2", "missed-3");
        assertThat(replay.stream().filter(e -> e.getOp() == WalletOp.WALLET_OP_BALANCE_EVENT_VALUE).count())
                .isEqualTo(1);
        assertThat(c2.nextEvent(300)).isNull();

        // Sau resume, sự kiện mới tiếp tục seq 8, không trùng.
        room.publishEvent(roomId, ByteString.copyFromUtf8("live"));
        Envelope live = c2.nextEvent(3000);
        assertThat(live.getSeq()).isEqualTo(8);
        assertThat(live.getBody().toStringUtf8()).isEqualTo("live");
        assertThat(g.metrics().resumesOk.sum()).isEqualTo(1);
    }

    @Test
    void resumeFailsOnWrongTokenUnknownSessionOrOverflowedBuffer() throws Exception {
        Gateway g = gateway(b -> b.resumeBufferEvents = 4);
        long user = newId();
        long roomId = newId();
        TestClient c1 = client(g);
        AuthResponse a = loginSynced(c1, user);
        join(c1, roomId);
        room.publishEvent(roomId, ByteString.copyFromUtf8("x"));
        assertThat(c1.nextEvent(3000).getSeq()).isEqualTo(1);
        c1.drop();

        TestClient c2 = client(g);
        c2.hello();
        assertThat(c2.resume(a.getSessionId(), "wrong-token", 1).getError().getCode())
                .isEqualTo(ErrorCode.ERROR_CODE_RESUME_FAILED);
        assertThat(c2.resume("no-such-session", a.getResumeToken(), 1).getError().getCode())
                .isEqualTo(ErrorCode.ERROR_CODE_RESUME_FAILED);
        // last_seq vượt seq của server cũng là lỗi.
        assertThat(c2.resume(a.getSessionId(), a.getResumeToken(), 99).getError().getCode())
                .isEqualTo(ErrorCode.ERROR_CODE_RESUME_FAILED);

        // Lỡ 10 sự kiện nhưng bộ đệm chỉ giữ 4: không phát lại được.
        for (int i = 0; i < 10; i++) {
            room.publishEvent(roomId, ByteString.copyFromUtf8("m" + i));
        }
        waitUntil(() -> sessionLastSeq(g, a.getSessionId()) == 11);
        Envelope r = c2.resume(a.getSessionId(), a.getResumeToken(), 1);
        assertThat(r.getError().getCode()).isEqualTo(ErrorCode.ERROR_CODE_RESUME_FAILED);
        // Nhưng nếu chỉ lỡ trong phạm vi bộ đệm (last_seq = 7 của 11) thì được.
        Envelope ok = c2.resume(a.getSessionId(), a.getResumeToken(), 7);
        assertThat(ok.hasError()).isFalse();
        for (long s = 8; s <= 11; s++) {
            assertThat(c2.nextEvent(3000).getSeq()).isEqualTo(s);
        }
    }

    private static long sessionLastSeq(Gateway g, String id) {
        var s = g.registryForTest().get(id);
        return s == null ? -1 : s.lastSeq();
    }

    // ---------------------------------------------------------------- T-S2-2

    @Test
    void ts22_gatewayDiesClientMovesResumeFailsThenResyncGivesLatestBalanceAndSnapshot() throws Exception {
        Gateway a = gateway(b -> b.gatewayId = "gw-A");
        Gateway b = gateway(x -> x.gatewayId = "gw-B");
        long user = newId();
        long roomId = newId();

        wallet.setSilently(user, 1_000);
        room.publishEvent(roomId, ByteString.copyFromUtf8("round-1"));

        // 1. Client đăng nhập ở A, vào phòng, nhận sự kiện.
        TestClient c1 = client(a);
        AuthResponse auth = loginSynced(c1, user);
        assertThat(join(c1, roomId).hasError()).isFalse();
        wallet.set(user, 1_500);
        room.publishEvent(roomId, ByteString.copyFromUtf8("round-2"));
        List<Envelope> before = new ArrayList<>();
        before.add(c1.nextEvent(3000));
        before.add(c1.nextEvent(3000));
        assertThat(before).doesNotContainNull();
        long lastSeq = before.stream().mapToLong(Envelope::getSeq).max().orElseThrow();
        assertThat(lastSeq).isEqualTo(2);

        // 2. Giết A (không báo, không đóng êm). Trong lúc mất kết nối: một số dư đổi có phát sự kiện (mất vì không
        //    ai nghe) và một lần đổi nữa không có sự kiện nào; phòng cũng tiến thêm hai nhịp.
        a.abort();
        assertThat(c1.awaitClosed(5000)).isNotNull();
        wallet.set(user, 2_500);
        wallet.setSilently(user, 2_750);
        room.publishEvent(roomId, ByteString.copyFromUtf8("round-3"));
        long latestRoomVersion = room.publishEvent(roomId, ByteString.copyFromUtf8("round-4"));

        // 3. Client nối sang B và thử resume: B không biết phiên → RESUME_FAILED.
        TestClient c2 = client(b);
        c2.hello();
        Envelope resume = c2.resume(auth.getSessionId(), auth.getResumeToken(), lastSeq);
        assertThat(resume.getError().getCode()).isEqualTo(ErrorCode.ERROR_CODE_RESUME_FAILED);

        // 4. Đồng bộ lại ngay trên kết nối đó: AUTH, vào lại phòng, lấy ảnh chụp, lấy lại số dư.
        AuthResponse auth2 = loginAfterHello(c2, user);
        assertThat(auth2.getSessionId()).isNotEqualTo(auth.getSessionId());
        assertThat(join(c2, roomId).hasError()).isFalse();
        Envelope snap = c2.call(SystemOp.SYSTEM_OP_ROOM_SNAPSHOT_VALUE, roomId,
                RoomSnapshotRequest.getDefaultInstance().toByteString());
        assertThat(RoomSnapshotResponse.parseFrom(snap.getBody()).getVersion()).isEqualTo(latestRoomVersion);
        Envelope bal = c2.call(WalletOp.WALLET_OP_BALANCES_GET_VALUE, 0,
                BalancesGetRequest.getDefaultInstance().toByteString());
        BalancesGetResponse balances = balances(bal);
        assertThat(balances.getBalancesCount()).isEqualTo(1);
        // Số dư mới nhất, kể cả lần đổi không có sự kiện.
        assertThat(balances.getBalances(0).getAmount()).isEqualTo(2_750);
        assertThat(balances.getBalances(0).getVersion()).isEqualTo(4);

        // Không có sự kiện nào bị phát lại từ phiên cũ; sự kiện mới đi tiếp từ seq 1 của phiên mới.
        assertThat(c2.nextEvent(300)).isNull();
        wallet.set(user, 3_000);
        Envelope live = c2.nextEvent(3000);
        assertThat(live.getSeq()).isEqualTo(1);
        assertThat(BalanceEvent.parseFrom(live.getBody()).getBalance().getAmount()).isEqualTo(3_000);
        assertThat(b.metrics().resumesFailed.sum()).isEqualTo(1);
    }

    private AuthResponse loginAfterHello(TestClient c, long user) {
        return c.auth(keys.token(user, 60_000));
    }

    // ---------------------------------------------------------------- rút êm, backpressure

    @Test
    void drainSendsServerDrainingToEverySessionThenCloses() throws Exception {
        Gateway g = gateway(b -> { });
        TestClient c1 = client(g);
        TestClient c2 = client(g);
        loginSynced(c1, newId());
        loginSynced(c2, newId());
        g.close();
        for (TestClient c : List.of(c1, c2)) {
            Envelope e = c.nextEvent(3000);
            assertThat(e).isNotNull();
            assertThat(e.getOp()).isEqualTo(SystemOp.SYSTEM_OP_SERVER_DRAINING_VALUE);
            assertThat(e.getError().getCode()).isEqualTo(ErrorCode.ERROR_CODE_SERVER_DRAINING);
            assertThat(c.awaitClosed(3000)).isNotNull();
        }
    }

    @Test
    void slowReaderIsDisconnectedAndDoesNotAffectOthers() throws Exception {
        Gateway g = gateway(b -> {
            b.writeLowWatermark = 8 * 1024;
            b.writeHighWatermark = 32 * 1024;
            b.slowClientGraceMs = 300;
            b.maxPendingWriteBytes = 512 * 1024;
            b.resumeBufferEvents = 8;
        });
        long roomId = newId();
        TestClient slow = TestClient.connectNeverReading(g.port());
        clients.add(slow);
        // Client không cấp demand nên không đọc được phản hồi; dùng khung thô và bỏ qua phản hồi.
        TestClient fast = client(g);
        loginSynced(fast, newId());
        join(fast, roomId);

        slow.sendRaw(Envelope.newBuilder().setOp(SystemOp.SYSTEM_OP_HELLO_VALUE).setRid(1).build());
        slow.sendRaw(Envelope.newBuilder().setOp(SystemOp.SYSTEM_OP_AUTH_VALUE).setRid(2)
                .setBody(bzn.protocol.client.v1alpha1.AuthRequest.newBuilder()
                        .setAccessToken(keys.token(newId(), 60_000)).build().toByteString()).build());
        slow.sendRaw(Envelope.newBuilder().setOp(SystemOp.SYSTEM_OP_ROOM_JOIN_VALUE).setRid(3).setRoom(roomId).build());
        waitUntil(() -> g.sessionCount() == 2 && g.roomSubscriptions() == 1
                && g.registryForTest().all().stream().allMatch(s -> s.rooms().contains(roomId)));

        ByteString big = ByteString.copyFrom(new byte[48 * 1024]);
        for (int i = 0; i < 600 && g.metrics().slowClientsClosed.sum() == 0; i++) {
            room.publishEvent(roomId, big);
            if (i % 20 == 0) {
                Thread.sleep(20);
            }
        }
        waitUntil(() -> g.metrics().slowClientsClosed.sum() >= 1);
        // Client nhanh vẫn nhận bình thường.
        Envelope last = null;
        for (int i = 0; i < 5 && last == null; i++) {
            last = fast.nextEvent(1000);
        }
        assertThat(last).isNotNull();
    }

    private static void waitUntil(java.util.function.BooleanSupplier cond) throws InterruptedException {
        long end = System.nanoTime() + 10_000_000_000L;
        while (!cond.getAsBoolean()) {
            if (System.nanoTime() > end) {
                throw new AssertionError("điều kiện không đạt sau 10 giây");
            }
            Thread.sleep(20);
        }
    }
}
