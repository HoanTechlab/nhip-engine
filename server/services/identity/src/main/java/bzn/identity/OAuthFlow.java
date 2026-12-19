package bzn.identity;

import static bzn.identity.IdentityService.tokenDigest;

import bzn.core.time.Clock;
import bzn.identity.IdentityService.Error;
import bzn.identity.IdentityService.Rejected;
import java.security.SecureRandom;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Map;
import java.util.UUID;

/** Trình duyệt chỉ giữ bí mật ngẫu nhiên dùng một lần. Danh tính đã xác minh ở lại máy chủ. */
final class OAuthFlow {
    record Start(String url, String browser) {
        @Override public String toString() { return "Start[redacted]"; }
    }
    record Result(String provider, IdentityService.Grant grant, boolean linked) { }
    private record Decision(Ticket ticket, long user, boolean linked) { }
    private record Ticket(String provider, String clientId, UUID link, String subject) { }
    static final int TTL_SECONDS = 300;
    private final SecureRandom random = new SecureRandom();
    private final IdentityService identity;
    private final IdentityStore store;
    private final Clock clock;
    private final Map<String,OAuthProvider> providers;

    OAuthFlow(IdentityService identity, IdentityStore store, Clock clock, Map<String,OAuthProvider> providers) {
        this.identity = identity;
        this.store = store;
        this.clock = clock;
        this.providers = Map.copyOf(providers);
    }

    java.util.List<String> enabled() {
        return providers.keySet().stream().sorted().toList();
    }

    private String secret() {
        byte[] b = new byte[32];
        random.nextBytes(b);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(b);
    }

    private OAuthProvider provider(String name) {
        if (!providers.containsKey(name)) throw new Rejected(Error.PROVIDER_DISABLED);
        return providers.get(name);
    }

    Start start(String name, boolean link, String token, String password) {
        OAuthProvider p = provider(name);
        String browser = secret();
        String state = secret();
        if (link) {
            identity.players.confirm(token, password, false, (c, account) -> {
                put(c, browser, state, new Ticket(name, p.clientId(), account.session(), null));
                return true;
            });
        } else {
            store.inTransaction(c -> {
                if (identity.players.current(c, token) != null) throw new Rejected(Error.ALREADY_SIGNED_IN);
                put(c, browser, state, new Ticket(name, p.clientId(), null, null));
                return true;
            });
        }
        return new Start(p.authorize(state, browser), browser);
    }

    private void put(Connection c, String browser, String state, Ticket row) throws SQLException {
        try (var q = c.prepareStatement("""
                INSERT INTO identity_oauth(browser_hash, state_hash, provider, client_id, link_session, subject, expires_ms)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                """)) {
            q.setBytes(1, tokenDigest(browser));
            q.setBytes(2, state == null ? null : tokenDigest(state));
            q.setString(3, row.provider());
            q.setString(4, row.clientId());
            q.setObject(5, row.link());
            q.setString(6, row.subject());
            q.setLong(7, clock.millis() + TTL_SECONDS * 1000L);
            q.executeUpdate();
        }
    }

    private static void checkSecret(String value) {
        if (value == null || !value.matches("[a-zA-Z0-9_-]{43}")) throw new Rejected(Error.OAUTH_EXPIRED);
    }

    // Chốt việc tiêu thụ state trước I/O mạng. Không giữ khóa hay kết nối CSDL khi chờ bên thứ ba.
    String callback(String name, String browser, String state, String code) throws Exception {
        checkSecret(browser);
        checkSecret(state);
        var p = provider(name);
        UUID link = store.inTransaction(c -> {
            try (var q = c.prepareStatement("""
                    DELETE FROM identity_oauth WHERE browser_hash=? AND state_hash=? AND provider=?
                    AND client_id=? AND expires_ms>? RETURNING link_session
                    """)) {
                q.setBytes(1, tokenDigest(browser));
                q.setBytes(2, tokenDigest(state));
                q.setString(3, name);
                q.setString(4, p.clientId());
                q.setLong(5, clock.millis());
                try (var r = q.executeQuery()) {
                    if (!r.next()) throw new Rejected(Error.OAUTH_EXPIRED);
                    return r.getObject(1, UUID.class);
                }
            }
        });
        if (code == null) return null;
        if (code.isBlank() || code.length() > 4096) throw new Rejected(Error.OAUTH_EXPIRED);
        String subject = p.subject(code, browser);
        if (subject == null || !subject.matches("[!-~]{1,255}")) throw new Rejected(Error.OAUTH_EXPIRED);
        String proof = secret();
        store.inTransaction(c -> {
            put(c, proof, null, new Ticket(name, p.clientId(), link, subject));
            return true;
        });
        return proof;
    }

    private Ticket ticket(Connection c, String browser) throws SQLException {
        try (var q = c.prepareStatement("""
                SELECT provider,client_id,link_session,subject FROM identity_oauth WHERE browser_hash=?
                AND expires_ms>? AND subject IS NOT NULL FOR UPDATE
                """)) {
            q.setBytes(1, tokenDigest(browser));
            q.setLong(2, clock.millis());
            try (var r = q.executeQuery()) {
                if (!r.next()) throw new Rejected(Error.OAUTH_EXPIRED);
                return new Ticket(r.getString(1), r.getString(2), r.getObject(3, UUID.class), r.getString(4));
            }
        }
    }

    private static void discard(Connection c, String browser) throws SQLException {
        try (var q = c.prepareStatement("DELETE FROM identity_oauth WHERE browser_hash=?")) {
            q.setBytes(1, tokenDigest(browser));
            q.executeUpdate();
        }
    }

    void cancel(String browser) {
        if (browser != null) store.inTransaction(c -> { discard(c, browser); return true; });
    }

    private static long owner(Connection c, Ticket ticket) throws SQLException {
        try (var q = c.prepareStatement("""
                SELECT user_id FROM identity_provider WHERE provider=? AND client_id=? AND subject=?
                """)) {
            q.setString(1, ticket.provider());
            q.setString(2, ticket.clientId());
            q.setString(3, ticket.subject());
            try (var r = q.executeQuery()) { return r.next() ? r.getLong(1) : 0L; }
        }
    }

    private void bind(Connection c, Ticket ticket, long user) throws SQLException {
        try (var q = c.prepareStatement("""
                INSERT INTO identity_provider(provider,client_id,subject,user_id,linked_ms)
                VALUES(?,?,?,?,?) ON CONFLICT DO NOTHING
                """)) {
            q.setString(1, ticket.provider());
            q.setString(2, ticket.clientId());
            q.setString(3, ticket.subject());
            q.setLong(4, user);
            q.setLong(5, clock.millis());
            if (q.executeUpdate() != 1) throw new Rejected(Error.LINK_CONFLICT);
        }
    }

    Result finish(String browser, String token, boolean create, String nickname) {
        checkSecret(browser);
        Decision decision = store.inTransaction(c -> {
            var current = identity.players.current(c, token);
            Ticket t = ticket(c, browser);
            if (!provider(t.provider()).clientId().equals(t.clientId())) throw new Rejected(Error.OAUTH_EXPIRED);
            long user = owner(c, t);
            if (t.link() != null) {
                if (current == null || !current.session().equals(t.link())) throw new Rejected(Error.ACCOUNT_CHANGED);
                if (user != 0 && user != current.user()) throw new Rejected(Error.LINK_CONFLICT);
                if (user == 0) {
                    bind(c, t, current.user());
                    identity.notifications.account(c, current.user(), NotificationInbox.Kind.LINK);
                }
                discard(c, browser);
                return new Decision(t, current.user(), true);
            }
            if (current != null) throw new Rejected(Error.ALREADY_SIGNED_IN);
            if (user == 0) {
                // Xác nhận tạo mới để người đã chơi bằng mật khẩu có thể quay về liên kết.
                if (!create) return new Decision(t, 0, false);
                String username = "mh_" + HexFormat.of().formatHex(random.generateSeed(6));
                String display = IdentityService.displayName(username, nickname);
                user = store.insertPlayer(c, username, null, display);
                if (user == 0) throw new Rejected(Error.ACCOUNT_EXISTS);
                bind(c, t, user);
            }
            discard(c, browser);
            return new Decision(t, user, false);
        });
        // Chốt tài khoản và liên kết trước khi gọi ví. Mất phản hồi sẽ đăng nhập lại đúng ID cũ.
        Ticket t = decision.ticket();
        if (decision.linked() || decision.user() == 0) return new Result(t.provider(), null, decision.linked());
        return store.inTransaction(c -> {
            long user = decision.user();
            try (var q = c.prepareStatement("SELECT user_id FROM identity_account WHERE user_id=? FOR UPDATE")) {
                q.setLong(1, user);
                try (var r = q.executeQuery()) {
                    if (!r.next() || owner(c, t) != user) throw new Rejected(Error.ACCOUNT_CHANGED);
                }
            }
            long now = clock.millis();
            identity.notifications.account(c, user, NotificationInbox.Kind.LOGIN);
            var grant = identity.openSession(c, user, now, true, now + TTL_SECONDS * 1000L);
            return new Result(t.provider(), grant, false);
        });
    }
}
