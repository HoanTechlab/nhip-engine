package bzn.identity;

import static bzn.identity.IdentityService.tokenDigest;

import bzn.core.time.Clock;
import bzn.identity.IdentityService.Error;
import bzn.identity.IdentityService.Rejected;
import java.security.SecureRandom;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/** Thao tác ở cấp tài khoản. Không nhận user_id, mã phòng hoặc số dư từ trình duyệt. */
final class PlayerAccess {
    record Status(boolean hasPassword, boolean canSetPassword, boolean hasRecovery,
                  List<String> linked, int sessions) { }
    record Current(long user, UUID session, String username, String hash, boolean fresh, boolean recovery) {
        @Override public String toString() { return "Current[redacted]"; }
    }
    @FunctionalInterface
    interface Operation<T> {
        T apply(Connection c, Current account) throws SQLException;
    }

    private final IdentityService identity;
    private final IdentityStore store;
    private final Clock clock;
    private final PasswordHashes passwords;
    private final SecureRandom random = new SecureRandom();

    PlayerAccess(IdentityService identity, IdentityStore store, Clock clock, PasswordHashes passwords) {
        this.identity = identity;
        this.store = store;
        this.clock = clock;
        this.passwords = passwords;
    }

    Current current(Connection c, String token) throws SQLException {
        if (token == null || token.isEmpty()) return null;
        // Mọi thay đổi thông tin đăng nhập cùng khóa trên người chơi, sau đó kiểm lại phiên.
        try (var lock = c.prepareStatement("""
                SELECT a.user_id FROM identity_account a
                JOIN identity_session s USING(user_id) JOIN identity_refresh t USING(session_id)
                WHERE t.token_digest=? AND NOT t.spent AND NOT s.revoked AND a.login_method<>'OTP'
                FOR UPDATE OF a
                """)) {
            lock.setBytes(1, tokenDigest(token));
            try (var r = lock.executeQuery()) { if (!r.next()) return null; }
        }
        try (var q = c.prepareStatement("""
                SELECT a.user_id, s.session_id, a.username, a.password_hash, s.verified_until_ms,
                       a.recovery_hash IS NOT NULL
                FROM identity_account a JOIN identity_session s USING(user_id) JOIN identity_refresh t USING(session_id)
                WHERE t.token_digest=? AND NOT t.spent AND NOT s.revoked AND s.expires_ms>? FOR UPDATE OF s
                """)) {
            q.setBytes(1, tokenDigest(token));
            q.setLong(2, clock.millis());
            try (var r = q.executeQuery()) {
                return r.next() ? new Current(r.getLong(1), r.getObject(2, UUID.class), r.getString(3),
                        r.getString(4), r.getLong(5) > clock.millis(), r.getBoolean(6)) : null;
            }
        }
    }

    private Current required(Connection c, String token) throws SQLException {
        var account = current(c, token);
        if (account == null) throw new Rejected(Error.INVALID_REFRESH);
        return account;
    }

    Status status(String token) {
        return store.inTransaction(c -> {
            var a = required(c, token);
            var linked = new ArrayList<String>();
            try (var q = c.prepareStatement("SELECT provider FROM identity_provider WHERE user_id=? ORDER BY provider")) {
                q.setLong(1, a.user());
                try (var r = q.executeQuery()) { while (r.next()) linked.add(r.getString(1)); }
            }
            try (var q = c.prepareStatement(
                    "SELECT count(*) FROM identity_session WHERE user_id=? AND NOT revoked AND expires_ms>?")) {
                q.setLong(1, a.user());
                q.setLong(2, clock.millis());
                try (var r = q.executeQuery()) {
                    r.next();
                    return new Status(a.hash() != null, a.hash() == null && a.fresh(), a.recovery(),
                            List.copyOf(linked), r.getInt(1));
                }
            }
        });
    }

    IdentityService.Profile rename(String token, String nickname) {
        return store.inTransaction(c -> {
            var a = required(c, token);
            var name = IdentityService.displayName(a.username(), nickname);
            if (nickname.isBlank()) throw new Rejected(Error.INVALID_INPUT);
            try (var q = c.prepareStatement("UPDATE identity_account SET nickname=? WHERE user_id=?")) {
                q.setString(1, name);
                q.setLong(2, a.user());
                q.executeUpdate();
            }
            return store.profile(c, a.user());
        });
    }

    // Sai mật khẩu vẫn phải chốt bộ đếm. Không chạy mã băm trong lúc giữ khóa PostgreSQL.
    <T> T confirm(String token, String password, boolean allowInitial, Operation<T> action) {
        var before = store.inTransaction(c -> required(c, token));
        if (before.hash() == null && !allowInitial) throw new Rejected(Error.PASSWORD_REQUIRED);
        boolean correct = before.hash() == null || passwords.matches(password, before.hash());
        T result = store.inTransaction(c -> {
            var a = required(c, token);
            if (!a.session().equals(before.session()) || !java.util.Objects.equals(a.hash(), before.hash()))
                throw new Rejected(Error.ACCOUNT_CHANGED);
            if (a.hash() == null) {
                if (!allowInitial || !a.fresh()) throw new Rejected(Error.RECENT_LOGIN_REQUIRED);
            } else if (!store.recordLogin(c, a.user(), clock.millis(), correct, a.hash())) {
                throw new Rejected(Error.LOGIN_THROTTLED);
            }
            return correct ? action.apply(c, a) : null;
        });
        if (result == null) throw new Rejected(Error.INVALID_CREDENTIALS);
        return result;
    }

    void logoutOthers(String token) {
        store.inTransaction(c -> {
            var a = required(c, token);
            revoke(c, a.user(), a.session());
            identity.notifications.account(c, a.user(), NotificationInbox.Kind.SIGN_OUT);
            return true;
        });
    }

    private static void revoke(Connection c, long user, UUID keep) throws SQLException {
        try (var q = c.prepareStatement("""
                UPDATE identity_session SET revoked=true WHERE user_id=? AND NOT revoked
                AND session_id IS DISTINCT FROM ?::uuid
                """)) {
            q.setLong(1, user);
            q.setObject(2, keep);
            q.executeUpdate();
        }
        try (var q = c.prepareStatement("""
                DELETE FROM identity_oauth WHERE link_session IN
                  (SELECT session_id FROM identity_session WHERE user_id=?)
                """)) {
            q.setLong(1, user);
            q.executeUpdate();
        }
    }

    private String hashNew(String password) {
        if (password.length() < 12 || password.length() > 256 || password.isBlank())
            throw new Rejected(Error.INVALID_INPUT);
        return passwords.hash(password);
    }

    private void replacePassword(Connection c, long user, String hash) throws SQLException {
        try (var q = c.prepareStatement("""
                UPDATE identity_account SET login_method='PASSWORD', password_hash=?, recovery_hash=NULL,
                    failed_logins=0, failure_window_ms=0 WHERE user_id=? AND login_method<>'OTP'
                """)) {
            q.setString(1, hash);
            q.setLong(2, user);
            if (q.executeUpdate() != 1) throw new Rejected(Error.ACCOUNT_CHANGED);
        }
        revoke(c, user, null);
        identity.notifications.account(c, user, NotificationInbox.Kind.PASSWORD);
    }

    IdentityService.Grant password(String token, String oldPassword, String password) {
        if (oldPassword.equals(password)) throw new Rejected(Error.INVALID_INPUT);
        if (token == null) throw new Rejected(Error.INVALID_REFRESH);
        var hash = hashNew(password);
        return confirm(token, oldPassword, true, (c, a) -> {
            replacePassword(c, a.user(), hash);
            return identity.openSession(c, a.user(), clock.millis(), true);
        });
    }

    String recovery(String token, String password) {
        return confirm(token, password, false, (c, a) -> {
            byte[] bytes = new byte[16];
            random.nextBytes(bytes);
            var code = HexFormat.of().withUpperCase().formatHex(bytes);
            try (var q = c.prepareStatement("UPDATE identity_account SET recovery_hash=? WHERE user_id=?")) {
                q.setBytes(1, tokenDigest(code));
                q.setLong(2, a.user());
                q.executeUpdate();
            }
            identity.notifications.account(c, a.user(), NotificationInbox.Kind.RECOVERY);
            return code.replaceAll("(.{4})(?!$)", "$1-");
        });
    }

    void reset(String username, String recovery, String password) {
        String code = recovery.toUpperCase(Locale.ROOT).replace("-", "").strip();
        if (!code.matches("[A-F0-9]{32}")) throw new Rejected(Error.INVALID_RECOVERY);
        String normalized = IdentityService.normalizeLogin(username);
        String hash = hashNew(password);
        store.inTransaction(c -> {
            try (var q = c.prepareStatement("""
                    SELECT user_id FROM identity_account WHERE username=? AND recovery_hash=?
                    AND login_method='PASSWORD' FOR UPDATE
                    """)) {
                q.setString(1, normalized);
                q.setBytes(2, tokenDigest(code));
                try (var r = q.executeQuery()) {
                    if (!r.next()) throw new Rejected(Error.INVALID_RECOVERY);
                    replacePassword(c, r.getLong(1), hash);
                }
            }
            return true;
        });
    }

    void unlink(String token, String provider, String password) {
        confirm(token, password, false, (c, a) -> {
            try (var q = c.prepareStatement("DELETE FROM identity_provider WHERE user_id=? AND provider=?")) {
                q.setLong(1, a.user());
                q.setString(2, provider);
                if (q.executeUpdate() != 1) throw new Rejected(Error.ACCOUNT_CHANGED);
            }
            identity.notifications.account(c, a.user(), NotificationInbox.Kind.UNLINK);
            revoke(c, a.user(), a.session());
            return true;
        });
    }
}
