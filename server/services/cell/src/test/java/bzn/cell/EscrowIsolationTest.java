package bzn.cell;

import static bzn.protocol.internal.wallet.v1alpha1.EscrowReply.Stage.STAGE_FUNDED;
import static bzn.protocol.internal.wallet.v1alpha1.EscrowReply.Stage.STAGE_PENDING;
import static bzn.protocol.internal.wallet.v1alpha1.EscrowReply.Stage.STAGE_RETURNED;
import static bzn.protocol.internal.wallet.v1alpha1.EscrowReply.Stage.STAGE_SETTLED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import bzn.core.id.Uuid7Generator;
import bzn.core.time.Clock;
import bzn.protocol.internal.wallet.v1alpha1.EscrowCommand;
import bzn.protocol.internal.wallet.v1alpha1.EscrowEntry;
import bzn.protocol.internal.wallet.v1alpha1.EscrowExit;
import bzn.protocol.internal.wallet.v1alpha1.EscrowReply;
import bzn.protocol.internal.wallet.v1alpha1.EscrowResult;
import bzn.testkit.containers.BznContainers;
import bzn.wallet.WalletSchema;
import bzn.wallet.pg.PgWalletService;
import bzn.wallet.pg.TableEscrow;
import bzn.wallet.pg.WalletTransfers;
import io.nats.client.Connection;
import io.nats.client.Nats;
import java.sql.SQLException;
import java.sql.SQLTransientException;
import java.sql.Statement;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;

class EscrowIsolationTest {
    private static final Uuid7Generator IDS = Uuid7Generator.system();
    private static final String FIRST = EscrowRoutes.subject("local", "first");
    private static final String NEXT = EscrowRoutes.subject("local", "next");

    private static PgWalletService owner(PGSimpleDataSource db, String node) throws SQLException {
        return new PgWalletService(db, PgWalletService.Config.defaults(node).withLanes(2)
                .withPartitions(21, 22, 23, 24, 301, 302, 303).withTiming(0, 0, 0), Clock.system(), null).start();
    }

    private static EscrowCommand buy(int table, int player, int position) {
        return EscrowCommand.newBuilder().setActionId(IDS.next().toString()).setTableId(table)
                .setBuyIn(EscrowEntry.newBuilder().setUserId(player).setCurrency(1).setAmount(20).setPosition(position))
                .build();
    }

    private static EscrowCommand leave(EscrowCommand entry) {
        return EscrowCommand.newBuilder().setActionId(IDS.next().toString()).setTableId(entry.getTableId())
                .setCashOut(EscrowExit.newBuilder().setEntryId(entry.getActionId()).setUserId(entry.getBuyIn().getUserId()))
                .build();
    }

    private static EscrowReply waitFor(Connection bus, String route, EscrowCommand cmd, EscrowReply.Stage stage)
            throws Exception {
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(6);
        do {
            var msg = bus.request(route, cmd.toByteArray(), Duration.ofSeconds(3));
            assertThat(msg).isNotNull();
            var reply = EscrowReply.parseFrom(msg.getData());
            if (reply.getStage() == stage) return reply;
            assertThat(reply.getStage()).isEqualTo(STAGE_PENDING);
            Thread.sleep(40);
        } while (System.nanoTime() < until);
        throw new AssertionError("Chưa đạt " + stage + " ở bàn " + cmd.getTableId());
    }

    private static long scalar(Statement sql, String query) throws SQLException {
        try (var rs = sql.executeQuery(query)) {
            assertThat(rs.next()).isTrue();
            return rs.getLong(1);
        }
    }

    private static void waitForBlock(Statement sql, long blocker) throws Exception {
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        do {
            if (scalar(sql, "SELECT count(*) FROM pg_stat_activity WHERE " + blocker
                    + "=ANY(pg_blocking_pids(pid))") > 0) return;
            Thread.sleep(10);
        } while (System.nanoTime() < until);
        throw new AssertionError("Chưa thấy lệnh chờ khoá trên PostgreSQL");
    }

    @Test
    @SuppressWarnings("try")
    void lockedTableAndDebitDoNotBlockOtherSeatsAndOwnerChangeDoesNotRepeatSettlement() throws Exception {
        try (var pg = BznContainers.postgres(); var broker = BznContainers.nats()) {
            pg.start();
            broker.start();
            var db = new PGSimpleDataSource();
            db.setURL(pg.getJdbcUrl());
            db.setUser(pg.getUsername());
            db.setPassword(pg.getPassword());
            WalletSchema.migrate(db);
            var bus = Nats.connect(BznContainers.natsUrl(broker));
            try (var c = db.getConnection(); var sql = c.createStatement();
                 var lock = db.getConnection(); var block = lock.createStatement();
                 var first = owner(db, "first"); var routes = new EscrowRoutes(bus, "local", "first", first)) {
                sql.execute("SELECT bzn_wallet_open_aggregate(6,1,1,true)");
                sql.execute("SELECT bzn_wallet_open_players(21,24,1,100,bzn_wallet_account_id(6,1,1))");
                sql.execute("INSERT INTO wallet_game_table(table_id,currency) VALUES(301,1)");
                bus.flush(Duration.ofSeconds(3));
                var slow = buy(301, 21, 0);
                var a = buy(302, 22, 0);
                var b = buy(302, 23, 1);
                var other = buy(303, 24, 0);
                lock.setAutoCommit(false);
                long blocker = scalar(block, "SELECT pg_backend_pid()");
                block.execute("SELECT 1 FROM wallet_game_table WHERE table_id=301 FOR UPDATE");
                var blocked = bus.request(FIRST, slow.toByteArray());
                waitForBlock(sql, blocker);
                waitFor(bus, FIRST, slow, STAGE_PENDING);
                waitFor(bus, FIRST, a, STAGE_PENDING);
                assertThat(scalar(sql, "SELECT count(*) FROM wallet_seat WHERE table_id=302")).isOne();
                assertThat(blocked.isDone()).isFalse();
                lock.rollback();
                assertThat(EscrowReply.parseFrom(blocked.get(3, TimeUnit.SECONDS).getData()).getStage())
                        .isEqualTo(STAGE_PENDING);

                block.execute("SELECT 1 FROM account WHERE account_id=bzn_wallet_account_id(1,21,1) FOR UPDATE");
                try (var recovery = new WalletTransfers(first).startRecovery()) {
                    waitForBlock(sql, blocker);
                    waitFor(bus, FIRST, b, STAGE_FUNDED);
                    waitFor(bus, FIRST, a, STAGE_FUNDED);
                    assertThat(scalar(sql, "SELECT count(*) FROM pg_stat_activity WHERE " + blocker
                            + "=ANY(pg_blocking_pids(pid))")).isPositive();
                    assertThat(scalar(sql, "SELECT count(*) FROM wallet_seat_balance WHERE phase='FUNDING'")).isOne();
                    lock.rollback();
                    waitFor(bus, FIRST, slow, STAGE_FUNDED);
                    waitFor(bus, FIRST, other, STAGE_FUNDED);
                }

                UUID decision = IDS.next();
                var round = EscrowCommand.newBuilder().setTableId(302).setActionId(decision.toString())
                        .setSettle(EscrowResult.newBuilder().setRound(1).setFee(1)
                                .putChanges(a.getActionId(), 9).putChanges(b.getActionId(), -10)).build();
                try (var next = owner(db, "next"); var newRoutes = new EscrowRoutes(bus, "local", "next", next);
                     var recovery = new WalletTransfers(next).startRecovery()) {
                    bus.flush(Duration.ofSeconds(3));
                    var deltas = Map.of(UUID.fromString(a.getActionId()), 9L, UUID.fromString(b.getActionId()), -10L);
                    assertThatThrownBy(() -> new TableEscrow(first).settle(decision, 302, 1, deltas, 1))
                            .isInstanceOf(SQLTransientException.class);
                    assertThat(scalar(sql, "SELECT count(*) FROM wallet_table_round")).isZero();
                    waitFor(bus, NEXT, round, STAGE_SETTLED);
                    waitFor(bus, NEXT, round, STAGE_SETTLED);
                    var exits = List.of(leave(slow), leave(a), leave(b), leave(other));
                    for (var exit : exits) waitFor(bus, NEXT, exit, STAGE_RETURNED);
                    for (var exit : exits) waitFor(bus, NEXT, exit, STAGE_RETURNED);
                    audit(sql);
                }
            } finally {
                bus.close();
            }
        }
    }

    private static void audit(Statement sql) throws SQLException {
        assertThat(scalar(sql, "SELECT count(*) FROM wallet_table_round WHERE fee=1")).isOne();
        assertThat(scalar(sql, "SELECT count(*) FROM wallet_round_trace WHERE phase='CLOSED'")).isEqualTo(2);
        assertThat(scalar(sql, "SELECT count(*) FROM wallet_seat_balance WHERE phase='CLOSED' AND available=0")).isEqualTo(4);
        assertThat(scalar(sql, "SELECT count(*) FROM wallet_transfer WHERE stage='COMPLETED'")).isEqualTo(8);
        assertThat(scalar(sql, "SELECT count(*) FROM wallet_transfer WHERE next_part IS NOT NULL")).isZero();
        assertThat(scalar(sql, "SELECT count(*) FROM wallet_transfer_audit WHERE clearing<>0 OR in_transit<>0")).isZero();
        assertThat(scalar(sql, """
                SELECT count(*) FROM account WHERE kind=1 AND held=0 AND
                    available=CASE owner_ref WHEN '22' THEN 109 WHEN '23' THEN 90 ELSE 100 END
                """)).isEqualTo(4);
        assertThat(scalar(sql, "SELECT count(*) FROM (SELECT tx_id FROM ledger_entry GROUP BY tx_id HAVING sum(amount)<>0) x"))
                .isZero();
        assertThat(scalar(sql, """
                SELECT count(*) FROM account a
                LEFT JOIN (SELECT account_id,sum(amount) AS n FROM ledger_entry GROUP BY account_id) e USING(account_id)
                LEFT JOIN (SELECT account_id,sum(amount) AS n FROM aggregate_pending GROUP BY account_id) p USING(account_id)
                WHERE a.available+a.held+coalesce(p.n,0)<>coalesce(e.n,0)
                """)).isZero();
    }
}
