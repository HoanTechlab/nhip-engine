package bzn.identity;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.UUID;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;

final class IdentityStore {

    record Account(long userId, String passwordHash) { }

    record Challenge(long userId, byte[] otpDigest, long expiresMs, int attemptsLeft) { }

    record Session(UUID sessionId, long userId, long expiresMs, boolean revoked) { }

    @FunctionalInterface
    interface Transaction<T> {
        T apply(Connection conn) throws SQLException;
    }

    private final DataSource dataSource;

    IdentityStore(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    void migrate() {
        Flyway.configure().dataSource(dataSource).locations("classpath:db/identity")
                .table("flyway_identity_history").load().migrate();
    }

    boolean ready() {
        try (Connection conn = dataSource.getConnection()) {
            return conn.isValid(1);
        } catch (SQLException e) {
            return false;
        }
    }

    <T> T inTransaction(Transaction<T> action) {
        try (Connection conn = dataSource.getConnection()) {
            conn.setTransactionIsolation(Connection.TRANSACTION_READ_COMMITTED);
            conn.setAutoCommit(false);
            try {
                T result = action.apply(conn);
                conn.commit();
                return result;
            } catch (SQLException | RuntimeException e) {
                try {
                    conn.rollback();
                } catch (SQLException rollback) {
                    e.addSuppressed(rollback);
                }
                throw e;
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Giao dịch Identity thất bại", e);
        }
    }

    Account findAccount(Connection conn, String username) throws SQLException {
        try (var query = conn.prepareStatement(
                "SELECT user_id, password_hash FROM identity_account WHERE username = ? AND login_method='OTP'")) {
            query.setString(1, username);
            try (var rows = query.executeQuery()) {
                return rows.next() ? new Account(rows.getLong(1), rows.getString(2)) : null;
            }
        }
    }

    long insertPlayer(Connection c, String username, String hash, String nickname) throws SQLException {
        try (var q = c.prepareStatement("""
                INSERT INTO identity_account(username, password_hash, nickname, login_method)
                VALUES (?, ?, ?, ?)
                ON CONFLICT (username) DO NOTHING RETURNING user_id
                """)) {
            q.setString(1, username);
            q.setString(2, hash);
            q.setString(3, nickname);
            q.setString(4, hash == null ? "FEDERATED" : "PASSWORD");
            try (var r = q.executeQuery()) {
                return r.next() ? r.getLong(1) : 0;
            }
        }
    }

    Account findPasswordAccount(Connection c, String username) throws SQLException {
        try (var q = c.prepareStatement("""
                SELECT user_id,password_hash FROM identity_account
                WHERE username=? AND login_method='PASSWORD'
                """)) {
            q.setString(1, username);
            try (var r = q.executeQuery()) {
                return r.next() ? new Account(r.getLong(1), r.getString(2)) : null;
            }
        }
    }

    // Cập nhật nguyên tử giữa các tiến trình. Sai mật khẩu vẫn phải commit bộ đếm.
    boolean recordLogin(Connection c, long user, long now, boolean correct, String expectedHash) throws SQLException {
        try (var q = c.prepareStatement("""
                UPDATE identity_account SET
                    failed_logins=CASE WHEN ? THEN 0 WHEN failure_window_ms<=? THEN 1 ELSE failed_logins+1 END,
                    failure_window_ms=CASE WHEN ? THEN 0 WHEN failure_window_ms<=? THEN ? ELSE failure_window_ms END
                WHERE user_id=? AND login_method='PASSWORD' AND (failed_logins<6 OR failure_window_ms<=?)
                    AND password_hash=?
                """)) {
            q.setBoolean(1, correct);
            q.setLong(2, now);
            q.setBoolean(3, correct);
            q.setLong(4, now);
            q.setLong(5, now + 60_000);
            q.setLong(6, user);
            q.setLong(7, now);
            q.setString(8, expectedHash);
            return q.executeUpdate() == 1;
        }
    }

    IdentityService.Profile profile(Connection c, long user) throws SQLException {
        try (var q = c.prepareStatement("""
                SELECT user_id,username,nickname FROM identity_account
                WHERE user_id=? AND login_method IN ('PASSWORD', 'FEDERATED')
                """)) {
            q.setLong(1, user);
            try (var r = q.executeQuery()) {
                return r.next() ? new IdentityService.Profile(r.getString(1), r.getString(2), r.getString(3)) : null;
            }
        }
    }

    IdentityService.Profile currentProfile(Connection c, byte[] digest, long now) throws SQLException {
        try (var q = c.prepareStatement("""
                SELECT s.user_id FROM identity_refresh t JOIN identity_session s USING(session_id)
                WHERE t.token_digest=? AND NOT t.spent AND NOT s.revoked AND s.expires_ms>?
                """)) {
            q.setBytes(1, digest);
            q.setLong(2, now);
            try (var r = q.executeQuery()) {
                return r.next() ? profile(c, r.getLong(1)) : null;
            }
        }
    }

    long insertAccount(Connection conn, String username, String hash) throws SQLException {
        try (var query = conn.prepareStatement("""
                INSERT INTO identity_account (username, password_hash) VALUES (?, ?)
                ON CONFLICT (username) DO NOTHING RETURNING user_id
                """)) {
            query.setString(1, username);
            query.setString(2, hash);
            try (var rows = query.executeQuery()) {
                return rows.next() ? rows.getLong(1) : 0;
            }
        }
    }

    boolean issueChallenge(Connection conn, UUID id, long userId, byte[] digest, long now, long expiry,
                           long cooldownMs) throws SQLException {
        try (var update = conn.prepareStatement("""
                INSERT INTO identity_challenge
                    (user_id, challenge_id, otp_digest, issued_ms, expires_ms, attempts_left) VALUES (?, ?, ?, ?, ?, 5)
                ON CONFLICT (user_id) DO UPDATE SET challenge_id = excluded.challenge_id, otp_digest = excluded.otp_digest,
                    issued_ms = excluded.issued_ms, expires_ms = excluded.expires_ms, attempts_left = excluded.attempts_left
                WHERE identity_challenge.issued_ms <= excluded.issued_ms - ?
                """)) {
            update.setLong(1, userId);
            update.setObject(2, id);
            update.setBytes(3, digest);
            update.setLong(4, now);
            update.setLong(5, expiry);
            update.setLong(6, cooldownMs);
            return update.executeUpdate() == 1;
        }
    }

    Challenge lockChallenge(Connection conn, UUID id) throws SQLException {
        try (var query = conn.prepareStatement("""
                SELECT user_id, otp_digest, expires_ms, attempts_left
                FROM identity_challenge WHERE challenge_id = ? FOR UPDATE
                """)) {
            query.setObject(1, id);
            try (var rows = query.executeQuery()) {
                return rows.next() ? new Challenge(rows.getLong(1), rows.getBytes(2), rows.getLong(3), rows.getInt(4)) : null;
            }
        }
    }

    void setAttempts(Connection conn, UUID id, int count) throws SQLException {
        try (var update = conn.prepareStatement("UPDATE identity_challenge SET attempts_left = ? WHERE challenge_id = ?")) {
            update.setInt(1, count);
            update.setObject(2, id);
            update.executeUpdate();
        }
    }

    void insertSession(Connection conn, UUID id, long userId, long expiry, long verifiedUntil) throws SQLException {
        try (var insert = conn.prepareStatement(
                "INSERT INTO identity_session (session_id, user_id, expires_ms, verified_until_ms) VALUES (?, ?, ?, ?)")) {
            insert.setObject(1, id);
            insert.setLong(2, userId);
            insert.setLong(3, expiry);
            insert.setLong(4, verifiedUntil);
            insert.executeUpdate();
        }
    }

    Session lockSessionByToken(Connection conn, byte[] digest) throws SQLException {
        try (var query = conn.prepareStatement("""
                SELECT s.session_id, s.user_id, s.expires_ms, s.revoked
                FROM identity_refresh t JOIN identity_session s ON s.session_id = t.session_id
                WHERE t.token_digest = ? FOR UPDATE OF s
                """)) {
            query.setBytes(1, digest);
            try (var rows = query.executeQuery()) {
                return rows.next()
                        ? new Session(rows.getObject(1, UUID.class), rows.getLong(2), rows.getLong(3), rows.getBoolean(4))
                        : null;
            }
        }
    }

    boolean spendRefresh(Connection conn, byte[] digest) throws SQLException {
        // Câu lệnh mới sau khi khoá session nhìn thấy trạng thái đã commit của lần làm mới đồng thời.
        try (var update = conn.prepareStatement(
                "UPDATE identity_refresh SET spent = true WHERE token_digest = ? AND NOT spent")) {
            update.setBytes(1, digest);
            return update.executeUpdate() == 1;
        }
    }

    void insertRefresh(Connection conn, UUID sessionId, byte[] digest) throws SQLException {
        try (var insert = conn.prepareStatement("INSERT INTO identity_refresh (token_digest, session_id) VALUES (?, ?)")) {
            insert.setBytes(1, digest);
            insert.setObject(2, sessionId);
            insert.executeUpdate();
        }
    }

    void revoke(Connection conn, UUID sessionId) throws SQLException {
        try (var update = conn.prepareStatement("UPDATE identity_session SET revoked = true WHERE session_id = ?")) {
            update.setObject(1, sessionId);
            update.executeUpdate();
        }
    }

    int purgeExpired(Connection conn, long now) throws SQLException {
        try (var q = conn.prepareStatement("DELETE FROM identity_oauth WHERE expires_ms <= ?")) {
            q.setLong(1, now);
            q.executeUpdate();
        }
        try (var delete = conn.prepareStatement("""
                DELETE FROM identity_session WHERE session_id IN (
                    SELECT session_id FROM identity_session WHERE expires_ms <= ?
                    ORDER BY expires_ms LIMIT 1000 FOR UPDATE SKIP LOCKED
                )
                """)) {
            delete.setLong(1, now);
            return delete.executeUpdate();
        }
    }
}
