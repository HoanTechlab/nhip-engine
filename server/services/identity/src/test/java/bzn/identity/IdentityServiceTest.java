package bzn.identity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import bzn.cell.PlayerWalletRoutes;
import bzn.core.id.Uuid7Generator;
import bzn.core.time.Clock;
import bzn.wallet.WalletSchema;
import bzn.wallet.api.AccountIds;
import bzn.wallet.api.WalletRequest;
import bzn.wallet.api.WalletStatus;
import bzn.wallet.pg.PgWalletService;
import io.nats.client.Nats;
import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.gen.ECKeyGenerator;
import com.nimbusds.jwt.SignedJWT;
import bzn.testkit.containers.BznContainers;
import java.security.SecureRandom;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;
import org.testcontainers.postgresql.PostgreSQLContainer;

class IdentityServiceTest {

    private static final PostgreSQLContainer PG = BznContainers.postgres()
            .withCommand("postgres", "-c", "fsync=on", "-c", "synchronous_commit=on");
    private static final byte[] OTP_KEY = new byte[32];
    private static PGSimpleDataSource ds;
    private static JWKSet keys;

    private static final String PASSWORD = "password-for-local-identity-test";
    private final AtomicLong time = new AtomicLong(Clock.system().millis());
    private final Map<UUID, String> codes = new ConcurrentHashMap<>();

    @BeforeAll
    static void database() throws Exception {
        PG.start();
        ds = new PGSimpleDataSource();
        ds.setURL(PG.getJdbcUrl());
        ds.setUser(PG.getUsername());
        ds.setPassword(PG.getPassword());
        keys = new JWKSet(new ECKeyGenerator(Curve.P_256).keyID("test").generate());
        new SecureRandom().nextBytes(OTP_KEY);
    }

    @AfterAll
    static void stopDatabase() {
        PG.stop();
    }

    @Test
    void guestsUseDedicatedIdsAcrossIssuersAndNeverOpenWallet() throws Exception {
        var identity = new IdentityService(ds, time::get, (user, id, code) -> {
            throw new AssertionError("OTP");
        }, OTP_KEY, keys, "test", IdentityService.ISSUER, IdentityService.AUDIENCE, id -> {
            throw new AssertionError("wallet");
        });
        var guest = identity.guest();
        var jwt = SignedJWT.parse(guest.accessToken());
        var user = Long.parseLong(jwt.getJWTClaimsSet().getSubject());
        assertThat(bzn.core.id.GuestIds.isGuest(user)).isTrue();
        assertThat(guest.accessExpiresAtMs() - time.get()).isEqualTo(3_600_000);
        assertThat(guest.toString()).doesNotContain(guest.accessToken());
        var other = SignedJWT.parse(service().guest().accessToken());
        assertThat(other.getJWTClaimsSet().getSubject()).isNotEqualTo(Long.toString(user));
    }

    private IdentityService service() {
        return new IdentityService(ds, time::get, (user, id, code) -> codes.put(id, code), OTP_KEY, keys, "test",
                IdentityService.ISSUER, IdentityService.AUDIENCE);
    }

    @Test
    void lobbyLoginAndRefreshUseTheRegisteredIdAcrossSessions() throws Exception {
        var identity = service();
        var registered = identity.registerWithPassword("Mai_88", PASSWORD, "  Mai Anh ");
        var profile = registered.account();
        assertThat(profile.username()).isEqualTo("mai_88");
        assertThat(profile.nickname()).isEqualTo("Mai Anh");
        assertThat(bzn.core.id.GuestIds.isGuest(Long.parseLong(profile.userId()))).isFalse();
        assertThat(SignedJWT.parse(registered.accessToken()).getJWTClaimsSet().getSubject()).isEqualTo(profile.userId());
        assertThat(identity.currentProfile(registered.refreshToken())).isEqualTo(profile);
        rejects(IdentityService.Error.ACCOUNT_EXISTS, () -> identity.registerWithPassword("mai_88", PASSWORD, ""));
        rejects(IdentityService.Error.INVALID_CREDENTIALS, () -> identity.login("mai_88", PASSWORD));
        rejects(IdentityService.Error.INVALID_REFRESH, () -> identity.refresh(registered.refreshToken()));
        var rotated = identity.refresh(registered.refreshToken(), true);
        assertThat(rotated.account()).isEqualTo(profile);
        assertThat(identity.currentProfile(registered.refreshToken())).isNull();
        var second = service().loginWithPassword("MAI_88", PASSWORD);
        assertThat(second.account()).isEqualTo(profile);
        identity.logout(rotated.refreshToken());
        assertThat(identity.currentProfile(rotated.refreshToken())).isNull();
        assertThat(identity.currentProfile(second.refreshToken())).isEqualTo(profile);
        rejects(IdentityService.Error.INVALID_REFRESH, () -> identity.refresh(rotated.refreshToken(), true));
        time.addAndGet(IdentityService.SESSION_TTL);
        assertThat(identity.currentProfile(second.refreshToken())).isNull();
    }

    @Test
    void passwordLoginIsIsolatedFromOtpAndRateLimitedAcrossProcesses() {
        var identity = service();
        var attempt = identity.register("with.otp", PASSWORD);
        rejects(IdentityService.Error.INVALID_CREDENTIALS, () -> identity.loginWithPassword("with.otp", PASSWORD));
        var otp = identity.verify(attempt.challengeId(), codes.get(attempt.challengeId()));
        rejects(IdentityService.Error.INVALID_REFRESH, () -> identity.refresh(otp.refreshToken(), true));
        assertThat(identity.currentProfile(otp.refreshToken())).isNull();
        assertThat(identity.refresh(otp.refreshToken()).account()).isNull();
        rejects(IdentityService.Error.INVALID_INPUT, () -> identity.registerWithPassword("abc", "short", ""));
        rejects(IdentityService.Error.INVALID_INPUT, () -> identity.registerWithPassword("abc", PASSWORD, "a\nb"));
        var profile = identity.registerWithPassword("happy", PASSWORD, "").account();
        assertThat(profile.nickname()).isEqualTo("happy");
        for (int i = 0; i < 6; i++)
            rejects(IdentityService.Error.INVALID_CREDENTIALS, () -> identity.loginWithPassword("happy", PASSWORD + "x"));
        var restarted = service();
        rejects(IdentityService.Error.LOGIN_THROTTLED, () -> restarted.loginWithPassword("happy", PASSWORD));
        time.addAndGet(60_001);
        assertThat(restarted.loginWithPassword("happy", PASSWORD).account()).isEqualTo(profile);
    }

    @Test
    void credentialsAreSaltedAndOtpExpiresOrIsConsumedAcrossRestart() throws Exception {
        var identity = service();
        var signup = identity.register("Alice", PASSWORD);
        identity.register("Alice.Other", PASSWORD);
        try (var conn = ds.getConnection();
                var query = conn.prepareStatement("SELECT password_hash FROM identity_account WHERE username LIKE 'alice%'");
                var rows = query.executeQuery()) {
            assertThat(rows.next()).isTrue();
            String first = rows.getString(1);
            assertThat(rows.next()).isTrue();
            assertThat(first).startsWith("$argon2id$v=19$m=19456,t=2,p=1$").doesNotContain(PASSWORD).isNotEqualTo(rows.getString(1));
        }
        rejects(IdentityService.Error.ACCOUNT_EXISTS, () -> identity.register("ALICE", PASSWORD));
        rejects(IdentityService.Error.INVALID_CREDENTIALS, () -> identity.login("ALICE", PASSWORD + "-wrong"));
        rejects(IdentityService.Error.OTP_THROTTLED, () -> identity.login("ALICE", PASSWORD));

        time.addAndGet(IdentityService.OTP_TTL);
        rejects(IdentityService.Error.INVALID_OTP, () -> identity.verify(signup.challengeId(), codes.get(signup.challengeId())));
        var login = identity.login("ALICE", PASSWORD);
        var secondProcess = service();
        var grant = secondProcess.verify(login.challengeId(), codes.get(login.challengeId()));
        rejects(IdentityService.Error.INVALID_OTP, () -> identity.verify(login.challengeId(), codes.get(login.challengeId())));

        var jwt = SignedJWT.parse(grant.accessToken());
        assertThat(jwt.getHeader().getKeyID()).isEqualTo("test");
        assertThat(jwt.getJWTClaimsSet().getAudience()).containsExactly(IdentityService.AUDIENCE);
        assertThat(jwt.getJWTClaimsSet().getExpirationTime().getTime()).isEqualTo(grant.accessExpiresAtMs());
        assertThat(grant.accessExpiresAtMs()).isBetween(time.get() + IdentityService.ACCESS_TTL - 999,
                time.get() + IdentityService.ACCESS_TTL);
        assertThat(jwt.getJWTClaimsSet().getSubject()).matches("[1-9][0-9]*");
        assertThat(grant.toString()).doesNotContain(grant.accessToken(), grant.refreshToken());
    }

    @Test
    void blocksOtpAfterFiveAttemptsAndReplacesOldChallenge() {
        var identity = service();
        var first = identity.register("bob", PASSWORD);
        String valid = codes.get(first.challengeId());
        String wrong = "000000".equals(valid) ? "111111" : "000000";
        for (int i = 0; i < 5; i++) {
            rejects(IdentityService.Error.INVALID_OTP, () -> identity.verify(first.challengeId(), wrong));
        }
        rejects(IdentityService.Error.INVALID_OTP, () -> identity.verify(first.challengeId(), valid));
        time.addAndGet(IdentityService.OTP_COOLDOWN);
        var second = identity.login("bob", PASSWORD);
        rejects(IdentityService.Error.INVALID_OTP, () -> identity.verify(first.challengeId(), valid));
        assertThat(identity.verify(second.challengeId(), codes.get(second.challengeId())).accessToken()).isNotEmpty();
    }

    @Test
    @SuppressWarnings("try")
    void opensVinAndXuAcrossNatsBeforeGrantEvenIfFirstResponseIsLost() throws Exception {
        try (var pg = BznContainers.postgres(); var bus = BznContainers.nats()) {
            pg.start();
            bus.start();
            var wallets = new PGSimpleDataSource();
            wallets.setURL(pg.getJdbcUrl());
            wallets.setUser(pg.getUsername());
            wallets.setPassword(pg.getPassword());
            WalletSchema.migrate(wallets);
            var nats = Nats.connect(BznContainers.natsUrl(bus));
            try (var wallet = new PgWalletService(wallets, PgWalletService.Config.defaults("id").withLanes(1),
                    Clock.system(), null).start(); var routes = new PlayerWalletRoutes(nats, "test", wallet)) {
                nats.flush(java.time.Duration.ofSeconds(3));
                var client = new PlayerWalletClient(nats, "test");
                var attempts = new AtomicLong();
                var identity = new IdentityService(ds, time::get, (user, id, code) -> codes.put(id, code),
                        OTP_KEY, keys, "test", IdentityService.ISSUER, IdentityService.AUDIENCE, user -> {
                            client.accept(user);
                            if (attempts.incrementAndGet() == 1) {
                                throw new IllegalStateException("Mất phản hồi mở ví");
                            }
                        });
                var signup = identity.register("dora.wallet", PASSWORD);
                UUID id = signup.challengeId();
                assertThatThrownBy(() -> identity.verify(id, codes.get(id))).isInstanceOf(IllegalStateException.class);
                var grant = identity.verify(id, codes.get(id));
                long user = Long.parseLong(SignedJWT.parse(grant.accessToken()).getJWTClaimsSet().getSubject());
                var balances = wallet.balances(user).get();
                assertThat(balances).extracting(b -> b.currency()).containsExactly(1, 2);
                assertThat(balances).allMatch(b -> b.available() == 0 && b.held() == 0);
                assertThat(identity.refresh(grant.refreshToken()).accessToken()).isNotEmpty();
                assertThat(wallet.balances(user).get()).isEqualTo(balances);
                assertThat(attempts.get()).isEqualTo(3);

                var playerAccount = identity.registerWithPassword("mai.wallet", PASSWORD, "Mai");
                long sharedId = Long.parseLong(playerAccount.account().userId());
                assertThat(sharedId).isNotEqualTo(user);
                // Tạo bút toán đối ứng trong CSDL thử, không cần game hay phòng nào.
                try (var c = wallets.getConnection();
                     var q = c.prepareStatement("SELECT bzn_wallet_open_aggregate(?,1,1,true)")) {
                    q.setInt(1, AccountIds.EXTERNAL);
                    q.execute();
                }
                var credit = new WalletRequest.Credit(Uuid7Generator.system().next(), sharedId, 1,
                        AccountIds.external(1, 1), 137);
                assertThat(wallet.submit(credit).get().status()).isEqualTo(WalletStatus.OK);
                var shared = wallet.balances(sharedId).get();
                assertThat(shared).extracting(b -> b.currency()).containsExactly(1, 2);
                assertThat(shared).extracting(b -> b.available()).containsExactly(137L, 0L);
                var samePlayer = identity.loginWithPassword("MAI.wallet", PASSWORD);
                assertThat(SignedJWT.parse(samePlayer.accessToken()).getJWTClaimsSet().getSubject())
                        .isEqualTo(Long.toString(sharedId));
                assertThat(identity.refresh(samePlayer.refreshToken(), true).account()).isEqualTo(playerAccount.account());
                assertThat(wallet.balances(sharedId).get()).isEqualTo(shared);
                assertThat(wallet.balances(user).get()).isEqualTo(balances);
                rejects(IdentityService.Error.INVALID_OTP, () -> identity.verify(id, codes.get(id)));
            } finally {
                nats.close();
            }
        }
    }

    @Test
    void concurrentReuseRevokesOnlyThisSessionAndRotationSurvivesRestart() throws Exception {
        var identity = service();
        var signup = identity.register("charlie", PASSWORD);
        var seed = identity.verify(signup.challengeId(), codes.get(signup.challengeId()));
        time.addAndGet(IdentityService.OTP_COOLDOWN);
        var login = identity.login("charlie", PASSWORD);
        var other = identity.verify(login.challengeId(), codes.get(login.challengeId()));
        var nextProcess = service();
        var rotation = nextProcess.refresh(seed.refreshToken());
        assertThat(rotation.refreshToken()).isNotEqualTo(seed.refreshToken());
        assertThat(rotation.refreshExpiresAtMs()).isEqualTo(seed.refreshExpiresAtMs());

        var start = new CyclicBarrier(2);
        Callable<Object> a = () -> rotateAtSameTime(start, identity, rotation);
        Callable<Object> b = () -> rotateAtSameTime(start, nextProcess, rotation);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var results = executor.invokeAll(List.of(a, b));
            var outcomes = List.of(results.get(0).get(), results.get(1).get());
            assertThat(outcomes).contains(IdentityService.Error.INVALID_REFRESH);
            var winner = outcomes.stream().filter(IdentityService.Grant.class::isInstance).findFirst().orElseThrow();
            rejects(IdentityService.Error.INVALID_REFRESH,
                    () -> service().refresh(((IdentityService.Grant) winner).refreshToken()));
        }

        var latest = nextProcess.refresh(other.refreshToken());
        identity.logout(latest.refreshToken());
        identity.logout(latest.refreshToken());
        rejects(IdentityService.Error.INVALID_REFRESH, () -> nextProcess.refresh(latest.refreshToken()));
    }

    @Test
    void sessionDeadlineIsFixedAndExpiredTokensCanBePurged() {
        var identity = service();
        var signup = identity.register("delta", PASSWORD);
        var seed = identity.verify(signup.challengeId(), codes.get(signup.challengeId()));
        time.set(seed.refreshExpiresAtMs() - 10_000);
        var grant = identity.refresh(seed.refreshToken());
        assertThat(grant.accessExpiresAtMs()).isLessThanOrEqualTo(seed.refreshExpiresAtMs());
        time.set(seed.refreshExpiresAtMs());
        rejects(IdentityService.Error.INVALID_REFRESH, () -> identity.refresh(grant.refreshToken()));
        assertThat(identity.purgeExpired()).isPositive();
    }

    private static Object rotateAtSameTime(CyclicBarrier start, IdentityService service, IdentityService.Grant grant)
            throws Exception {
        start.await(5, TimeUnit.SECONDS);
        try {
            return service.refresh(grant.refreshToken());
        } catch (IdentityService.Rejected rejected) {
            return rejected.reason();
        }
    }

    private static OAuthProvider provider(String id) {
        return new OAuthProvider() {
            public String clientId() { return id; }
            public String authorize(String state, String browser) { return state; }
            public String subject(String code, String browser) { return code; }
        };
    }

    @Test
    void signupWithProviderNeedsNoPasswordAndProofCannotBeReplayed() throws Exception {
        var service = service();
        var flow = service.oauth(Map.of("google", provider("g"), "facebook", provider("f")));
        var req = flow.start("google", false, null, "");
        assertThatThrownBy(() -> flow.callback("google", req.browser(), "a".repeat(43), "one"))
                .isInstanceOf(IdentityService.Rejected.class);
        assertThatThrownBy(() -> flow.callback("facebook", req.browser(), req.url(), "one"))
                .isInstanceOf(IdentityService.Rejected.class);
        assertThatThrownBy(() -> flow.callback("google", "b".repeat(43), req.url(), "one"))
                .isInstanceOf(IdentityService.Rejected.class);
        var proof = flow.callback("google", req.browser(), req.url(), "one");
        assertThatThrownBy(() -> flow.callback("google", req.browser(), req.url(), "one"))
                .isInstanceOf(IdentityService.Rejected.class);
        assertThat(flow.finish(proof, null, false, "").grant()).isNull();
        var first = flow.finish(proof, null, true, "Mây").grant();
        assertThat(first.account().nickname()).isEqualTo("Mây");
        rejects(IdentityService.Error.OAUTH_EXPIRED, () -> flow.finish(proof, null, true, "Mây"));
        var status = service.players.status(first.refreshToken());
        assertThat(status.hasPassword()).isFalse();
        assertThat(status.linked()).containsExactly("google");
        rejects(IdentityService.Error.PASSWORD_REQUIRED,
                () -> service.players.unlink(first.refreshToken(), "google", ""));
        time.addAndGet(301_000);
        rejects(IdentityService.Error.RECENT_LOGIN_REQUIRED,
                () -> service.players.password(first.refreshToken(), "", PASSWORD));
        var second = flow.start("google", false, null, "");
        var ticket = flow.callback("google", second.browser(), second.url(), "one");
        var again = flow.finish(ticket, null, false, "").grant();
        assertThat(again.account()).isEqualTo(first.account());
        var local = service.players.password(again.refreshToken(), "", PASSWORD);
        assertThat(service.currentProfile(first.refreshToken())).isNull();
        assertThat(service.loginWithPassword(first.account().username(), PASSWORD).account()).isEqualTo(first.account());
        assertThat(local.account()).isEqualTo(first.account());
        var fb = flow.start("facebook", false, null, "");
        var fbTicket = flow.callback("facebook", fb.browser(), fb.url(), "one");
        assertThat(flow.finish(fbTicket, null, true, "Mây").grant().account().userId())
                .isNotEqualTo(first.account().userId());
    }

    @Test
    void linkIsBoundToTheInitiatingSessionAndCannotStealOwnership() throws Exception {
        var service = service();
        var flow = service.oauth(Map.of("facebook", provider("f")));
        var a = service.registerWithPassword("testlink", PASSWORD, "Trà");
        var b = service.registerWithPassword("testother", PASSWORD, "Trà");
        rejects(IdentityService.Error.INVALID_CREDENTIALS, () -> flow.start("facebook", true, a.refreshToken(), "bad"));
        var link = flow.start("facebook", true, a.refreshToken(), PASSWORD);
        var proof = flow.callback("facebook", link.browser(), link.url(), "fb-42");
        rejects(IdentityService.Error.ACCOUNT_CHANGED, () -> flow.finish(proof, b.refreshToken(), false, ""));
        assertThat(flow.finish(proof, a.refreshToken(), false, "").linked()).isTrue();
        var login = flow.start("facebook", false, null, "");
        var ticket = flow.callback("facebook", login.browser(), login.url(), "fb-42");
        var same = flow.finish(ticket, null, false, "").grant();
        assertThat(same.account()).isEqualTo(a.account());
        var other = flow.start("facebook", true, b.refreshToken(), PASSWORD);
        var conflict = flow.callback("facebook", other.browser(), other.url(), "fb-42");
        rejects(IdentityService.Error.LINK_CONFLICT, () -> flow.finish(conflict, b.refreshToken(), false, ""));
        assertThat(service.players.status(b.refreshToken()).linked()).isEmpty();
        service.players.unlink(a.refreshToken(), "facebook", PASSWORD);
        assertThat(service.currentProfile(same.refreshToken())).isNull();
        var pending = flow.start("facebook", false, null, "");
        time.addAndGet(301_000);
        assertThatThrownBy(() -> flow.callback("facebook", pending.browser(), pending.url(), "old"))
                .isInstanceOf(IdentityService.Rejected.class);
        rejects(IdentityService.Error.PROVIDER_DISABLED, () -> flow.start("google", false, null, ""));
    }

    @Test
    void profileSessionsAndOneTimeRecoveryKeepOwner() {
        var service = service();
        var a = service.registerWithPassword("choco", PASSWORD, "");
        var b = service.loginWithPassword("choco", PASSWORD);
        String active = a.refreshToken();
        var person = service.players.rename(active, "  Nắng  ");
        assertThat(person.nickname()).isEqualTo("Nắng");
        assertThat(service.currentProfile(b.refreshToken())).isEqualTo(person);
        assertThat(service.players.status(active).sessions()).isEqualTo(2);
        service.players.logoutOthers(active);
        assertThat(service.currentProfile(b.refreshToken())).isNull();
        String code = service.players.recovery(active, PASSWORD);
        assertThat(service.players.status(active).hasRecovery()).isTrue();
        String fresh = service.players.recovery(active, PASSWORD);
        rejects(IdentityService.Error.INVALID_RECOVERY, () -> service.players.reset("choco", code, PASSWORD + "1"));
        service.players.reset("CHOCO", fresh, PASSWORD + "1");
        assertThat(service.currentProfile(active)).isNull();
        rejects(IdentityService.Error.INVALID_RECOVERY, () -> service.players.reset("choco", fresh, PASSWORD + "2"));
        rejects(IdentityService.Error.INVALID_CREDENTIALS, () -> service.loginWithPassword("choco", PASSWORD));
        var newLogin = service.loginWithPassword("choco", PASSWORD + "1");
        assertThat(newLogin.account()).isEqualTo(person);
        assertThat(service.players.status(newLogin.refreshToken()).hasRecovery()).isFalse();
        var changed = service.players.password(newLogin.refreshToken(), PASSWORD + "1", PASSWORD + "2");
        assertThat(service.currentProfile(newLogin.refreshToken())).isNull();
        assertThat(changed.account()).isEqualTo(person);
    }


    @Test
    void privateInboxPersistsAndOnlyOneDeviceCanAlert() throws Exception {
        var service = service();
        var inbox = service.notifications;
        var first = service.registerWithPassword("inbox_1", PASSWORD, "Anh");
        var other = service.registerWithPassword("inbox_2", PASSWORD, "Bình");
        String user = first.account().userId();
        String token = first.refreshToken();
        var list = Map.<String,Object>of("action", "list", "owner", user);
        assertThat(inbox.command(token, list)).containsEntry("unread", 0L);
        rejects(IdentityService.Error.ACCOUNT_CHANGED, () -> inbox.command(other.refreshToken(), list));
        rejects(IdentityService.Error.INVALID_REFRESH, () -> inbox.command(null, list));
        var second = service.loginWithPassword("inbox_1", PASSWORD);
        var login = inbox.command(token, list);
        assertThat(login).containsEntry("unread", 1L);
        String id = ((Map<?,?>) ((List<?>) login.get("items")).getFirst()).get("id").toString();
        var claim = Map.<String,Object>of("action", "claim", "id", id, "owner", user);
        var turn = Map.<String,Object>of("action", "turn", "key", user + "-6100-13-3", "owner", user);
        var peer = service().notifications;
        for (var request : List.of(claim, turn)) {
            var barrier = new CyclicBarrier(2);
            try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
                var a = pool.submit(() -> {
                    barrier.await(5, TimeUnit.SECONDS);
                    return inbox.command(token, request).get("claimed");
                });
                var b = pool.submit(() -> {
                    barrier.await(5, TimeUnit.SECONDS);
                    return peer.command(second.refreshToken(), request).get("claimed");
                });
                assertThat(List.of(a.get(), b.get())).containsExactlyInAnyOrder(true, false);
            }
        }
        for (int i = 0; i < 2; i++)
            inbox.room(Long.parseLong(user), NotificationInbox.Kind.INVITE, "same", 6100, time.get() + 10_000);
        assertThat(inbox.command(token, list)).containsEntry("unread", 2L);
        var read = Map.<String,Object>of("action", "readAll", "id", id, "owner", user);
        assertThat(peer.command(second.refreshToken(), read)).containsEntry("unread", 1L);
        assertThat(inbox.command(token, read)).containsEntry("unread", 1L);
        inbox.command(token, Map.of("action", "set", "name", "quiet", "value", "true", "owner", user));
        assertThat(peer.command(second.refreshToken(), Map.of("action", "turn", "key", user + "-6100-13-4",
                "owner", user))).containsEntry("claimed", false);
        assertThat(inbox.command(other.refreshToken(), Map.of("action", "list", "owner", other.account().userId())))
                .containsEntry("unread", 0L);
        time.addAndGet(31L * 86_400_000);
        inbox.purge();
        time.addAndGet(-31L * 86_400_000);
        assertThat(inbox.command(token, list)).containsEntry("unread", 0L);
        service.logout(token);
        rejects(IdentityService.Error.INVALID_REFRESH, () -> inbox.command(token, list));
    }

    @Test
    void pushWaitsForForegroundChoosesOneSessionAndUnbindsOnLogout() throws Exception {
        var service = service();
        var inbox = service.notifications;
        var actor = service.registerWithPassword("push_owner", PASSWORD, "Mây");
        String user = actor.account().userId();
        long owner = Long.parseLong(user);
        String token = actor.refreshToken();
        String key = "A".repeat(87);
        var config = com.nimbusds.jose.util.JSONObjectUtils.toJSONString(
                Map.of("publicKey", key, "storageKey", "A".repeat(43)));
        var push = new PushDevices(new IdentityStore(ds), time::get, config, true);
        inbox.enablePush(push);
        var subscribe = Map.<String,Object>of("owner", user, "action", "subscribe", "platform", "web",
                "endpoint", "https://fcm.googleapis.com/fake/endpoint", "p256dh", key, "auth", "A".repeat(22));
        assertThat(inbox.command(token, subscribe)).containsEntry("enabled", true);
        var bad = new java.util.HashMap<>(subscribe);
        bad.put("endpoint", "https://invalid.example/push");
        assertThatThrownBy(() -> inbox.command(token, bad)).isInstanceOf(IllegalArgumentException.class);
        var next = service.loginWithPassword("push_owner", PASSWORD);
        var page = inbox.command(token, Map.of("owner", user, "action", "list"));
        String first = ((Map<?,?>) ((List<?>)page.get("items")).getFirst()).get("id").toString();
        assertThat(inbox.command(token, Map.of("owner", user, "action", "claim", "id", first)))
                .containsEntry("claimed", true);
        time.addAndGet(5_000);
        assertThat(push.reserve()).isEmpty();
        inbox.command(next.refreshToken(), Map.of("owner", user, "action", "subscribe",
                "platform", "ios", "fid", "x".repeat(22)));
        inbox.room(owner, NotificationInbox.Kind.INVITE, "1", 6100, time.get() + 30_000);
        assertThat(push.reserve()).isEmpty();
        time.addAndGet(5_000);
        var pending = push.reserve();
        assertThat(pending).hasSize(1);
        assertThat(pending.getFirst()).containsEntry("platform", "ios");
        assertThat(pending.toString()).doesNotContain("x".repeat(22));
        assertThat(push.reserve()).isEmpty();
        assertThat(inbox.command(token, Map.of("owner", user, "action", "claim", "id", pending.getFirst().get("id"))))
                .containsEntry("claimed", false);
        service.logout(next.refreshToken());
        inbox.room(owner, NotificationInbox.Kind.INVITE, "2", 6100, time.get() + 30_000);
        time.addAndGet(5_000);
        assertThat(push.reserve().getFirst()).containsEntry("platform", "web");
        inbox.room(owner, NotificationInbox.Kind.INVITE, "3", 6100, time.get() + 30_000);
        service.logout(token);
        time.addAndGet(5_000);
        assertThat(push.reserve()).isEmpty();
    }

    @Test
    void roomNoticesArePrivateIdempotentAndPagedWithoutStoringInviteKeys() throws Exception {
        var service = service();
        var actor = service.registerWithPassword("inbox_room", PASSWORD, "Mai");
        var user = actor.account().userId();
        var list = Map.<String,Object>of("action","list","owner",user);
        var inbox = service.notifications;
        String channel = "user." + user + ".out";
        var invitation = bzn.protocol.client.v1alpha1.RoomInvitation.newBuilder()
                .setRoomId(6102).setInvitationId(UUID.randomUUID().toString()).setKey("private-ticket")
                .setExpiresMs(time.get() + 30_000).build();
        var frame = bzn.protocol.client.v1alpha1.Envelope.newBuilder().setRoom(6102)
                .setOp(bzn.protocol.client.v1alpha1.SystemOp.SYSTEM_OP_ROOM_INVITED_VALUE)
                .setBody(invitation.toByteString()).build().toByteArray();
        try (var container = BznContainers.nats()) {
            container.start();
            var nats = Nats.connect(BznContainers.natsUrl(container));
            try (var relay = new NotificationRelay(new IdentityStore(ds), inbox, nats, time::get)) {
                nats.publish(channel, frame);
                nats.publish(channel, frame);
                var deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(4);
                while (System.nanoTime() < deadline && inbox.command(actor.refreshToken(), list).get("unread").equals(0L))
                    Thread.sleep(25);
                var page = inbox.command(actor.refreshToken(), list);
                assertThat(page).containsEntry("unread", 1L);
                assertThat(page.toString()).contains("6102", "INVITE").doesNotContain("private-ticket");
                var events = nats.subscribe(channel);
                relay.publish();
                var update = events.nextMessage(java.time.Duration.ofSeconds(3));
                assertThat(update).isNotNull();
                assertThat(bzn.protocol.client.v1alpha1.Envelope.parseFrom(update.getData()).getOp())
                        .isEqualTo(bzn.protocol.client.v1alpha1.SystemOp.SYSTEM_OP_INBOX_CHANGED_VALUE);
            } finally {
                nats.close();
            }
        }
        for (int n = 0; n < 23; n++)
            inbox.room(Long.parseLong(user), NotificationInbox.Kind.IDLE, "key" + n, 6102, time.get()+1000);
        var first = inbox.command(actor.refreshToken(), list);
        assertThat(first).containsEntry("more", true).containsEntry("unread", 24L);
        var rows = (List<?>) first.get("items");
        assertThat(rows).hasSize(20);
        var next = new java.util.HashMap<>(list);
        next.put("before", ((Map<?,?>) rows.getLast()).get("id"));
        var second = inbox.command(actor.refreshToken(), next);
        assertThat(second).containsEntry("more", false);
        assertThat((List<?>) second.get("items")).hasSize(4);
    }

    private static void rejects(IdentityService.Error expected, Runnable body) {
        assertThatThrownBy(body::run).isInstanceOfSatisfying(IdentityService.Rejected.class,
                rejected -> assertThat(rejected.reason()).isEqualTo(expected));
    }
}
