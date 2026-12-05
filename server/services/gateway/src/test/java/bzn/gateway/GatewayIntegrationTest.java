package bzn.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import bzn.core.time.Clock;
import bzn.gateway.support.FakeRoom;
import bzn.gateway.support.FakeWallet;
import bzn.gateway.support.TestClient;
import bzn.gateway.support.TestKeys;
import bzn.protocol.client.v1alpha1.AuthResponse;
import bzn.protocol.client.v1alpha1.BalanceEvent;
import bzn.protocol.client.v1alpha1.BalancesGetRequest;
import bzn.protocol.client.v1alpha1.BalancesGetResponse;
import bzn.protocol.client.v1alpha1.Envelope;
import bzn.protocol.client.v1alpha1.ResumeResponse;
import bzn.protocol.client.v1alpha1.RoomSnapshotRequest;
import bzn.protocol.client.v1alpha1.RoomSnapshotResponse;
import bzn.protocol.client.v1alpha1.SystemOp;
import bzn.protocol.client.v1alpha1.WalletOp;
import bzn.protocol.common.v1alpha1.ErrorCode;
import bzn.testkit.containers.BznContainers;
import com.google.protobuf.ByteString;
import io.nats.client.Connection;
import io.nats.client.Nats;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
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
        GatewayConfig.Builder b = GatewayConfig.builder(natsUrl, keys.publicJwks());
        b.port = 0;
        b.gatewayId = "gw-" + IDS.incrementAndGet();
        b.requestTimeoutMs = 1500;
        b.resumeRetentionMs = 30_000;
        b.drainWaitMs = 2000;
        tweak.accept(b);
        Gateway g = Gateway.start(b.build(), Clock.system());
        gateways.add(g);
        return g;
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
