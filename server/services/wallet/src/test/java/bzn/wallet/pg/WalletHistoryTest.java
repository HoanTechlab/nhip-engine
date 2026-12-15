package bzn.wallet.pg;

import static org.assertj.core.api.Assertions.assertThat;

import bzn.core.id.Uuid7Generator;
import bzn.core.time.Clock;
import bzn.testkit.containers.BznContainers;
import bzn.wallet.api.AccountIds;
import bzn.wallet.api.WalletRequest;
import bzn.wallet.api.WalletService.Entry;
import bzn.wallet.api.WalletStatus;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class WalletHistoryTest {
    @Test
    void genericPlanUsesPlayerIndexAndPagingKeepsAccountCurrencyAndReferenceSeparate() throws Exception {
        try (var pg = BznContainers.postgres()) {
            pg.start();
            var db = new WalletDb(pg).migrate();
            db.openPlayers(20, 20_019, 1, 1000);
            db.openPlayers(20, 20, 2, 500);
            try (var c = db.connect(); var sql = c.createStatement()) {
                sql.execute("ANALYZE ledger_entry");
                sql.execute("SET plan_cache_mode=force_generic_plan");
                var query = PgWalletService.historyQuery(false);
                var original = query.replace("AND account_id < '00020000-0000-0000-0000-000000000000'::uuid ", "");
                String before = plan(sql, original);
                String after = plan(sql, query);
                System.out.printf("HISTORY_DRILL players=20000 beforeFiltered=%d afterFiltered=%d%n",
                        filtered(before), filtered(after));
                assertThat(after).contains("Index Cond: ").contains("account_id = $1");
                assertThat(filtered(after)).isZero();
            }
            var ids = Uuid7Generator.system();
            var expected = new ArrayList<UUID>();
            try (var svc = new PgWalletService(db.ds, PgWalletService.Config.defaults("history")
                    .withPartitions(20).withLanes(1).withTiming(0, 0, 0), Clock.system(), null).start()) {
                var initial = svc.history(20, 1, null, null).get(5, TimeUnit.SECONDS);
                assertThat(initial).extracting(Entry::amount).containsExactly(1000L);
                expected.add(initial.getFirst().transaction());
                for (int i = 0; i < 62; i++) {
                    var id = ids.next();
                    var cmd = new WalletRequest.Spin(null, id, 20, 1, 1, 1, 10, 0, 0);
                    assertThat(svc.submit(cmd).get(5, TimeUnit.SECONDS).status()).isEqualTo(WalletStatus.OK);
                    expected.add(id);
                }
                // Mỗi trang 30 dòng, dòng thứ 31 báo còn dữ liệu. Dùng mã cuối đã trả làm mốc loại trừ.
                var seen = new ArrayList<UUID>();
                UUID cursor = null;
                for (int size : new int[]{31, 31, 3}) {
                    var page = svc.history(20, 1, cursor, null).get(5, TimeUnit.SECONDS);
                    assertThat(page).hasSize(size);
                    page.stream().limit(30).map(Entry::transaction).forEach(seen::add);
                    cursor = seen.getLast();
                }
                assertThat(seen).doesNotHaveDuplicates().containsExactlyElementsOf(expected.reversed());
                var ref = seen.get(35);
                assertThat(svc.history(20, 1, null, ref).get()).extracting(Entry::amount).containsExactly(-10L);
                assertThat(svc.history(20, 1, ref, ref).get()).isEmpty();
                assertThat(svc.history(21, 1, null, ref).get()).isEmpty();
                assertThat(svc.history(20, 2, null, ref).get()).isEmpty();
                assertThat(svc.history(20, 2, null, null).get()).extracting(Entry::amount).containsExactly(500L);
            }
            assertThat(db.balance(20, 1)).containsExactly(380, 0);
            assertThat(db.violations()).isEmpty();
        }
    }

    private static String plan(Statement sql, String query) throws SQLException {
        sql.execute("PREPARE page(uuid,uuid) AS " + query.replace("account_id=?", "account_id=$1")
                .replace("tx_id<?", "tx_id<$2"));
        var lines = new StringBuilder();
        try (var result = sql.executeQuery("EXPLAIN (ANALYZE, TIMING OFF, COSTS OFF) EXECUTE page('"
                + AccountIds.player(20, 1) + "','" + new UUID(-1L, -1L) + "')")) {
            while (result.next()) lines.append(result.getString(1)).append('\n');
        } finally {
            sql.execute("DEALLOCATE page");
        }
        return lines.toString();
    }

    private static long filtered(String plan) {
        String marker = "Rows Removed by Filter: ";
        return plan.lines().map(String::strip).filter(s -> s.startsWith(marker))
                .mapToLong(s -> Long.parseLong(s.substring(marker.length()))).sum();
    }
}
