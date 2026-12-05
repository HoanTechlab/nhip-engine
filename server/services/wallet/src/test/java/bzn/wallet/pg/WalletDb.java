package bzn.wallet.pg;

import bzn.wallet.WalletSchema;
import bzn.wallet.api.AccountIds;
import bzn.wallet.api.TxState;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.postgresql.ds.PGSimpleDataSource;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** CSDL ví cho test: dựng schema, mở tài khoản, đọc số dư và kiểm bất biến của sổ. */
final class WalletDb {

    static final int VND = 1;
    static final int CHIP = 2;
    static final long GAME = 1;
    static final long POT = 1;
    static final long GATEWAY = 1;

    final PGSimpleDataSource ds = new PGSimpleDataSource();

    WalletDb(PostgreSQLContainer pg) {
        this(pg.getJdbcUrl(), pg.getUsername(), pg.getPassword());
    }

    /** CSDL ngoài Testcontainers (ô thử S5); {@code user}/{@code password} có thể null nếu đã nằm trong URL. */
    WalletDb(String url, String user, String password) {
        ds.setUrl(url);
        if (user != null) {
            ds.setUser(user);
        }
        if (password != null) {
            ds.setPassword(password);
        }
    }

    /** Migration, phân vùng từ tháng 11/2026 (T-S3-5), tài khoản nhà cái/hũ/bên ngoài cho cả hai loại tiền. */
    WalletDb migrate() throws SQLException {
        WalletSchema.migrate(ds);
        exec("SELECT bzn_wallet_ensure_partitions('2026-11-01', 1)");
        for (int cur : new int[] {VND, CHIP}) {
            openAggregate(AccountIds.HOUSE, GAME, cur, true);
            openAggregate(AccountIds.JACKPOT, POT, cur, false);
            openAggregate(AccountIds.EXTERNAL, GATEWAY, cur, true);
        }
        return this;
    }

    Connection connect() throws SQLException {
        return ds.getConnection();
    }

    void exec(String sql) throws SQLException {
        try (Connection c = connect(); Statement s = c.createStatement()) {
            s.execute(sql);
        }
    }

    UUID openAggregate(int kind, long ref, int currency, boolean allowNegative) throws SQLException {
        try (Connection c = connect();
             PreparedStatement ps = c.prepareStatement("SELECT bzn_wallet_open_aggregate(?, ?, ?, ?)")) {
            ps.setInt(1, kind);
            ps.setLong(2, ref);
            ps.setInt(3, currency);
            ps.setBoolean(4, allowNegative);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getObject(1, UUID.class);
            }
        }
    }

    /** Mở người chơi [from, to] và nạp {@code initial} từ cổng bên ngoài (bút toán cân). */
    void openPlayers(long from, long to, int currency, long initial) throws SQLException {
        try (Connection c = connect();
             PreparedStatement ps = c.prepareStatement("SELECT bzn_wallet_open_players(?, ?, ?, ?, ?)")) {
            ps.setLong(1, from);
            ps.setLong(2, to);
            ps.setInt(3, currency);
            ps.setLong(4, initial);
            ps.setObject(5, AccountIds.external(GATEWAY, currency));
            ps.executeQuery().close();
        }
    }

    long[] balance(long user, int currency) throws SQLException {
        return balance(AccountIds.player(user, currency));
    }

    long[] balance(UUID account) throws SQLException {
        try (Connection c = connect();
             PreparedStatement ps = c.prepareStatement("SELECT available, held FROM account WHERE account_id = ?")) {
            ps.setObject(1, account);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? new long[] {rs.getLong(1), rs.getLong(2)} : null;
            }
        }
    }

    TxState state(UUID tx) throws SQLException {
        try (Connection c = connect();
             PreparedStatement ps = c.prepareStatement("SELECT state FROM tx_registry WHERE tx_id = ?")) {
            ps.setObject(1, tx);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? TxState.ofCode(rs.getInt(1)) : null;
            }
        }
    }

    long count(String sql, Object... args) throws SQLException {
        try (Connection c = connect(); PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < args.length; i++) {
                ps.setObject(i + 1, args[i]);
            }
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getLong(1);
            }
        }
    }

    long unapplied() throws SQLException {
        return count("SELECT count(*) FROM aggregate_pending");
    }

    /**
     * Bất biến của sổ, đọc trong MỘT ảnh chụp (REPEATABLE READ) nên kiểm được cả khi dịch vụ đang chạy. Trả danh sách
     * vi phạm (rỗng = đúng).
     */
    List<String> violations() throws SQLException {
        String[][] checks = {
            {"tổng theo loại tiền ≠ 0 (Σ số dư + Σ bút toán chờ cộng)",
             "SELECT a.currency, sum(a.available + a.held) + coalesce(sum(p.s), 0) FROM account a LEFT JOIN"
                     + " (SELECT account_id, sum(amount) s FROM aggregate_pending GROUP BY account_id) p"
                     + " USING (account_id) GROUP BY a.currency"
                     + " HAVING sum(a.available + a.held) + coalesce(sum(p.s), 0) <> 0"},
            {"giao dịch không cân",
             "SELECT tx_id, sum(amount) FROM ledger_entry GROUP BY tx_id HAVING sum(amount) <> 0 LIMIT 5"},
            {"người chơi: available + held ≠ Σ bút toán",
             "SELECT a.account_id, a.available + a.held, coalesce(e.s, 0) FROM account a LEFT JOIN"
                     + " (SELECT account_id, sum(amount) s FROM ledger_entry GROUP BY account_id) e USING (account_id)"
                     + " WHERE a.kind = 1 AND a.available + a.held <> coalesce(e.s, 0) LIMIT 5"},
            {"người chơi: held ≠ Σ khoản đang giữ",
             "SELECT a.account_id, a.held, coalesce(t.s, 0) FROM account a LEFT JOIN"
                     + " (SELECT debit_account, sum(amount) s FROM tx_registry WHERE state = 1 GROUP BY debit_account) t"
                     + " ON t.debit_account = a.account_id WHERE a.kind = 1 AND a.held <> coalesce(t.s, 0) LIMIT 5"},
            {"cộng dồn: available + Σ bút toán chờ ≠ Σ bút toán (cộng thiếu hoặc cộng hai lần)",
             "SELECT a.account_id, a.available, coalesce(p.s, 0), coalesce(e.s, 0) FROM account a"
                     + " LEFT JOIN (SELECT account_id, sum(amount) s FROM ledger_entry GROUP BY account_id) e"
                     + " USING (account_id) LEFT JOIN (SELECT account_id, sum(amount) s FROM aggregate_pending"
                     + " GROUP BY account_id) p USING (account_id)"
                     + " WHERE a.aggregate AND a.available + coalesce(p.s, 0) <> coalesce(e.s, 0) LIMIT 5"},
            {"bút toán chờ không khớp đúng một bút toán của tài khoản cộng dồn",
             "SELECT p.tx_id, p.entry_no FROM aggregate_pending p LEFT JOIN ledger_entry e USING (tx_id, entry_no)"
                     + " LEFT JOIN account a ON a.account_id = p.account_id WHERE e.tx_id IS NULL"
                     + " OR e.account_id <> p.account_id OR e.amount <> p.amount OR NOT coalesce(a.aggregate, false)"
                     + " LIMIT 5"},
            {"bút toán chờ bị lặp",
             "SELECT tx_id, entry_no FROM aggregate_pending GROUP BY tx_id, entry_no HAVING count(*) > 1 LIMIT 5"},
            {"bút toán vào tài khoản không tồn tại",
             "SELECT e.tx_id, e.account_id FROM ledger_entry e"
                     + " WHERE NOT EXISTS (SELECT 1 FROM account a WHERE a.account_id = e.account_id) LIMIT 5"},
            {"giao dịch không chuyển tiền mà có bút toán (đang giữ/huỷ/từ chối/hết hạn/bia mộ)",
             "SELECT t.tx_id, t.state FROM tx_registry t WHERE t.state IN (1, 3, 4, 5, 6)"
                     + " AND EXISTS (SELECT 1 FROM ledger_entry e WHERE e.tx_id = t.tx_id) LIMIT 5"},
            {"giao dịch đã chốt mà thiếu bút toán",
             "SELECT t.tx_id, t.state FROM tx_registry t WHERE t.state IN (2, 7)"
                     + " AND NOT EXISTS (SELECT 1 FROM ledger_entry e WHERE e.tx_id = t.tx_id) LIMIT 5"},
        };
        List<String> out = new ArrayList<>();
        try (Connection c = connect()) {
            c.setAutoCommit(false);
            c.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
            for (String[] check : checks) {
                try (Statement s = c.createStatement(); ResultSet rs = s.executeQuery(check[1])) {
                    while (rs.next()) {
                        StringBuilder row = new StringBuilder(check[0]).append(':');
                        for (int i = 1; i <= rs.getMetaData().getColumnCount(); i++) {
                            row.append(' ').append(rs.getString(i));
                        }
                        out.add(row.toString());
                    }
                }
            }
            c.commit();
        }
        return out;
    }
}
