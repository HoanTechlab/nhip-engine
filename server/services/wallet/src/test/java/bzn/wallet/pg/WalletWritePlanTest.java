package bzn.wallet.pg;

import static org.assertj.core.api.Assertions.assertThat;

import bzn.core.id.Uuid7Generator;
import bzn.testkit.containers.BznContainers;
import bzn.wallet.WalletSchema;
import bzn.wallet.api.AccountIds;
import bzn.wallet.api.WalletRequest.Spin;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;

class WalletWritePlanTest {
    @Test
    void v15PreservesResultsReceiptsAndEveryLedgerEntryFromV14() throws Exception {
        try (var pg = BznContainers.postgres()) {
            pg.start();
            var db = new WalletDb(pg);
            Flyway.configure().dataSource(db.ds).locations(WalletSchema.LOCATION).table("flyway_wallet_history")
                    .target("14").load().migrate();
            db.exec("SELECT bzn_wallet_ensure_partitions(current_date, 1)");
            db.openAggregate(AccountIds.EXTERNAL, 1, 1, true);
            db.openAggregate(AccountIds.HOUSE, 1, 1, true);
            db.openAggregate(AccountIds.JACKPOT, 1, 1, false);
            db.openPlayers(17, 17, 1, 1_000);
            var ids = Uuid7Generator.system();
            var paid = new Spin(ids.next(), ids.next(), 17, 1, 1, 1, 100, 150, 5);
            var refused = new Spin(ids.next(), ids.next(), 17, 1, 1, 1, 5_000, 0, 0);
            var requests = List.of(paid, paid, refused, refused,
                    new Spin(ids.next(), ids.next(), 17, 1, 1, 1, 100, 0, 0),
                    new Spin(ids.next(), ids.next(), 17, 1, 1, 9, 100, 0, 5),
                    new Spin(ids.next(), ids.next(), 18, 1, 1, 1, 100, 0, 0),
                    new Spin(ids.next(), paid.txId(), 17, 1, 9, 1, 100, 0, 0));
            var before = replay(db, requests);
            WalletSchema.migrate(db.ds);
            assertThat(replay(db, requests)).isEqualTo(before);
        }
    }

    /** Cùng dữ liệu đầu vào, bỏ mốc thời gian do CSDL tự sinh. */
    private static List<String> replay(WalletDb db, List<Spin> requests) throws SQLException {
        var rows = new ArrayList<String>();
        try (var c = db.connect()) {
            c.setAutoCommit(false);
            try (var sql = c.prepareStatement("SELECT r::text FROM bzn_wallet_spin(?,?,?,?,?,?,?,?,?) r")) {
                try (var settings = c.createStatement()) {
                    settings.execute("SET LOCAL plan_cache_mode=force_custom_plan");
                }
                for (var spin : requests) {
                    sql.setObject(1, spin.actionId());
                    sql.setObject(2, spin.txId());
                    sql.setObject(3, AccountIds.player(spin.userId(), 1));
                    sql.setObject(4, AccountIds.house(spin.game(), 1));
                    sql.setObject(5, AccountIds.jackpot(spin.pot(), 1));
                    sql.setLong(6, spin.bet());
                    sql.setLong(7, spin.win());
                    sql.setLong(8, spin.contribution());
                    sql.setBytes(9, RequestHash.of(spin));
                    try (var rs = sql.executeQuery()) {
                        assertThat(rs.next()).isTrue();
                        rows.add(rs.getString(1));
                        assertThat(rs.next()).isFalse();
                    }
                }
                for (String table : List.of("account", "action_registry", "tx_registry", "ledger_entry",
                        "aggregate_pending")) {
                    collect(c, "SELECT (to_jsonb(t) - 'created_at' - 'finished_at')::text FROM " + table
                            + " t ORDER BY 1", rows);
                }
                collect(c, "SHOW plan_cache_mode", rows);
                assertThat(rows.getLast()).isEqualTo("force_custom_plan");
            } finally {
                c.rollback();
            }
        }
        return rows;
    }

    private static void collect(Connection c, String query, List<String> rows) throws SQLException {
        try (var stmt = c.createStatement(); var rs = stmt.executeQuery(query)) {
            while (rs.next()) rows.add(rs.getString(1));
        }
    }
}
