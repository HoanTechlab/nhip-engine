package bzn.wallet.pg;

import static org.assertj.core.api.Assertions.assertThat;

import bzn.core.id.Uuid7Generator;
import bzn.core.time.Clock;
import bzn.testkit.containers.BznContainers;
import bzn.wallet.WalletSchema;
import bzn.wallet.api.AccountIds;
import bzn.wallet.api.TxState;
import bzn.wallet.api.WalletRequest;
import bzn.wallet.api.WalletStatus;
import java.util.concurrent.TimeUnit;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;

class WalletUpgradeTest {
    @Test
    void v12HoldAndEarlyCancelRemainSafeAfterOwnerCheckIsInstalled() throws Exception {
        try (var pg = BznContainers.postgres()) {
            pg.start();
            var db = new WalletDb(pg);
            Flyway.configure().dataSource(db.ds).locations(WalletSchema.LOCATION).table("flyway_wallet_history")
                    .target("12").load().migrate();
            db.exec("SELECT bzn_wallet_ensure_partitions(current_date, 1)");
            db.openAggregate(AccountIds.EXTERNAL, 1, 1, true);
            var house = db.openAggregate(AccountIds.HOUSE, 1, 1, true);
            long user = 17;
            db.openPlayers(user, user, 1, 1_000);
            int part = AccountIds.partition(user);
            var ids = Uuid7Generator.system();
            var pending = new WalletRequest.Hold(ids.next(), user, 1, 1, 300, Clock.system().millis() + 300_000);
            var cancelled = new WalletRequest.Hold(ids.next(), user, 1, 1, 200, pending.expiresAtMillis());
            try (var c = db.connect();
                 var hold = c.prepareStatement("SELECT result FROM bzn_wallet_hold(?,?,?,?,?,to_timestamp(?/1000.0))");
                 var cancel = c.prepareStatement("SELECT result FROM bzn_wallet_cancel(?,?)")) {
                hold.setObject(1, pending.txId());
                hold.setObject(2, AccountIds.player(user, 1));
                hold.setObject(3, house);
                hold.setLong(4, pending.amount());
                hold.setBytes(5, RequestHash.of(pending));
                hold.setLong(6, pending.expiresAtMillis());
                hold.executeQuery().close();
                cancel.setObject(1, cancelled.txId());
                cancel.setInt(2, part);
                cancel.executeQuery().close();
            }
            assertThat(db.state(pending.txId())).isEqualTo(TxState.PENDING);
            assertThat(db.state(cancelled.txId())).isEqualTo(TxState.CANCELLED);
            assertThat(db.balance(user, 1)).containsExactly(700, 300);
            assertThat(db.violations()).isEmpty();

            WalletSchema.migrate(db.ds);
            WalletSchema.migrate(db.ds);
            try (var c = db.connect(); var sql = c.createStatement();
                 var r = sql.executeQuery("""
                         SELECT to_regprocedure('bzn_wallet_cancel(uuid,integer)') IS NULL
                            AND to_regprocedure('bzn_wallet_settle(uuid,uuid,bigint)') IS NULL
                         """)) {
                assertThat(r.next()).isTrue();
                assertThat(r.getBoolean(1)).isTrue();
            }
            var config = PgWalletService.Config.defaults("upgraded").withLanes(1).withPartitions(part);
            try (var wallet = new PgWalletService(db.ds, config, Clock.system(), null).start()) {
                var wrong = new WalletRequest.Cancel(pending.txId(), user + AccountIds.PARTITIONS);
                var post = new WalletRequest.Settle(pending.txId(), user, 100);
                assertThat(wallet.submit(wrong).get(5, TimeUnit.SECONDS).status()).isEqualTo(WalletStatus.MISMATCH);
                assertThat(wallet.submit(pending).get(5, TimeUnit.SECONDS).status()).isEqualTo(WalletStatus.DUPLICATE);
                assertThat(wallet.submit(cancelled).get(5, TimeUnit.SECONDS).status()).isEqualTo(WalletStatus.DUPLICATE);
                assertThat(db.balance(user, 1)).containsExactly(700, 300);
                assertThat(wallet.submit(post).get(5, TimeUnit.SECONDS).status()).isEqualTo(WalletStatus.OK);
                assertThat(wallet.submit(post).get(5, TimeUnit.SECONDS).status()).isEqualTo(WalletStatus.DUPLICATE);
            }
            assertThat(db.state(pending.txId())).isEqualTo(TxState.POSTED);
            assertThat(db.state(cancelled.txId())).isEqualTo(TxState.CANCELLED);
            assertThat(db.balance(user, 1)).containsExactly(800, 0);
            assertThat(db.violations()).isEmpty();
        }
    }
}
