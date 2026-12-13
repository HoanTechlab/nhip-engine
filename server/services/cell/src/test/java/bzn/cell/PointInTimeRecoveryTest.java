package bzn.cell;

import static org.assertj.core.api.Assertions.assertThat;

import bzn.cluster.room.BetIntent;
import bzn.cluster.room.BetRoomCodec;
import bzn.core.id.Uuid7Generator;
import bzn.core.time.Clock;
import bzn.journal.JdbcJournalStore;
import bzn.journal.JournalSchema;
import bzn.testkit.containers.BznContainers;
import bzn.wallet.WalletSchema;
import bzn.wallet.api.TxState;
import bzn.wallet.api.WalletRequest;
import bzn.wallet.api.WalletStatus;
import bzn.wallet.pg.PgWalletService;
import java.util.HexFormat;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.postgresql.ds.PGSimpleDataSource;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** B1. Bản khôi phục dừng ở chế độ chỉ đọc, chỉ có socket Unix riêng trong container thử. */
class PointInTimeRecoveryTest {
    @Test
    @Timeout(120)
    void restoresTheJournalHoldAndUndeliveredEventBeforeCancellation() throws Exception {
        try (var pg = BznContainers.postgresForLoad(2, "128MB", true, "archive_mode=on",
                "archive_command=mkdir -p /tmp/bzn-wal && cp %p /tmp/bzn-wal/%f")) {
            pg.start();
            var rooms = source(pg, pg.getDatabaseName());
            try (var c = rooms.getConnection(); var s = c.createStatement()) {
                s.execute("CREATE DATABASE wallet");
            }
            JournalSchema.migrate(rooms);
            var journal = new JdbcJournalStore(rooms);
            journal.createRoom(31);
            var epoch = journal.fence(31, "b1", 0).orElseThrow();
            var ds = source(pg, "wallet");
            WalletSchema.migrate(ds);
            try (var c = ds.getConnection(); var s = c.createStatement()) {
                s.execute("SELECT bzn_wallet_open_aggregate(2, 1, 1, true)");
                s.execute("SELECT bzn_wallet_open_aggregate(6, 1, 1, true)");
                s.execute("SELECT bzn_wallet_open_players(42,42,1,1000,bzn_wallet_account_id(6,1,1))");
            }
            run(pg, """
                    pg_basebackup -U "$POSTGRES_USER" -D /tmp/bzn-copy -X stream -c fast
                    pg_verifybackup /tmp/bzn-copy
                    """);
            var ids = Uuid7Generator.system();
            var transfer = ids.next();
            var record = BetRoomCodec.intent(ids.next(), new BetIntent(transfer, ids.next(), 1, 42, 1, 100));
            assertThat(journal.append(31, epoch, 0, record.recordId(), record.kind(), record.payload())).hasValue(1);
            String event;
            String segment;
            try (var wallet = new PgWalletService(ds, PgWalletService.Config.defaults("b1").withLanes(1),
                    Clock.system(), null).start(); var c = ds.getConnection(); var s = c.createStatement()) {
                var request = new WalletRequest.Hold(transfer, 42, 1, 1, 100, Clock.system().millis() + 600_000);
                assertThat(wallet.submit(request).get(5, TimeUnit.SECONDS).state()).isEqualTo(TxState.PENDING);
                assertThat(wallet.submit(request).get(5, TimeUnit.SECONDS).status()).isEqualTo(WalletStatus.DUPLICATE);
                try (var rows = s.executeQuery("SELECT event_id, md5(payload) FROM outbox")) {
                    assertThat(rows.next()).isTrue();
                    event = rows.getString(1) + "|" + rows.getString(2);
                    assertThat(rows.next()).isFalse();
                }
                try (var rows = s.executeQuery("SELECT pg_walfile_name(pg_create_restore_point('bzn_held'))")) {
                    rows.next();
                    segment = rows.getString(1);
                }
                assertThat(wallet.submit(new WalletRequest.Cancel(transfer, 42)).get(5, TimeUnit.SECONDS).state())
                        .isEqualTo(TxState.VOIDED);
                s.execute("SELECT pg_switch_wal()");
            }
            run(pg, """
                    for i in $(seq 1 100); do
                        test ! -f /tmp/bzn-wal/SEGMENT || break
                        sleep 0.1
                    done
                    test -f /tmp/bzn-wal/SEGMENT
                    mkdir -m 700 /tmp/bzn-socket
                    cd /tmp/bzn-copy
                    touch recovery.signal
                    cat >>postgresql.auto.conf <<'SETTINGS'
                    archive_mode = off
                    max_connections = 300
                    listen_addresses = ''
                    unix_socket_directories = '/tmp/bzn-socket'
                    restore_command = 'cp /tmp/bzn-wal/%f %p'
                    recovery_target_name = 'bzn_held'
                    recovery_target_action = 'pause'
                    SETTINGS
                    pg_ctl -D . -l /tmp/bzn-restore.log start -w -t 40 || { tail -20 /tmp/bzn-restore.log; exit 1; }
                    for i in $(seq 1 100); do
                        if [ "$(psql -XAt -h /tmp/bzn-socket -U "$POSTGRES_USER" -d wallet -c 'SELECT pg_get_wal_replay_pause_state()')" = paused ]; then exit 0; fi
                        sleep 0.1
                    done
                    tail -20 /tmp/bzn-restore.log
                    exit 1
                    """.replace("SEGMENT", segment));
            try {
                assertThat(query(pg, pg.getDatabaseName(), "SELECT record_id, seq, encode(payload,'hex') "
                        + "FROM room_journal WHERE room_id=31"))
                        .isEqualTo(record.recordId() + "|1|" + HexFormat.of().formatHex(record.payload()));
                assertThat(query(pg, "wallet", "SELECT pg_is_in_recovery(), available, held FROM account WHERE kind=1"))
                        .isEqualTo("t|900|100");
                assertThat(query(pg, "wallet", "SELECT tx_id,state,amount FROM tx_registry WHERE kind=1"))
                        .isEqualTo(transfer + "|1|100");
                assertThat(query(pg, "wallet", "SELECT event_id,md5(payload) FROM outbox WHERE published_at IS NULL"))
                        .isEqualTo(event);
                assertThat(query(pg, "wallet", "SELECT count(*),sum(amount) FROM ledger_entry")).isEqualTo("2|0");
            } finally {
                run(pg, "pg_ctl -D /tmp/bzn-copy stop -m fast -w");
            }
        }
    }

    private static PGSimpleDataSource source(PostgreSQLContainer pg, String name) {
        var ds = new PGSimpleDataSource();
        ds.setURL(pg.getJdbcUrl());
        ds.setDatabaseName(name);
        ds.setUser(pg.getUsername());
        ds.setPassword(pg.getPassword());
        return ds;
    }

    private static String query(PostgreSQLContainer pg, String db, String sql) throws Exception {
        return run(pg, "psql -XAt -v ON_ERROR_STOP=1 -h /tmp/bzn-socket -U \"$POSTGRES_USER\" -d "
                + db + " -c \"" + sql + "\"").strip();
    }

    private static String run(PostgreSQLContainer pg, String script) throws Exception {
        var result = pg.execInContainer("gosu", "postgres", "sh", "-ec",
                "export PGPASSWORD=$POSTGRES_PASSWORD\n" + script);
        assertThat(result.getExitCode()).as(result.getStdout() + result.getStderr()).isZero();
        return result.getStdout();
    }
}
