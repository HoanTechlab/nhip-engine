package bzn.wallet.pg;

import bzn.wallet.api.AccountIds;
import bzn.wallet.api.Balance;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.function.BooleanSupplier;
import javax.sql.DataSource;

/**
 * Nhật ký thay đổi của ví. Chỉ bật trong một lần bảo trì, sau khi chuyển lược đồ V16.
 * Dựng lại dữ liệu trong bảng đối chiếu riêng, không gửi lệnh tới ví hay phát lại thông báo.
 */
public final class WalletJournal {
    public record Progress(long recorded, long projected, long checkpoint) {
        public long backlog() { return recorded - projected; }
    }

    public record Audit(Progress progress, long rows, long accounts, long transactions, long ledgerEntries) {}

    private final DataSource db;

    public WalletJournal(DataSource db) { this.db = db; }

    /** Cần tài khoản sở hữu lược đồ. Cố ý không tự bật khi node khởi động. */
    public void enable() throws SQLException {
        try (var c = db.getConnection(); var s = c.createStatement()) {
            c.setAutoCommit(false);
            s.execute("SET LOCAL lock_timeout='3s'");
            s.execute("SELECT bzn_log_enable()");
            saveRoot(c);
            c.commit();
        }
    }

    public Progress progress() throws SQLException {
        try (var c = db.getConnection(); var s = c.createStatement()) {
            return progress(s);
        }
    }

    private static Progress progress(Statement s) throws SQLException {
        try (var rows = s.executeQuery("""
                SELECT h.seq,p.seq,b.seq FROM wallet_log_cursor h, wallet_log_cursor p, wallet_log_cursor b
                 WHERE h.name='head' AND p.name='projection' AND b.name='snapshot'
                   AND b.seq<=p.seq AND p.seq<=h.seq AND b.snapshot_root IS NOT NULL
                """)) {
            if (!rows.next()) throw new SQLException("Nhật ký chưa bật hoặc mốc không hợp lệ");
            return new Progress(rows.getLong(1), rows.getLong(2), rows.getLong(3));
        }
    }

    /** Mỗi lần tiến tối đa 1.000 lô. Thay đổi và con trỏ cùng commit, gọi lại không cộng lần hai. */
    public int project(int limit) throws SQLException {
        if (limit < 1 || limit > 1000) throw new IllegalArgumentException("Giới hạn từ 1 đến 1.000 lô");
        try (var c = db.getConnection(); var ps = c.prepareStatement("SELECT bzn_log_project(?)")) {
            c.setAutoCommit(false);
            return page(c, ps, limit);
        }
    }

    private static int page(Connection c, PreparedStatement ps, int limit) throws SQLException {
        ps.setInt(1, limit);
        int count;
        try (var rs = ps.executeQuery()) {
            rs.next();
            count = rs.getInt(1);
        }
        c.commit();
        return count;
    }

    /**
     * Một tiến trình độc lập có thể dừng giữa hai trang. Dùng lại kết nối và nhường CPU khi đã
     * theo kịp. Lỗi làm dừng tiến trình để người vận hành kiểm tra, không bỏ qua lô hỏng.
     */
    public void follow(BooleanSupplier running) throws SQLException, InterruptedException {
        try (var c = db.getConnection(); var ps = c.prepareStatement("SELECT bzn_log_project(?)")) {
            c.setAutoCommit(false);
            try (var s = c.createStatement()) {
                progress(s);
                c.commit();
            }
            while (running.getAsBoolean() && !Thread.currentThread().isInterrupted()) {
                if (page(c, ps, 128) < 128) Thread.sleep(50);
            }
        }
    }

    /** Đọc chẩn đoán tại mốc đã dựng. Đường chơi luôn dùng số dư gốc đã ghi bền. */
    public Balance projectedBalance(long user, int currency) throws SQLException {
        try (var c = db.getConnection(); var ps = c.prepareStatement("""
                SELECT (body->>'available')::bigint,(body->>'held')::bigint,
                       (body->>'epoch')::bigint,(body->>'version')::bigint
                FROM wallet_log_projection WHERE entity='account' AND id=to_jsonb(?::uuid)
                """)) {
            ps.setObject(1, AccountIds.player(user, currency));
            try (var result = ps.executeQuery()) {
                if (!result.next()) throw new SQLException("Không có tài khoản tại mốc đối chiếu");
                return new Balance(currency, result.getLong(1), result.getLong(2), result.getLong(3), result.getLong(4));
            }
        }
    }

    /** Chỉ đặt lại bản đối chiếu. Ảnh bị thiếu hay bị sửa phải chặn trước khi xóa dữ liệu đang có. */
    public void rewind() throws SQLException {
        try (var c = db.getConnection(); var s = c.createStatement()) {
            begin(c, s);
            verifyRoot(c, s);
            s.executeUpdate("DELETE FROM wallet_log_projection");
            s.executeUpdate("INSERT INTO wallet_log_projection SELECT * FROM wallet_log_snapshot");
            s.executeUpdate("""
                    UPDATE wallet_log_cursor p SET seq=b.seq,digest=b.digest
                    FROM wallet_log_cursor b WHERE b.name='snapshot' AND p.name='projection'
                    """);
            c.commit();
        }
    }

    public Audit audit() throws SQLException { return inspect(false); }
    public Audit checkpoint() throws SQLException { return inspect(true); }

    private static void begin(Connection c, Statement s) throws SQLException {
        c.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
        c.setAutoCommit(false);
        s.execute("SET LOCAL lock_timeout='3s'");
        s.execute("SELECT seq FROM wallet_log_cursor WHERE name='projection' FOR UPDATE");
        progress(s);
    }

    /** Rà cả sổ trong một ảnh nhất quán. Chỉ thay ảnh khi đã bắt kịp và mọi dòng khớp. */
    private Audit inspect(boolean checkpoint) throws SQLException {
        try (var c = db.getConnection(); var s = c.createStatement()) {
            begin(c, s);
            Progress p = progress(s);
            if (p.backlog() != 0) throw new SQLException("Còn " + p.backlog() + " lô chưa đối chiếu");
            verifyRoot(c, s);
            try (var r = s.executeQuery("""
                    SELECT NOT bzn_log_chain_valid() OR bzn_log_unbalanced()
                       OR EXISTS (SELECT FROM wallet_log_buffer)
                       OR NOT EXISTS (SELECT FROM pg_trigger WHERE tgrelid='public.wallet_log_buffer'::regclass
                           AND tgfoid='public.bzn_log_flush()'::regprocedure AND tgenabled IN ('O','A')
                           AND tgdeferrable AND tginitdeferred)
                       OR EXISTS (
                        SELECT FROM wallet_log_cursor a JOIN wallet_log_cursor b ON a.digest<>b.digest
                        WHERE a.name='head' AND b.name='projection'
                    ) OR EXISTS (
                        SELECT FROM bzn_log_live() l FULL JOIN wallet_log_projection p USING(entity,id)
                         WHERE l.body IS DISTINCT FROM p.body
                    ) OR EXISTS (
                        SELECT FROM unnest(bzn_log_entities()) e
                        JOIN pg_class t ON t.oid=to_regclass('public.'||e)
                        LEFT JOIN LATERAL pg_partition_tree(t.oid) parts ON true
                        WHERE NOT EXISTS (SELECT FROM pg_trigger g WHERE g.tgrelid=coalesce(parts.relid,t.oid)
                          AND g.tgfoid='bzn_log_capture()'::regprocedure AND g.tgenabled IN ('O','A'))
                    )
                    """)) {
                r.next();
                if (r.getBoolean(1)) throw new SQLException("Lệch sổ, nhật ký hoặc thiếu bộ ghi");
            }
            if (checkpoint) {
                s.executeUpdate("DELETE FROM wallet_log_snapshot");
                s.executeUpdate("INSERT INTO wallet_log_snapshot SELECT * FROM wallet_log_projection");
                s.executeUpdate("""
                        UPDATE wallet_log_cursor b SET seq=p.seq,digest=p.digest
                        FROM wallet_log_cursor p WHERE p.name='projection' AND b.name='snapshot'
                        """);
                saveRoot(c);
                p = progress(s);
            }
            Audit report;
            try (var r = s.executeQuery("""
                    SELECT count(*),count(*) FILTER (WHERE entity='account'),
                        count(*) FILTER (WHERE entity='tx_registry'),count(*) FILTER (WHERE entity='ledger_entry')
                    FROM wallet_log_projection
                    """)) {
                r.next();
                report = new Audit(p, r.getLong(1), r.getLong(2), r.getLong(3), r.getLong(4));
            }
            c.commit();
            return report;
        }
    }

    private static void verifyRoot(Connection c, Statement s) throws SQLException {
        byte[] expected;
        try (var r = s.executeQuery("SELECT snapshot_root FROM wallet_log_cursor WHERE name='snapshot'")) {
            if (!r.next()) throw new SQLException("Thiếu ảnh nhật ký");
            expected = r.getBytes(1);
        }
        if (!MessageDigest.isEqual(expected, root(c))) throw new SQLException("Sai mã kiểm tra ảnh ví");
    }

    private static void saveRoot(Connection c) throws SQLException {
        try (var ps = c.prepareStatement("UPDATE wallet_log_cursor SET snapshot_root=? WHERE name='snapshot'")) {
            ps.setBytes(1, root(c));
            if (ps.executeUpdate() != 1) throw new SQLException("Thiếu mốc ảnh ví");
        }
    }

    private static byte[] root(Connection c) throws SQLException {
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
        try (var s = c.createStatement()) {
            s.setFetchSize(512);
            try (var r = s.executeQuery("SELECT int8send(seq)||digest FROM wallet_log_cursor WHERE name='snapshot'")) {
                if (!r.next()) throw new SQLException("Thiếu mốc ảnh ví");
                digest.update(r.getBytes(1));
            }
            try (var r = s.executeQuery("""
                    SELECT sha256(convert_to(jsonb_build_array(entity,id,body)::text,'UTF8'))
                    FROM wallet_log_snapshot ORDER BY entity COLLATE "C",id
                    """)) {
                while (r.next()) digest.update(r.getBytes(1));
            }
        }
        return digest.digest();
    }
}
