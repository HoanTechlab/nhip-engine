package bzn.cell;

import static org.assertj.core.api.Assertions.assertThat;

import bzn.cluster.room.TableRules;
import bzn.core.time.Clock;
import bzn.journal.JournalSchema;
import bzn.testkit.containers.BznContainers;
import bzn.wallet.WalletSchema;
import bzn.wallet.pg.PgWalletService;
import bzn.wallet.pg.WalletTransfers;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import io.nats.client.Nats;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.HashMap;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** Nhiều hơn số bàn được quét mỗi lượt. Hai kho PostgreSQL riêng, đi qua tra chủ và ký quỹ thật. */
class ManyTablesTest {
    private static HikariDataSource pool(PostgreSQLContainer pg, int capacity) {
        var config = new HikariConfig();
        config.setJdbcUrl(pg.getJdbcUrl());
        config.setUsername(pg.getUsername());
        config.setPassword(pg.getPassword());
        config.setMinimumIdle(0);
        config.setMaximumPoolSize(capacity);
        config.setConnectionTimeout(3000);
        return new HikariDataSource(config);
    }

    private static PgWalletService owner(HikariDataSource db, String node) throws SQLException {
        var parts = IntStream.concat(IntStream.range(100, 180), IntStream.range(301, 341)).toArray();
        return new PgWalletService(db, PgWalletService.Config.defaults(node).withLanes(4)
                .withPartitions(parts).withTiming(0, 0, 0), Clock.system(), null).start();
    }

    private static long count(Statement sql, String source) throws SQLException {
        try (var rs = sql.executeQuery("SELECT count(*) FROM " + source)) {
            assertThat(rs.next()).isTrue();
            return rs.getLong(1);
        }
    }

    private static void await(Statement sql, String source, long expected) throws Exception {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(40);
        while (count(sql, source) != expected && System.nanoTime() < end) Thread.sleep(40);
        assertThat(count(sql, source)).as(source).isEqualTo(expected);
    }

    @Test
    @SuppressWarnings("try")
    void fortyTablesResumePlayWithANewWalletOwnerAndReturnAllEightySeats() throws Exception {
        try (var rooms = BznContainers.postgres(); var money = BznContainers.postgres();
             var broker = BznContainers.nats()) {
            rooms.start();
            money.start();
            broker.start();
            var bus = Nats.connect(BznContainers.natsUrl(broker));
            try (var journal = pool(rooms, 12); var db = pool(money, 17);
                 var jc = journal.getConnection(); var wc = db.getConnection();
                 var room = jc.createStatement(); var wallet = wc.createStatement()) {
                JournalSchema.migrate(journal);
                WalletSchema.migrate(db);
                wallet.execute("SELECT bzn_wallet_open_aggregate(6,1,1,true)");
                wallet.execute("SELECT bzn_wallet_open_players(100,179,1,100,bzn_wallet_account_id(6,1,1))");
                room.execute("""
                        INSERT INTO node_lease(node_id,cell,expires_at) VALUES('room','a',clock_timestamp()+interval '1 hour');
                        INSERT INTO room_head(room_id,owner_node,owner_epoch)
                            SELECT id,'room',1 FROM generate_series(301,340) id;
                        INSERT INTO room_module(room_id,module_id,rules_version,archetype,game_id,betting_ms)
                            SELECT room_id,'duel',1,'state',0,0 FROM room_head;
                        INSERT INTO room_seating SELECT room_id,2,60000 FROM room_head;
                        INSERT INTO duel_table(room_id,currency,buy_in,stake,fee,move_ms)
                            SELECT room_id,1,20,10,1,120000 FROM room_head;
                        INSERT INTO lobby_seat(reservation_id,room_id,position,user_id,expires_ms)
                            SELECT uuidv7(),room_id,pos,100+(room_id-301)*2+pos,
                                floor(extract(epoch FROM clock_timestamp())*1000)::bigint+60000
                            FROM room_head CROSS JOIN generate_series(0,1) pos;
                        """);
                assertThat(count(room, """
                        lobby_seat WHERE bzn_duel_act(room_id,user_id,uuidv7(),2,reservation_id,0,0,1,20,10,1,
                            decode('02','hex'))=0
                        """)).isEqualTo(80);
                var bindings = new HashMap<Long, DuelTable.Binding>();
                for (long id = 301; id <= 340; id++) {
                    bindings.put(id, new DuelTable.Binding("duel", null, (a, b) -> TableRules.Winner.FIRST));
                }
                var client = new WalletCommandClient(bus, "local", Duration.ofSeconds(3));
                try (var directory = new WalletOwnerRoutes(bus, "local", db)) {
                    long start = System.nanoTime();
                    try (var first = owner(db, "before");
                         var routes = new EscrowRoutes(bus, "local", "before", first);
                         var recovery = new WalletTransfers(first).startRecovery();
                         var tables = new DuelTable(journal, client, bindings)) {
                        bus.flush(Duration.ofSeconds(3));
                        await(room, "duel_entry WHERE phase='PLAYING'", 80);
                        assertThat(count(wallet, "wallet_seat_balance WHERE phase='ACTIVE' AND available=20")).isEqualTo(80);
                        assertThat(count(wallet, "wallet_transfer_audit WHERE clearing<>in_transit")).isZero();
                    }
                    long ready = System.nanoTime();
                    assertThat(count(room, """
                            duel_entry WHERE bzn_duel_act(room_id,player,uuidv7(),3,reservation_id,1,
                                CASE position WHEN 0 THEN 1 ELSE 3 END,1,20,10,1,decode('03','hex'))=0
                            """)).isEqualTo(80);
                    // Ngừng nhận giữa ván. Ngay cả khi chủ phòng đã rời, 2 ghế có tiền vẫn cản CLOSE.
                    room.execute("SELECT bzn_control_room(301,'DRAIN','','Dừng giữa ván')");
                    room.execute("SELECT bzn_room_release(301,'room',1)");
                    org.assertj.core.api.Assertions.assertThatThrownBy(() ->
                            room.execute("SELECT bzn_control_room(301,'CLOSE','','Hai ghế còn tiền')"))
                            .isInstanceOf(SQLException.class).hasMessageContaining("not drained");
                    try (var next = owner(db, "after");
                         var routes = new EscrowRoutes(bus, "local", "after", next);
                         var recovery = new WalletTransfers(next).startRecovery();
                         var tables = new DuelTable(journal, client, bindings)) {
                        bus.flush(Duration.ofSeconds(3));
                        await(room, "duel_entry WHERE phase='CLOSED'", 80);
                        System.out.printf("TABLE_DRILL rooms=40 seats=80 readyMs=%d settleReturnMs=%d%n",
                                TimeUnit.NANOSECONDS.toMillis(ready - start),
                                TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - ready));
                    }
                }
                room.execute("SELECT bzn_control_room(301,'CLOSE','','Hai ghế đã nhận lại tiền')");
                assertThat(count(room, "engine_room_status WHERE room_id=301 AND closed_at IS NOT NULL")).isOne();
                assertThat(count(room, "lobby_seat WHERE released_ms IS NULL")).isZero();
                assertThat(count(room, "duel_hand WHERE settled AND fee=1 AND change_a=9 AND change_b=-10")).isEqualTo(40);
                assertThat(count(room, "duel_entry WHERE returned=CASE position WHEN 0 THEN 29 ELSE 10 END")).isEqualTo(80);
                assertThat(count(wallet, "wallet_table_round WHERE fee=1 AND round_no=1")).isEqualTo(40);
                assertThat(count(wallet, "wallet_transfer WHERE stage='COMPLETED'")).isEqualTo(160);
                assertThat(count(wallet, "wallet_transfer WHERE next_part IS NOT NULL")).isZero();
                assertThat(count(wallet, "wallet_transfer_audit WHERE clearing<>0 OR in_transit<>0")).isZero();
                assertThat(count(wallet, "wallet_seat_balance WHERE phase='CLOSED' AND available=0")).isEqualTo(80);
                assertThat(count(wallet, """
                        account WHERE kind=1 AND held=0 AND available=CASE owner_ref::bigint%2 WHEN 0 THEN 109 ELSE 90 END
                        """)).isEqualTo(80);
                assertThat(count(wallet, "(SELECT tx_id FROM ledger_entry GROUP BY tx_id HAVING sum(amount)<>0) x")).isZero();
                assertThat(count(wallet, """
                        account a LEFT JOIN (SELECT account_id,sum(amount) AS n FROM ledger_entry GROUP BY account_id) e USING(account_id)
                        LEFT JOIN (SELECT account_id,sum(amount) AS n FROM aggregate_pending GROUP BY account_id) p USING(account_id)
                        WHERE a.available+a.held+coalesce(p.n,0)<>coalesce(e.n,0)
                        """)).isZero();
            } finally {
                bus.close();
            }
        }
    }
}
