package bzn.cell;

import bzn.core.time.Clock;
import bzn.wallet.api.AccountIds;
import bzn.wallet.pg.PgWalletService;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.concurrent.TimeUnit;

/** Gia hạn thành viên và nạp phân công đã commit. Mọi lần tăng epoch diễn ra tại PostgreSQL. */
final class WalletPlacement {

    static final long LEASE_MS = 5_000;
    static final long REFRESH_MS = 250;
    private static final int MODE_NAMESPACE = 0x425a4e4d;
    private static final Clock CLOCK = Clock.system();
    private final Connection db;
    private final String node;

    WalletPlacement(Connection db, String node) {
        this.db = db;
        this.node = node;
    }

    void tick(PgWalletService wallet) throws SQLException {
        long sentAt = CLOCK.nanos();
        try (var renew = db.prepareStatement("""
                INSERT INTO wallet_worker(node_id, expires_at)
                VALUES (?, clock_timestamp() + ? * interval '1 millisecond')
                ON CONFLICT (node_id) DO UPDATE SET expires_at = excluded.expires_at
                """)) {
            renew.setString(1, node);
            renew.setLong(2, LEASE_MS);
            renew.executeUpdate();
        }
        reconcile();
        try (var read = db.prepareStatement("""
                SELECT h.partition_id, h.owner_epoch
                FROM partition_head h JOIN wallet_worker w ON w.node_id = h.owner_node
                WHERE h.owner_node = ? AND w.expires_at > statement_timestamp()
                """)) {
            read.setString(1, node);
            long[] owned = new long[AccountIds.PARTITIONS];
            try (var rows = read.executeQuery()) {
                while (rows.next()) {
                    owned[rows.getInt(1)] = rows.getLong(2);
                }
            }
            wallet.updatePlacement(owned, sentAt + TimeUnit.MILLISECONDS.toNanos(LEASE_MS - REFRESH_MS));
        }
    }

    void leave() throws SQLException {
        try (var delete = db.prepareStatement("DELETE FROM wallet_worker WHERE node_id = ?")) {
            delete.setString(1, node);
            delete.executeUpdate();
        }
        reconcile();
    }

    private void reconcile() throws SQLException {
        try (var statement = db.createStatement()) {
            statement.setQueryTimeout(2);
            statement.execute("SELECT bzn_wallet_reconcile()");
        }
    }

    /** Hai chế độ dùng khoá phiên khác nhau. Khoá cổng xử lý cạnh tranh khi hai chế độ cùng khởi động. */
    static void requireMode(Connection db, boolean managed) throws SQLException {
        int wanted = managed ? 1 : 2;
        int other = managed ? 2 : 1;
        lock(db, "SELECT pg_advisory_lock(?, ?)", 0);
        try {
            try (var statement = db.prepareStatement("SELECT pg_try_advisory_lock(?, ?)")) {
                bind(statement, other);
                try (var rows = statement.executeQuery()) {
                    if (!rows.next() || !rows.getBoolean(1)) {
                        throw new IllegalStateException("Các tiến trình ví phải dùng cùng chế độ phân công");
                    }
                }
            }
            try {
                lock(db, "SELECT pg_advisory_lock_shared(?, ?)", wanted);
            } finally {
                lock(db, "SELECT pg_advisory_unlock(?, ?)", other);
            }
        } finally {
            lock(db, "SELECT pg_advisory_unlock(?, ?)", 0);
        }
    }

    private static void lock(Connection db, String sql, int mode) throws SQLException {
        try (var statement = db.prepareStatement(sql)) {
            bind(statement, mode);
            statement.execute();
        }
    }

    private static void bind(PreparedStatement statement, int mode) throws SQLException {
        statement.setInt(1, MODE_NAMESPACE);
        statement.setInt(2, mode);
    }
}
