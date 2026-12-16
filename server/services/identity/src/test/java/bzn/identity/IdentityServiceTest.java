package bzn.identity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import bzn.cell.PlayerWalletRoutes;
import bzn.core.time.Clock;
import bzn.wallet.WalletSchema;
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

    private static void rejects(IdentityService.Error expected, Runnable body) {
        assertThatThrownBy(body::run).isInstanceOfSatisfying(IdentityService.Rejected.class,
                rejected -> assertThat(rejected.reason()).isEqualTo(expected));
    }
}
