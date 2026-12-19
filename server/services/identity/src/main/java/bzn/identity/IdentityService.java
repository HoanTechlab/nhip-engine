package bzn.identity;

import bzn.core.time.Clock;
import com.nimbusds.jose.jwk.JWKSet;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.sql.Connection;
import java.sql.SQLException;
import java.text.Normalizer;
import java.time.Duration;
import java.util.Base64;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import javax.sql.DataSource;

/** Định danh với OTP thử nghiệm, phiên lưu trong PostgreSQL và JWT kiểm tại gateway. */
public final class IdentityService {

    public static final String ISSUER = "bzn-auth";
    public static final String AUDIENCE = "bzn-gateway";
    static final long ACCESS_TTL = Duration.ofMinutes(5).toMillis();
    static final long OTP_TTL = Duration.ofMinutes(5).toMillis();
    static final long SESSION_TTL = Duration.ofDays(7).toMillis();
    static final long OTP_COOLDOWN = Duration.ofSeconds(30).toMillis();

    private static final Pattern USERNAME = Pattern.compile("[a-z0-9][a-z0-9._-]{2,31}");
    private static final Pattern OTP = Pattern.compile("[0-9]{6}");
    private static final Pattern REFRESH = Pattern.compile("[a-zA-Z0-9_-]{43}");

    @FunctionalInterface
    public interface OtpSink {
        void send(String username, UUID challengeId, String code);
    }

    public enum Error {
        INVALID_INPUT, INVALID_CREDENTIALS, ACCOUNT_EXISTS, OTP_THROTTLED, INVALID_OTP, INVALID_REFRESH, LOGIN_THROTTLED,
        INVALID_RECOVERY, RECENT_LOGIN_REQUIRED, LINK_CONFLICT, ACCOUNT_CHANGED, OAUTH_EXPIRED,
        PROVIDER_DISABLED, PASSWORD_REQUIRED, ALREADY_SIGNED_IN
    }

    public static final class Rejected extends RuntimeException {
        private final Error reason;

        Rejected(Error reason) {
            super(reason.name());
            this.reason = reason;
        }

        public Error reason() {
            return reason;
        }
    }

    public record Attempt(UUID challengeId, long expiresInSeconds) { }

    public record Profile(String userId, String username, String nickname) { }

    // toString rút gọn để token không lọt vào log khi chẩn đoán.
    public record Grant(String accessToken, long accessExpiresAtMs, String refreshToken, long refreshExpiresAtMs,
                        Profile account) {
        @Override
        public String toString() {
            return "Grant[accessExpiresAtMs=" + accessExpiresAtMs + ", refreshExpiresAtMs=" + refreshExpiresAtMs + "]";
        }
    }

    private record Challenge(UUID id, String code) {
        @Override
        public String toString() {
            return "Challenge[id=" + id + "]";
        }
    }

    private final IdentityStore store;
    final PlayerAccess players;
    final NotificationInbox notifications;
    private final Clock clock;
    private final OtpSink otpSink;
    private final SecretKeySpec otpKey;
    private final SecureRandom random = new SecureRandom();
    private final PasswordHashes passwords = new PasswordHashes(random);
    private final String unknownUserHash = passwords.hash(UUID.randomUUID().toString());
    private final IdentityTokens tokens;
    private final java.util.function.LongConsumer ensureWallet;

    public IdentityService(DataSource source, Clock clock, OtpSink otpSink, byte[] otpSecret, JWKSet keys,
                           String activeKid, String issuer, String audience) {
        this(source, clock, otpSink, otpSecret, keys, activeKid, issuer, audience, user -> { });
    }

    public IdentityService(DataSource source, Clock clock, OtpSink otpSink, byte[] otpSecret, JWKSet keys,
                           String activeKid, String issuer, String audience, java.util.function.LongConsumer ensureWallet) {
        this.ensureWallet = Objects.requireNonNull(ensureWallet);
        if (otpSecret.length < 32) {
            throw new IllegalArgumentException("Khoá HMAC của OTP phải dài ít nhất 32 byte");
        }
        this.clock = Objects.requireNonNull(clock);
        this.otpSink = Objects.requireNonNull(otpSink);
        this.otpKey = new SecretKeySpec(otpSecret, "HmacSHA256");
        this.tokens = new IdentityTokens(keys, activeKid, issuer, audience);
        this.store = new IdentityStore(source);
        store.migrate();
        players = new PlayerAccess(this, store, clock, passwords);
        notifications = new NotificationInbox(store, players, clock);
    }

    public JWKSet publicKeys() {
        return tokens.publicKeys();
    }

    OAuthFlow oauth(java.util.Map<String,OAuthProvider> providers) {
        return new OAuthFlow(this, store, clock, providers);
    }

    boolean ready() {
        return store.ready();
    }

    record Guest(String accessToken, long accessExpiresAtMs) {
        @Override public String toString() {
            return "Guest[accessExpiresAtMs=" + accessExpiresAtMs + "]";
        }
    }

    Guest guest() {
        long user = store.inTransaction(c -> {
            try (var q = c.createStatement(); var r = q.executeQuery("SELECT nextval('identity_guest')")) {
                r.next();
                return r.getLong(1);
            }
        });
        long issued = clock.millis();
        long expires = issued + 60 * 60_000L;
        return new Guest(tokens.sign(user, UUID.randomUUID(), issued, expires), expires);
    }

    public Attempt register(String username, String password) {
        String normalized = normalizedUsername(username, password);
        String hash = passwords.hash(password);
        Challenge challenge = store.inTransaction(conn -> {
            long userId = store.insertAccount(conn, normalized, hash);
            if (userId == 0) {
                throw new Rejected(Error.ACCOUNT_EXISTS);
            }
            return issue(conn, userId);
        });
        return deliver(normalized, challenge);
    }

    Grant registerWithPassword(String username, String password, String nickname) {
        String normalized = normalizedUsername(username, password);
        if (password.isBlank()) throw new Rejected(Error.INVALID_INPUT);
        String display = displayName(normalized, nickname);
        String hash = passwords.hash(password);
        // Chốt chủ tài khoản trước khi yêu cầu khởi tạo ví. Nếu mất phản hồi vẫn đăng nhập lại cùng ID.
        long user = store.inTransaction(c -> store.insertPlayer(c, normalized, hash, display));
        if (user == 0) throw new Rejected(Error.ACCOUNT_EXISTS);
        return store.inTransaction(c -> openSession(c, user, clock.millis(), true));
    }

    static String displayName(String normalized, String nickname) {
        String name = Normalizer.normalize(nickname, Normalizer.Form.NFKC).strip();
        if (name.isEmpty()) name = normalized;
        if (normalized.length() > 16 || name.length() > 16
                || name.getBytes(StandardCharsets.UTF_8).length > 48
                || name.codePoints().anyMatch(cp -> Character.isISOControl(cp)
                        || Character.getType(cp) == Character.FORMAT || cp == 0x2028 || cp == 0x2029)) {
            throw new Rejected(Error.INVALID_INPUT);
        }
        return name;
    }

    Grant loginWithPassword(String username, String password) {
        String normalized = normalizedUsername(username, password);
        var account = store.inTransaction(c -> store.findPasswordAccount(c, normalized));
        boolean correct = passwords.matches(password, account == null ? unknownUserHash : account.passwordHash());
        if (account == null) throw new Rejected(Error.INVALID_CREDENTIALS);
        Grant result = store.inTransaction(c -> {
            long now = clock.millis();
            if (!store.recordLogin(c, account.userId(), now, correct, account.passwordHash())) throw new Rejected(Error.LOGIN_THROTTLED);
            if (!correct) return null;
            notifications.account(c, account.userId(), NotificationInbox.Kind.LOGIN);
            return openSession(c, account.userId(), now, true);
        });
        if (result == null) throw new Rejected(Error.INVALID_CREDENTIALS);
        return result;
    }

    Profile currentProfile(String token) {
        if (token == null || !REFRESH.matcher(token).matches()) return null;
        return store.inTransaction(c -> store.currentProfile(c, tokenDigest(token), clock.millis()));
    }

    public Attempt login(String username, String password) {
        String normalized = normalizedUsername(username, password);
        var account = store.inTransaction(conn -> store.findAccount(conn, normalized));
        String hash = account == null ? unknownUserHash : account.passwordHash();
        if (!passwords.matches(password, hash) || account == null) {
            throw new Rejected(Error.INVALID_CREDENTIALS);
        }
        return deliver(normalized, store.inTransaction(conn -> issue(conn, account.userId())));
    }

    private Challenge issue(Connection conn, long userId) throws SQLException {
        long now = clock.millis();
        UUID id = UUID.randomUUID();
        String code = String.format(Locale.ROOT, "%06d", random.nextInt(1_000_000));
        if (!store.issueChallenge(conn, id, userId, otpDigest(id, code), now, now + OTP_TTL, OTP_COOLDOWN)) {
            throw new Rejected(Error.OTP_THROTTLED);
        }
        return new Challenge(id, code);
    }

    private Attempt deliver(String username, Challenge challenge) {
        otpSink.send(username, challenge.id(), challenge.code());
        return new Attempt(challenge.id(), OTP_TTL / 1000);
    }

    public Grant verify(UUID challengeId, String code) {
        if (challengeId == null || code == null || !OTP.matcher(code).matches()) {
            throw new Rejected(Error.INVALID_INPUT);
        }
        Grant result = store.inTransaction(conn -> {
            var challenge = store.lockChallenge(conn, challengeId);
            long now = clock.millis();
            if (challenge == null || challenge.expiresMs() <= now || challenge.attemptsLeft() == 0) {
                return null;
            }
            if (!MessageDigest.isEqual(challenge.otpDigest(), otpDigest(challengeId, code))) {
                store.setAttempts(conn, challengeId, challenge.attemptsLeft() - 1);
                return null;
            }
            store.setAttempts(conn, challengeId, 0);
            return openSession(conn, challenge.userId(), now, false);
        });
        if (result == null) {
            throw new Rejected(Error.INVALID_OTP);
        }
        return result;
    }

    public Grant refresh(String refreshToken) {
        return refresh(refreshToken, false);
    }

    Grant refresh(String refreshToken, boolean passwordLogin) {
        if (refreshToken == null || !REFRESH.matcher(refreshToken).matches()) {
            throw new Rejected(Error.INVALID_REFRESH);
        }
        byte[] digest = tokenDigest(refreshToken);
        Grant result = store.inTransaction(conn -> {
            var session = store.lockSessionByToken(conn, digest);
            long now = clock.millis();
            if (session == null || session.revoked() || session.expiresMs() <= now) {
                return null;
            }
            if (!store.spendRefresh(conn, digest)) {
                store.revoke(conn, session.sessionId());
                return null;
            }
            return grant(conn, session, now, passwordLogin);
        });
        if (result == null) {
            throw new Rejected(Error.INVALID_REFRESH);
        }
        return result;
    }

    public void logout(String refreshToken) {
        if (refreshToken != null && REFRESH.matcher(refreshToken).matches()) {
            store.inTransaction(conn -> {
                var session = store.lockSessionByToken(conn, tokenDigest(refreshToken));
                if (session != null && !session.revoked()) {
                    store.revoke(conn, session.sessionId());
                }
                return null;
            });
        }
    }

    int purgeExpired() {
        return store.inTransaction(conn -> store.purgeExpired(conn, clock.millis()));
    }

    Grant openSession(Connection conn, long user, long now, boolean passwordLogin) throws SQLException {
        return openSession(conn, user, now, passwordLogin, 0);
    }

    Grant openSession(Connection conn, long user, long now, boolean passwordLogin, long verifiedUntil) throws SQLException {
        var session = new IdentityStore.Session(UUID.randomUUID(), user, now + SESSION_TTL, false);
        store.insertSession(conn, session.sessionId(), user, session.expiresMs(), verifiedUntil);
        return grant(conn, session, now, passwordLogin);
    }

    private Grant grant(Connection conn, IdentityStore.Session session, long now, boolean passwordLogin) throws SQLException {
        // Nếu mất ACK, toàn bộ giao dịch OTP hoặc refresh được hoàn tác. Lần sau mở lại cùng chủ.
        Profile account = store.profile(conn, session.userId());
        if (passwordLogin != (account != null)) throw new Rejected(Error.INVALID_REFRESH);
        ensureWallet.accept(session.userId());
        byte[] secret = new byte[32];
        random.nextBytes(secret);
        String refresh = Base64.getUrlEncoder().withoutPadding().encodeToString(secret);
        long accessExpiry = Math.min(now + ACCESS_TTL, session.expiresMs()) / 1000 * 1000;
        String jwt = tokens.sign(session.userId(), session.sessionId(), now, accessExpiry);
        store.insertRefresh(conn, session.sessionId(), tokenDigest(refresh));
        return new Grant(jwt, accessExpiry, refresh, session.expiresMs(), account);
    }

    private String normalizedUsername(String username, String password) {
        if (username == null || password == null || password.length() < 12 || password.length() > 256
                || username.length() > 32) {
            throw new Rejected(Error.INVALID_INPUT);
        }
        return normalizeLogin(username);
    }

    static String normalizeLogin(String username) {
        String normalized = username.toLowerCase(Locale.ROOT);
        if (!USERNAME.matcher(normalized).matches()) {
            throw new Rejected(Error.INVALID_INPUT);
        }
        return normalized;
    }

    private byte[] otpDigest(UUID id, String code) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(otpKey);
            return mac.doFinal((id + ":" + code).getBytes(StandardCharsets.US_ASCII));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    static byte[] tokenDigest(String token) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.US_ASCII));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }
}
