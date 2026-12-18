package bzn.journal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import bzn.testkit.containers.BznContainers;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** Schema journal trên PostgreSQL 18.7: rào ghi ở mức DB và journal qua nửa đêm (nền cho T-S1-1/2/5). */
class JournalSchemaTest {

    private static final PostgreSQLContainer PG = BznContainers.postgres();

    @BeforeAll
    static void start() {
        PG.start();
        PGSimpleDataSource ds = new PGSimpleDataSource();
        ds.setUrl(PG.getJdbcUrl());
        ds.setUser(PG.getUsername());
        ds.setPassword(PG.getPassword());
        JournalSchema.migrate(ds);
    }

    @AfterAll
    static void stop() {
        PG.stop();
    }

    private static Connection connect() throws SQLException {
        return DriverManager.getConnection(PG.getJdbcUrl(), PG.getUsername(), PG.getPassword());
    }

    private static Long fence(Connection c, long room, String node, long seen) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT bzn_room_fence(?, ?, ?)")) {
            ps.setLong(1, room);
            ps.setString(2, node);
            ps.setLong(3, seen);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                long v = rs.getLong(1);
                return rs.wasNull() ? null : v;
            }
        }
    }

    private static Long append(Connection c, long room, long epoch, long expectedSeq, String payload)
            throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT bzn_journal_append(?, ?, ?, gen_random_uuid(), 1::smallint, ?)")) {
            ps.setLong(1, room);
            ps.setLong(2, epoch);
            ps.setLong(3, expectedSeq);
            ps.setBytes(4, payload.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                long v = rs.getLong(1);
                return rs.wasNull() ? null : v;
            }
        }
    }

    @Test
    void bulkAccessPreservesOrderSessionsAndMissingRoomsAndReadsRevocationsAgain() throws Exception {
        var ds = new PGSimpleDataSource();
        ds.setUrl(PG.getJdbcUrl());
        ds.setUser(PG.getUsername());
        ds.setPassword(PG.getPassword());
        var store = new JdbcJournalStore(ds);
        store.createRoom(52831);
        store.createRoom(52832);
        store.fence(52831, "node-access", 0);
        try (var c = connect(); var s = c.createStatement()) {
            s.execute("INSERT INTO player_access VALUES (52833,false,11),(52834,true,0)");
            s.execute("""
                    INSERT INTO room_module(room_id,module_id,rules_version,archetype,game_id,betting_ms,accepting)
                    VALUES(52832,'access',1,'round',1,1000,false)
                    """);
            var keys = List.of(new JournalStore.AccessKey(52831, 52833, 11),
                    new JournalStore.AccessKey(52831, 52833, 12),
                    new JournalStore.AccessKey(52832, 52834, 14),
                    new JournalStore.AccessKey(52830, 52833, 12),
                    new JournalStore.AccessKey(52831, 52833, 11));
            var checks = store.accesses(keys);
            assertThat(checks).isEqualTo(keys.stream().map(k -> store.access(k.roomId(), k.user(), k.issuedMs())).toList());
            assertThat(checks).extracting(JournalStore.Access::permitted).containsExactly(false, true, false, false, false);
            assertThat(checks.get(2).accepting()).isFalse();
            assertThat(checks.get(3).owner()).isEmpty();
            s.execute("UPDATE player_access SET suspended=true WHERE user_id=52833");
            assertThat(store.accesses(keys)).noneMatch(JournalStore.Access::permitted);
            assertThatThrownBy(() -> store.accesses(java.util.Collections.nCopies(65, keys.getFirst())))
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test
    void reportReplaysTwiceWithoutPrivateFieldsAndRejectsGapsOrReusedEventIds() throws SQLException {
        try (var c = connect(); var s = c.createStatement()) {
            s.execute("SELECT bzn_room_create(5089)");
            s.execute("INSERT INTO room_module(room_id,module_id,rules_version,archetype,game_id,betting_ms) "
                    + "VALUES(5089,'test-instant',1,'instant',17,0)");
            assertThat(fence(c, 5089, "hist", 0)).isOne();
            assertThat(append(c, 5089, 1, 0, "private-a")).isOne();
            assertThat(append(c, 5089, 1, 1, "private-b")).isEqualTo(2);
            assertThat(append(c, 5089, 1, 2, "private-c")).isEqualTo(3);
            assertThat(scalar(s, "SELECT bzn_room_history_step(5089,NULL,2)")).isEqualTo(2);
            assertThat(scalar(s, "SELECT bzn_room_history_step(5089,NULL,2)")).isEqualTo(3);
            for (int pass = 0; pass < 2; pass++) {
                assertThat(scalar(s, "SELECT bzn_room_history_step(5089,0,512)")).isEqualTo(3);
                assertThat(scalar(s, "SELECT count(DISTINCT event_id) FROM room_event_history WHERE room_id=5089"))
                        .isEqualTo(3);
            }
            assertThat(scalar(s, "SELECT jackpot_id FROM game_room_catalog WHERE room_id=5089")).isEqualTo(17);
            assertThat(scalar(s, "SELECT count(*) FROM information_schema.columns WHERE table_name='room_event_history' "
                    + "AND column_name IN ('payload','user_id','action_id','input_hash','balance')")).isZero();
            s.execute("DELETE FROM room_journal WHERE room_id=5089 AND seq=2");
            assertThatThrownBy(() -> s.execute("SELECT bzn_room_history_step(5089,0,512)"))
                    .isInstanceOf(SQLException.class).hasMessageContaining("gap");
            s.execute("INSERT INTO room_journal(day,room_id,seq,owner_epoch,kind,payload,record_id) "
                    + "SELECT day,room_id,4,owner_epoch,kind,payload,record_id FROM room_journal WHERE room_id=5089 AND seq=1");
            s.execute("UPDATE room_head SET last_seq=4 WHERE room_id=5089");
            assertThatThrownBy(() -> s.execute("SELECT bzn_room_history_step(5089,NULL,512)"))
                    .isInstanceOf(SQLException.class).hasMessageContaining("conflict");
            assertThat(scalar(s, "SELECT last_seq FROM room_report_cursor WHERE room_id=5089")).isEqualTo(3);
        }
    }

    @Test
    void revokeCutsOffTokensIssuedWhileWaitingForAnAcceptedActionAndScalesAcrossAccounts() throws Exception {
        try (var accepted = connect(); var sql = accepted.createStatement();
             var admin = connect(); var op = admin.createStatement()) {
            accepted.setAutoCommit(false);
            assertThat(scalar(sql, "SELECT bzn_lock_player(62001,1)::int")).isOne();
            var caller = scalar(op, "SELECT pg_backend_pid()");
            try (var jobs = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
                op.setQueryTimeout(8);
                var revoke = jobs.submit(() -> op.execute("SELECT bzn_control_player(62001,'REVOKE','Đổi phiên')"));
                try {
                    long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(4);
                    String blocked = "SELECT (pg_backend_pid()=ANY(pg_blocking_pids(" + caller + ")))";
                    while (scalar(sql, blocked + "::int") == 0 && System.nanoTime() < until) Thread.sleep(10);
                    assertThat(revoke.isDone()).isFalse();
                    assertThat(scalar(sql, blocked + "::int")).isOne();
                    Thread.sleep(5);
                    long during = scalar(sql, "SELECT floor(extract(epoch FROM clock_timestamp())*1000)::bigint");
                    accepted.commit();
                    revoke.get(5, TimeUnit.SECONDS);
                    assertThat(scalar(sql, "SELECT bzn_player_allowed(62001," + during + ")::int")).isZero();
                    assertThat(scalar(sql, "SELECT bzn_player_allowed(62001,revoked_ms+1)::int FROM player_access WHERE user_id=62001"))
                            .isOne();
                } finally {
                    accepted.rollback();
                }
            }
            long start = System.nanoTime();
            op.execute("SELECT bzn_control_player(id,'REVOKE','Thu hồi hàng loạt') FROM generate_series(63001,64000) id");
            System.out.printf("REVOKE_DRILL users=1000 elapsedMs=%d%n",
                    TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-start));
            assertThat(scalar(sql, """
                    SELECT count(*) FROM player_access WHERE user_id BETWEEN 63001 AND 64000
                    AND NOT bzn_player_allowed(user_id,revoked_ms) AND bzn_player_allowed(user_id,revoked_ms+1)
                    """)).isEqualTo(1000);
            assertThat(scalar(sql, """
                    SELECT count(*) FROM engine_control_audit WHERE area='PLAYER' AND action='REVOKE'
                    AND target BETWEEN 63001 AND 64000
                    """)).isEqualTo(1000);
        }
    }

    private static long scalar(Statement s, String query) throws SQLException {
        try (var r = s.executeQuery(query)) {
            r.next();
            return r.getLong(1);
        }
    }

    private static long control(Statement s, int room, long user, String action) throws SQLException {
        return scalar(s, """
                SELECT bzn_hosted_act(room_id,user_id,'%s',0,'PLAYER',NULL,NULL,0,NULL,'',false,
                    (user_id-1)::int,membership_id)
                FROM hosted_member WHERE room_id=%d AND user_id=%d
                """.formatted(action, room, user));
    }

    private static long startDeadline(Statement s, int room) throws SQLException {
        return scalar(s, "SELECT floor(extract(epoch FROM start_deadline)*1000) FROM hosted_room WHERE room_id=" + room);
    }

    @Test
    void onlyOptedInRoomsCountDownAndStartResetsClock() throws Exception {
        try (var c = connect(); var s = c.createStatement()) {
            for (int room : List.of(95921, 95922)) {
                hosted(s, room);
                if (room == 95922) s.execute("UPDATE hosted_room SET host_start_min=3 WHERE room_id=95922");
                for (int i = 1; i <= 3; i++) assertThat(control(s, room, i, "TAKE_SEAT")).isZero();
                assertThat(control(s, room, 2, "READY")).isZero();
                assertThat(startDeadline(s, room)).isZero();
                assertThat(control(s, room, 3, "READY")).isZero();
            }
            assertThat(startDeadline(s, 95921)).isZero();
            assertThat(control(s, 95921, 1, "START")).isEqualTo(13);
            long due = startDeadline(s, 95922);
            assertThat(due).isPositive();
            assertThat(control(s, 95922, 2, "READY")).isZero();
            assertThat(control(s, 95922, 1, "STAY")).isZero();
            assertThat(control(s, 95922, 4, "EXIT")).isZero();
            assertThat(startDeadline(s, 95922)).isEqualTo(due);
            assertThat(control(s, 95922, 2, "UNREADY")).isZero();
            assertThat(startDeadline(s, 95922)).isZero();
            assertThat(control(s, 95922, 1, "START")).isEqualTo(13);
            assertThat(control(s, 95922, 2, "READY")).isZero();
            assertThat(control(s, 95922, 2, "STAND")).isZero();
            assertThat(startDeadline(s, 95922)).isZero();
            assertThat(control(s, 95922, 2, "TAKE_SEAT")).isZero();
            assertThat(control(s, 95922, 2, "READY")).isZero();
            assertThat(startDeadline(s, 95922)).isPositive();
            assertThat(control(s, 95922, 1, "START")).isZero();
            assertThat(startDeadline(s, 95922)).isZero();
            s.execute("SELECT bzn_hosted_expire(95922); SELECT bzn_hosted_end(95922,1,'STOPPED')");
            assertThat(startDeadline(s, 95922)).isZero();
            assertThat(scalar(s, "SELECT count(*) FROM hosted_member WHERE room_id=95922 AND ready AND user_id=1")).isOne();
        }
    }

    @Test
    void lateStartAndConcurrentSweepHandOverOnceWithoutRemovingAnyone() throws Exception {
        try (var c = connect(); var s = c.createStatement()) {
            int room = 95923;
            hosted(s, room);
            s.execute("UPDATE hosted_room SET host_start_min=3,last_notice_id=0 WHERE room_id=95923");
            for (int i = 1; i <= 3; i++) assertThat(control(s, room, i, "TAKE_SEAT")).isZero();
            assertThat(control(s, room, 2, "READY")).isZero();
            assertThat(control(s, room, 3, "READY")).isZero();
            s.execute("""
                    INSERT INTO hosted_invite(room_id,target_id,role,expires_at)
                      VALUES(95923,9,'PLAYER',now()+interval '1 hour');
                    UPDATE hosted_room SET start_deadline=now()-interval '1 ms' WHERE room_id=95923
                    """);
            c.setAutoCommit(false);
            s.execute("SELECT bzn_hosted_lock(95923)");
            var sweep = CompletableFuture.runAsync(() -> {
                try (var second = connect(); var other = second.createStatement()) {
                    other.execute("SELECT bzn_hosted_expire(95923)");
                } catch (SQLException e) {
                    throw new IllegalStateException(e);
                }
            });
            assertThat(control(s, room, 1, "START")).isEqualTo(4);
            assertThat(scalar(s, "SELECT count(*) FROM hosted_match WHERE room_id=95923")).isZero();
            c.rollback(); // Lệnh START muộn bị hủy ở biên giao dịch. Luồng quét phải tự hoàn tất chuyển quyền.
            sweep.get(5, TimeUnit.SECONDS);
            long host = scalar(s, "SELECT host_id FROM hosted_room WHERE room_id=95923");
            assertThat(host).isIn(2L, 3L);
            long due = startDeadline(s, room);
            assertThat(due).isPositive();
            s.execute("SELECT bzn_hosted_expire(95923)");
            assertThat(startDeadline(s, room)).isEqualTo(due);
            assertThat(scalar(s, "SELECT count(*) FROM chat_message WHERE room_id=95923 AND user_id IS NULL")).isOne();
            assertThat(scalar(s, "SELECT count(*) FROM hosted_member WHERE room_id=95923 AND ready")).isEqualTo(3);
            assertThat(scalar(s, "SELECT count(*) FROM hosted_invite WHERE room_id=95923 AND NOT revoked")).isZero();
            assertThat(control(s, room, 1, "START")).isEqualTo(4);
            assertThat(control(s, room, host, "START")).isZero();
            assertThat(startDeadline(s, room)).isZero();
            c.commit();
        }
    }

    private static void hosted(Statement s, int room) throws SQLException {
        s.execute("""
                INSERT INTO node_lease(node_id,cell,expires_at) VALUES('owner-%1$d','test',now()+interval '1 hour');
                INSERT INTO room_head(room_id,owner_node,owner_epoch) VALUES(%1$d,'owner-%1$d',1);
                INSERT INTO room_module(room_id,module_id,rules_version,archetype,game_id,betting_ms)
                    VALUES(%1$d,'test-counter',1,'state',0,0);
                INSERT INTO room_seating(room_id,capacity,hold_ms) VALUES(%1$d,4,15000);
                SELECT bzn_enable_hosted(%1$d,60);
                UPDATE hosted_room SET host_id=1 WHERE room_id=%1$d;
                INSERT INTO hosted_member(room_id,user_id,nickname,role,idle_until)
                    SELECT %1$d,id,id::text,CASE WHEN id=4 THEN 'OBSERVER' ELSE 'PLAYER' END,now()+interval '1 hour'
                    FROM generate_series(1,4) AS id;
                """.formatted(room));
    }

    private static void ranked(Statement s, int room, String season) throws SQLException {
        hosted(s, room);
        s.execute("""
                DELETE FROM hosted_member WHERE room_id=%1$d;
                UPDATE hosted_room SET season='%2$s',host_id=NULL WHERE room_id=%1$d;
                UPDATE room_seating SET capacity=2 WHERE room_id=%1$d
                """.formatted(room, season));
    }

    private static long queue(Statement s, int room, int user, String operation) throws SQLException {
        return scalar(s, """
                SELECT bzn_queue(%1$d,%2$d,100,'%3$s','Bạn',
                    (SELECT ticket_id FROM ranked_ticket WHERE user_id=%2$d),
                    (SELECT offer_id FROM ranked_ticket WHERE user_id=%2$d))
                """.formatted(room, user, operation));
    }

    @Test
    void skillSearchRequiresOverlapAndSelectsClosestThenExpiresBothOffers() throws Exception {
        try (var c = connect(); var s = c.createStatement()) {
            ranked(s, 95804, "wide");
            s.execute("""
                    INSERT INTO ranked_skill VALUES
                    ('test-counter',1,'wide',5511,1500,0), ('test-counter',1,'wide',5512,1750,0),
                    ('test-counter',1,'wide',5513,1290,0)
                    """);
            for (int i = 5511; i <= 5513; i++) assertThat(queue(s, 95804, i, "FIND")).isZero();
            // Chỉ một phía đã chờ đủ lâu.
            s.execute("UPDATE ranked_ticket SET entered_at=now()-interval '100 seconds' WHERE user_id=5511");
            assertThat(queue(s, 95804, 5511, "POLL")).isZero();
            assertThat(scalar(s, "SELECT count(*) FROM ranked_ticket WHERE season='wide' AND phase='WAITING'"))
                    .isEqualTo(3);
            s.execute("UPDATE ranked_ticket SET entered_at=now()-interval '105 seconds' WHERE season='wide'");
            assertThat(queue(s, 95804, 5511, "POLL")).isZero();
            assertThat(scalar(s, "SELECT user_id FROM ranked_ticket WHERE season='wide' AND phase='WAITING'"))
                    .isEqualTo(5512);
            assertThat(queue(s, 95804, 5511, "ACCEPT")).isZero();
            s.execute("UPDATE ranked_ticket SET expires_at=now()-interval '1 second' WHERE season='wide'");
            assertThat(queue(s, 95804, 5513, "ACCEPT")).isZero();
            assertThat(queue(s, 95804, 5511, "POLL")).isZero();
            assertThat(scalar(s, "SELECT count(*) FROM ranked_ticket WHERE season='wide' AND phase='EXPIRED'"))
                    .isEqualTo(2);
            assertThat(scalar(s, "SELECT count(*) FROM hosted_match WHERE room_id=95804")).isZero();
            s.execute("UPDATE ranked_ticket SET expires_at=now()-interval '2 days' WHERE season='wide'");
            s.execute("SELECT bzn_prune_playback()");
            assertThat(scalar(s, "SELECT count(*) FROM ranked_ticket WHERE season='wide'")).isZero();
        }
    }

    @Test
    void noCapacityKeepsBothTicketsAndRevocationPreventsLateAllocation() throws Exception {
        try (var c = connect(); var s = c.createStatement()) {
            ranked(s, 95805, "busy");
            assertThat(queue(s, 95805, 5521, "FIND")).isZero();
            assertThat(queue(s, 95805, 5522, "FIND")).isZero();
            s.execute("UPDATE hosted_room SET host_id=7 WHERE room_id=95805");
            assertThat(queue(s, 95805, 5521, "ACCEPT")).isZero();
            assertThat(queue(s, 95805, 5522, "ACCEPT")).isZero();
            assertThat(scalar(s, "SELECT count(*) FROM ranked_ticket WHERE season='busy' AND phase='CONFIRMED'"))
                    .isEqualTo(2);
            s.execute("SELECT bzn_control_player(5521,'SUSPEND','Kiểm tra vé đã nhận')");
            s.execute("UPDATE hosted_room SET host_id=NULL WHERE room_id=95805");
            assertThat(queue(s, 95805, 5522, "POLL")).isZero();
            assertThat(scalar(s, "SELECT count(*) FROM ranked_ticket WHERE season='busy' AND phase='EXPIRED'"))
                    .isEqualTo(2);
            assertThat(scalar(s, "SELECT count(*) FROM lobby_seat WHERE room_id=95805")).isZero();
            assertThat(scalar(s, "SELECT count(*) FROM ranked_skill WHERE season='busy' AND played<>0")).isZero();
        }
    }

    @Test
    void firstSearchAcrossSeasonsAndManualRankedEntryAreMutuallyExclusive() throws Exception {
        try (var c = connect(); var s = c.createStatement()) {
            ranked(s, 95806, "sA");
            ranked(s, 95807, "sB");
            hosted(s, 95808);
            hosted(s, 95809);
            s.execute("UPDATE hosted_room SET season='manual' WHERE room_id IN (95808,95809)");
            c.setAutoCommit(false);
            assertThat(queue(s, 95806, 1, "FIND")).isZero();
            var other = CompletableFuture.supplyAsync(() -> {
                try (var second = connect(); var task = second.createStatement()) {
                    return queue(task, 95807, 1, "FIND");
                } catch (SQLException e) {
                    throw new IllegalStateException(e);
                }
            });
            c.commit();
            c.setAutoCommit(true);
            assertThat(other.get(5, TimeUnit.SECONDS)).isEqualTo(13);
            assertThatThrownBy(() -> s.execute("SELECT bzn_hosted_begin(95808,1,ARRAY[1,2]::bigint[])"))
                    .isInstanceOf(SQLException.class).hasMessageContaining("already in ranked");
            assertThat(queue(s, 95806, 1, "CANCEL")).isZero();
            s.execute("SELECT bzn_hosted_begin(95808,1,ARRAY[1,2]::bigint[])");
            assertThat(queue(s, 95807, 1, "FIND")).isEqualTo(13);
            assertThatThrownBy(() -> s.execute("SELECT bzn_hosted_begin(95809,1,ARRAY[2,3]::bigint[])"))
                    .isInstanceOf(SQLException.class).hasMessageContaining("already in ranked");
            s.execute("SELECT bzn_hosted_end(95808,1,'FINISHED'); SELECT bzn_apply_rating(95808,1)");
            assertThat(scalar(s, "SELECT count(*) FROM ranked_skill WHERE season='manual'")).isZero();
            assertThat(queue(s, 95807, 1, "FIND")).isZero();
            assertThat(queue(s, 95807, 1, "CANCEL")).isZero();
        }
    }

    @Test
    void playbackDropsExpiredDisabledAbortedAndOversizedGamesWithoutAffectingState() throws Exception {
        try (var c = connect(); var s = c.createStatement()) {
            hosted(s, 95810);
            assertThatThrownBy(() -> s.execute("SELECT bzn_competition_settings(95810,2,2)"))
                    .isInstanceOf(SQLException.class).hasMessageContaining("busy");
            s.execute("""
                    UPDATE hosted_room SET host_id=NULL WHERE room_id=95810;
                    SELECT bzn_competition_settings(95810,2,2);
                    SELECT bzn_hosted_begin(95810,1,ARRAY[1,2,3]::bigint[]);
                    INSERT INTO hosted_team_message(room_id,match_no,team,user_id,body) VALUES(95810,1,1,1,'test');
                    SELECT bzn_match_update(95810,1,0,1,'a','b',true)
                    """);
            assertThat(scalar(s, "SELECT count(*) FROM hosted_team_message WHERE room_id=95810")).isZero();
            assertThat(scalar(s, "SELECT count(*) FROM hosted_team WHERE room_id=95810")).isZero();
            assertThat(scalar(s, "SELECT count(*) FROM hosted_frame WHERE room_id=95810")).isEqualTo(3);
            assertThat(scalar(s, "SELECT count(*) FROM hosted_frame WHERE room_id=95810 AND public_state='b'")).isZero();
            assertThat(scalar(s, "SELECT replay_days FROM hosted_match WHERE room_id=95810 AND replay_until>now()"))
                    .isEqualTo(2);
            s.execute("""
                    UPDATE hosted_match SET replay_until=now()-interval '1 second' WHERE room_id=95810;
                    SELECT bzn_prune_playback();
                    SELECT bzn_hosted_begin(95810,2,ARRAY[1,2]::bigint[]);
                    SELECT bzn_hosted_end(95810,2,'STOPPED');
                    SELECT bzn_hosted_begin(95810,3,ARRAY[1,2]::bigint[]);
                    UPDATE hosted_match SET version=4096 WHERE room_id=95810 AND match_no=3;
                    SELECT bzn_match_update(95810,3,4096,1,'end','secret',true);
                    SELECT bzn_competition_settings(95810,0,0);
                    SELECT bzn_hosted_begin(95810,4,ARRAY[1,2]::bigint[]);
                    SELECT bzn_match_update(95810,4,0,2,'end','secret',true)
                    """);
            assertThat(scalar(s, "SELECT count(*) FROM hosted_match WHERE room_id=95810 AND stage='FINISHED'"))
                    .isEqualTo(3);
            assertThat(scalar(s, "SELECT count(replay_until) FROM hosted_match WHERE room_id=95810")).isZero();
            assertThat(scalar(s, "SELECT count(*) FROM hosted_frame WHERE room_id=95810")).isZero();
        }
    }

    @Test
    void shortRoomLockKeepsBothAcceptancesUntilPollCanAllocateTheSamePair() throws Exception {
        try (var c = connect(); var s = c.createStatement();
                var other = connect(); var publication = other.createStatement()) {
            ranked(s, 95812, "publishing");
            assertThat(queue(s, 95812, 5531, "FIND")).isZero();
            assertThat(queue(s, 95812, 5532, "FIND")).isZero();
            assertThat(queue(s, 95812, 5531, "ACCEPT")).isZero();
            other.setAutoCommit(false);
            publication.execute("UPDATE hosted_room SET published=revision WHERE room_id=95812");
            assertThat(queue(s, 95812, 5532, "ACCEPT")).isZero();
            assertThat(scalar(s, "SELECT count(*) FROM ranked_ticket WHERE season='publishing' "
                    + "AND phase='CONFIRMED' AND assigned_room IS NULL")).isEqualTo(2);
            assertThat(scalar(s, "SELECT count(*) FROM lobby_seat WHERE room_id=95812")).isZero();
            other.commit();
            assertThat(queue(s, 95812, 5532, "POLL")).isZero();
            assertThat(queue(s, 95812, 5531, "POLL")).isZero();
            assertThat(scalar(s, "SELECT count(*) FROM ranked_ticket t JOIN ranked_pair p USING(offer_id) "
                    + "WHERE t.phase='MATCHED' AND t.assigned_room=95812 AND p.room_id=95812")).isEqualTo(2);
            assertThat(scalar(s, "SELECT count(*) FROM hosted_match WHERE room_id=95812")).isOne();
            assertThat(scalar(s, "SELECT count(*) FROM lobby_seat WHERE room_id=95812")).isEqualTo(2);
        }
    }

    @Test
    void simultaneousSearchAndAcceptanceCreatesEachPairOnlyOnce() throws Exception {
        try (var c = connect(); var s = c.createStatement();
                var pool = java.util.concurrent.Executors.newFixedThreadPool(6)) {
            for (int i = 0; i < 8; i++) ranked(s, 95820+i, "concurrent");
            for (String op : List.of("FIND", "ACCEPT", "ACCEPT")) {
                var results = new ArrayList<java.util.concurrent.Future<Long>>();
                for (int i = 0; i < 16; i++) {
                    final int player = 5580+i;
                    results.add(pool.submit(() -> {
                        try (var db = connect(); var task = db.createStatement()) {
                            return queue(task, 95820, player, op);
                        }
                    }));
                }
                for (var pending : results) assertThat(pending.get(15, TimeUnit.SECONDS)).isZero();
            }
            assertThat(scalar(s, "SELECT count(*) FROM hosted_match WHERE season='concurrent'")).isEqualTo(8);
            assertThat(scalar(s, "SELECT count(DISTINCT user_id) FROM lobby_seat "
                    + "WHERE room_id BETWEEN 95820 AND 95827 AND released_ms IS NULL")).isEqualTo(16);
            assertThat(scalar(s, "SELECT count(*) FROM ranked_ticket WHERE season='concurrent' AND phase='MATCHED'"))
                    .isEqualTo(16);
        }
    }

    @Test
    void expirySweepSignalsRemainingWorkWithoutDeletingLiveFrames() throws Exception {
        try (var c = connect(); var s = c.createStatement()) {
            hosted(s, 95811);
            s.execute("""
                    DO $$
                    BEGIN
                        FOR i IN 1..130 LOOP
                            PERFORM bzn_hosted_begin(95811,i,ARRAY[1,2]::bigint[]);
                            PERFORM bzn_hosted_end(95811,i,'FINISHED');
                        END LOOP;
                    END
                    $$;
                    UPDATE hosted_match SET replay_until=now()-interval '1 second'
                     WHERE room_id=95811 AND match_no<130
                    """);
            assertThat(scalar(s, "SELECT bzn_prune_playback()::int")).isOne();
            assertThat(scalar(s, "SELECT count(replay_id) FROM hosted_match WHERE room_id=95811")).isEqualTo(2);
            assertThat(scalar(s, "SELECT bzn_prune_playback()::int")).isZero();
            assertThat(scalar(s, "SELECT count(*) FROM hosted_frame WHERE room_id=95811")).isEqualTo(2);
            assertThat(scalar(s, "SELECT match_no FROM hosted_match WHERE room_id=95811 AND replay_id IS NOT NULL"))
                    .isEqualTo(130);
        }
    }

    @Test
    void concurrentSweepsIgnoreExpiredHostsAndRecheckExtendedDeadlines() throws Exception {
        try (var c = connect(); var s = c.createStatement()) {
            hosted(s, 95801);
            s.execute("""
                    UPDATE hosted_member SET idle_until=now()-interval '1 minute' WHERE room_id=95801;
                    INSERT INTO hosted_invite(room_id,target_id,role,expires_at)
                        VALUES(95801,9,'PLAYER',now()+interval '1 hour')
                    """);
            c.setAutoCommit(false);
            s.execute("SELECT bzn_hosted_lock(95801)");
            var sweep = CompletableFuture.runAsync(() -> {
                try (var second = connect(); var task = second.createStatement()) {
                    task.execute("SELECT bzn_hosted_expire(95801)");
                } catch (SQLException e) {
                    throw new IllegalStateException(e);
                }
            });
            s.execute("UPDATE hosted_member SET idle_until=now()+interval '1 minute' WHERE room_id=95801 AND user_id=4");
            s.execute("SELECT bzn_hosted_expire(95801)");
            c.commit();
            sweep.get(5, TimeUnit.SECONDS);
            assertThat(scalar(s, "SELECT host_id FROM hosted_room WHERE room_id=95801")).isEqualTo(4);
            assertThat(scalar(s, "SELECT count(*) FROM hosted_removal WHERE room_id=95801 AND reason='IDLE'")).isEqualTo(3);
            assertThat(scalar(s, "SELECT count(*) FROM hosted_invite WHERE room_id=95801 AND NOT revoked")).isZero();
            assertThat(scalar(s, "SELECT count(*) FROM hosted_member WHERE room_id=95801 AND role='OBSERVER'")).isOne();
            s.execute("UPDATE hosted_member SET idle_until=now()-interval '1 minute' WHERE room_id=95801 AND user_id=4");
            s.execute("SELECT bzn_hosted_expire(95801)");
            assertThat(scalar(s, "SELECT count(host_id) FROM hosted_room WHERE room_id=95801")).isZero();
            c.commit();
        }
    }

    @Test
    void idleDoesNotVoteOrCancelPlayAndNormalFinishHonorsScheduledRemoval() throws SQLException {
        try (var c = connect(); var s = c.createStatement()) {
            hosted(s, 95802);
            c.setAutoCommit(false);
            s.execute("""
                    SELECT bzn_hosted_begin(95802,1,ARRAY[1,2,3]::bigint[]);
                    UPDATE hosted_member SET remove_after=true WHERE room_id=95802 AND user_id=2;
                    SELECT bzn_hosted_vote(95802,1,1,'STOP',NULL);
                    UPDATE hosted_vote SET deadline=now()-interval '1 second' WHERE room_id=95802;
                    UPDATE hosted_member SET idle_until=now()-interval '1 second' WHERE room_id=95802 AND user_id IN (1,3,4);
                    SELECT bzn_hosted_expire(95802)
                    """);
            assertThat(scalar(s, "SELECT count(*) FROM hosted_vote WHERE room_id=95802 AND status='EXPIRED'")).isOne();
            assertThat(scalar(s, "SELECT host_id FROM hosted_room WHERE room_id=95802 AND active")).isEqualTo(2);
            assertThat(scalar(s, "SELECT cardinality(players) FROM hosted_match WHERE room_id=95802 AND stage='PLAYING'"))
                    .isEqualTo(3);
            assertThat(scalar(s, "SELECT bzn_match_update(95802,1,0,1,'x','p',true)::int")).isZero();
            assertThat(scalar(s, "SELECT bzn_match_update(95802,1,0,2,'x','p',true)::int")).isOne();
            assertThat(scalar(s, "SELECT bzn_match_update(95802,1,0,2,'y','q',true)::int")).isZero();
            assertThat(scalar(s, "SELECT count(*) FROM hosted_removal WHERE room_id=95802 AND reason='SCHEDULED'")).isOne();
            assertThat(scalar(s, "SELECT count(*) FROM hosted_match WHERE room_id=95802 AND stage='FINISHED' "
                    + "AND private_state IS NULL AND public_state='x' AND version=1")).isOne();
            assertThat(scalar(s, "SELECT count(*) FROM hosted_room WHERE room_id=95802 AND NOT active AND host_id IS NULL"))
                    .isOne();
            c.commit();
        }
    }

    @Test
    void departedPlayerDoesNotBlockStopVote() throws SQLException {
        try (var c = connect(); var s = c.createStatement()) {
            hosted(s, 95830);
            c.setAutoCommit(false);
            s.execute("""
                    SELECT bzn_hosted_begin(95830,1,ARRAY[1,2,3]::bigint[]);
                    SELECT bzn_hosted_remove(95830,3,'EXIT')
                    """);
            assertThat(scalar(s, "SELECT count(*) FROM hosted_room WHERE room_id=95830 AND active AND abandon_at IS NULL"))
                    .isOne();
            assertThat(scalar(s, "SELECT bzn_hosted_vote(95830,1,1,'STOP',NULL)")).isZero();
            assertThat(scalar(s, "SELECT count(*) FROM hosted_vote WHERE room_id=95830 AND status='OPEN'")).isOne();
            assertThat(scalar(s, """
                    SELECT bzn_hosted_vote(95830,2,1,'YES',(SELECT vote_id FROM hosted_vote WHERE room_id=95830))
                    """)).isZero();
            assertThat(scalar(s, "SELECT count(*) FROM hosted_vote WHERE room_id=95830 AND status='APPROVED'")).isOne();
            assertThat(scalar(s, "SELECT count(*) FROM hosted_match WHERE room_id=95830 AND stage='STOPPED'")).isOne();
            assertThat(scalar(s, "SELECT count(*) FROM hosted_room WHERE room_id=95830 AND NOT active")).isOne();
            c.commit();
        }
    }

    @Test
    void lastHoldoutLeavingSettlesOpenStopVote() throws SQLException {
        try (var c = connect(); var s = c.createStatement()) {
            hosted(s, 95831);
            c.setAutoCommit(false);
            s.execute("""
                    SELECT bzn_hosted_begin(95831,1,ARRAY[1,2,3]::bigint[]);
                    SELECT bzn_hosted_vote(95831,1,1,'STOP',NULL);
                    SELECT bzn_hosted_vote(95831,2,1,'YES',(SELECT vote_id FROM hosted_vote WHERE room_id=95831))
                    """);
            assertThat(scalar(s, "SELECT count(*) FROM hosted_vote WHERE room_id=95831 AND status='OPEN'")).isOne();
            assertThat(scalar(s, "SELECT bzn_hosted_remove(95831,3,'EXIT')::int")).isOne();
            assertThat(scalar(s, "SELECT count(*) FROM hosted_vote WHERE room_id=95831 AND status='APPROVED'")).isOne();
            assertThat(scalar(s, "SELECT count(*) FROM hosted_match WHERE room_id=95831 AND stage='STOPPED'")).isOne();
            c.commit();
        }
    }

    @Test
    void soleRemainingPlayerStopsAtOnceButCannotRestartWithoutTheRoster() throws SQLException {
        try (var c = connect(); var s = c.createStatement()) {
            hosted(s, 95832);
            c.setAutoCommit(false);
            s.execute("""
                    SELECT bzn_hosted_begin(95832,1,ARRAY[1,2]::bigint[]);
                    SELECT bzn_hosted_remove(95832,2,'EXIT');
                    SAVEPOINT restart
                    """);
            // Mã khác 0 làm Java hoàn tác cả lệnh; ở đây hoàn tác bằng savepoint.
            assertThat(scalar(s, "SELECT bzn_hosted_vote(95832,1,1,'RESTART',NULL)")).isEqualTo(12);
            s.execute("ROLLBACK TO SAVEPOINT restart");
            assertThat(scalar(s, "SELECT bzn_hosted_act(95832,2,'YES',0,NULL,NULL,NULL,1,NULL,NULL,false,0,NULL)"))
                    .isEqualTo(4);
            assertThat(scalar(s, "SELECT bzn_hosted_vote(95832,1,1,'STOP',NULL)")).isZero();
            assertThat(scalar(s, "SELECT count(*) FROM hosted_vote WHERE room_id=95832 AND status='APPROVED'")).isOne();
            assertThat(scalar(s, "SELECT count(*) FROM hosted_match WHERE room_id=95832 AND stage='STOPPED'")).isOne();
            c.commit();
        }
    }

    @Test
    void absentRosterCanResumeBeforeAbandonmentAndCannotLeaveAnOrphanRoom() throws SQLException {
        try (var c = connect(); var s = c.createStatement()) {
            hosted(s, 95803);
            c.setAutoCommit(false);
            s.execute("""
                    SELECT bzn_hosted_begin(95803,1,ARRAY[1,2]::bigint[]);
                    UPDATE hosted_member SET idle_until=now()-interval '1 second' WHERE room_id=95803;
                    SELECT bzn_hosted_expire(95803)
                    """);
            assertThat(scalar(s, "SELECT count(abandon_at) FROM hosted_room WHERE room_id=95803 AND active")).isOne();
            assertThat(scalar(s, """
                    SELECT bzn_hosted_act(95803,2,'ENTER',0,'PLAYER',NULL,NULL,0,NULL,'Hai',false,0,NULL)
                    """)).isZero();
            assertThat(scalar(s, "SELECT count(*) FROM hosted_room WHERE room_id=95803 "
                    + "AND active AND abandon_at IS NULL AND host_id=2")).isOne();
            s.execute("""
                    SELECT bzn_hosted_remove(95803,2,'EXIT');
                    UPDATE hosted_room SET abandon_at=now()-interval '1 second' WHERE room_id=95803;
                    SELECT bzn_hosted_expire(95803)
                    """);
            assertThat(scalar(s, "SELECT count(*) FROM hosted_match WHERE room_id=95803 AND stage='ABANDONED'")).isOne();
            assertThat(scalar(s, "SELECT count(*) FROM hosted_room WHERE room_id=95803 AND NOT active "
                    + "AND host_id IS NULL AND abandon_at IS NULL")).isOne();
            c.commit();
        }
    }

    @Test
    void migrationCreatesPartitionsAroundToday() throws SQLException {
        try (Connection c = connect(); Statement s = c.createStatement();
             ResultSet rs = s.executeQuery("SELECT count(*) FROM pg_inherits WHERE inhparent = 'room_journal'::regclass")) {
            rs.next();
            assertThat(rs.getInt(1)).isGreaterThanOrEqualTo(9);
        }
    }

    @Test
    void batchAppendChecksSequenceOwnerAndAdmissionForEveryRow() throws SQLException {
        var ds = new PGSimpleDataSource();
        ds.setUrl(PG.getJdbcUrl());
        ds.setUser(PG.getUsername());
        ds.setPassword(PG.getPassword());
        var store = new JdbcJournalStore(ds);
        long room = 59001;
        store.createRoom(room);
        long epoch = store.fence(room, "batch-owner", 0).orElseThrow();
        var rows = java.util.stream.IntStream.range(0, 64)
                .mapToObj(i -> new JournalStore.Write(java.util.UUID.randomUUID(), (short) 1, new byte[]{(byte)i}))
                .toList();
        var invalid = List.of(rows.getFirst(), new JournalStore.Write(null, (short) 1, new byte[]{7}));
        assertThatThrownBy(() -> store.appendBatch(room, epoch, 0, invalid)).isInstanceOf(JournalUnavailableException.class);
        assertThat(store.head(room).orElseThrow().lastSeq()).isZero();
        assertThat(store.appendBatch(room, epoch, 0, rows)).hasValue(64);
        assertThat(store.appendBatch(room, epoch, 0, rows)).isEmpty();
        assertThat(store.appendBatch(room, epoch - 1, 64, rows)).isEmpty();
        var loaded = store.load(room, 0).orElseThrow();
        assertThat(loaded.entries()).extracting(JournalEntry::recordId)
                .isEqualTo(rows.stream().map(JournalStore.Write::recordId).toList());
        try (var c = connect(); var q = c.createStatement()) {
            q.execute("""
                    INSERT INTO room_module(room_id,module_id,rules_version,archetype,game_id,betting_ms,accepting)
                    VALUES(59001,'test',1,'round',1,1000,false)
                    """);
        }
        assertThatThrownBy(() -> store.appendBatch(room, epoch, 64, rows)).isInstanceOf(JournalAdmissionException.class);
        assertThat(store.head(room).orElseThrow().lastSeq()).isEqualTo(64);
    }

    @Test
    void instantBatchChecksOwnerAndRejectsNewSpinsButFinishesAcceptedOnesDuringDrain() throws SQLException {
        var ds = new PGSimpleDataSource();
        ds.setUrl(PG.getJdbcUrl());
        ds.setUser(PG.getUsername());
        ds.setPassword(PG.getPassword());
        var store = new JdbcJournalStore(ds);
        long room = 59002;
        store.createRoom(room);
        long epoch = store.fence(room, "spins", 0).orElseThrow();
        var requests = java.util.stream.IntStream.range(0, 64)
                .mapToObj(i -> new JournalStore.Write(java.util.UUID.randomUUID(), (short) 13, new byte[]{(byte)i}))
                .toList();
        var replies = requests.stream().map(r -> new JournalStore.Write(java.util.UUID.randomUUID(),
                (short) 14, r.payload())).toList();
        assertThat(store.appendBatch(room, epoch, 0, requests)).hasValue(64);
        try (var c = connect(); var q = c.createStatement()) {
            q.execute("""
                    INSERT INTO room_module(room_id,module_id,rules_version,archetype,game_id,betting_ms,accepting)
                    VALUES(59002,'instant-batch',1,'instant',1,0,false)
                    """);
        }
        assertThatThrownBy(() -> store.appendBatch(room, epoch, 64, requests)).isInstanceOf(JournalAdmissionException.class);
        assertThat(store.appendBatch(room, epoch + 1, 64, replies)).isEmpty();
        assertThat(store.appendBatch(room, epoch, 64, replies)).hasValue(128);
        assertThat(store.readAfter(room, 64)).extracting(JournalEntry::recordId)
                .isEqualTo(replies.stream().map(JournalStore.Write::recordId).toList());
    }

    @Test
    void sequenceStaysContinuousAcrossMidnight() throws SQLException {
        long room = 5001;
        try (Connection c = connect(); Statement s = c.createStatement()) {
            s.execute("SELECT bzn_journal_ensure_partitions('2026-12-31', 2)");
            long epoch = fence(c, room, "node-a", 0);
            assertThat(epoch).isEqualTo(1);
            s.execute("SET bzn.today_override = '2026-12-31'");
            for (long seq = 0; seq < 5; seq++) {
                assertThat(append(c, room, epoch, seq, "e" + seq)).isEqualTo(seq + 1);
            }
            s.execute("SET bzn.today_override = '2027-01-01'");
            for (long seq = 5; seq < 10; seq++) {
                assertThat(append(c, room, epoch, seq, "e" + seq)).isEqualTo(seq + 1);
            }
            s.execute("RESET bzn.today_override");
            List<Long> seqs = new ArrayList<>();
            List<String> partitions = new ArrayList<>();
            try (ResultSet rs = s.executeQuery("SELECT seq, tableoid::regclass::text FROM room_journal WHERE room_id = "
                    + room + " ORDER BY seq")) {
                while (rs.next()) {
                    seqs.add(rs.getLong(1));
                    partitions.add(rs.getString(2));
                }
            }
            assertThat(seqs).containsExactly(1L, 2L, 3L, 4L, 5L, 6L, 7L, 8L, 9L, 10L);
            assertThat(partitions).containsOnly("room_journal_20261231", "room_journal_20270101");
            // Ghi lại một seq đã có (ví dụ chủ cũ thử lại) bị từ chối bởi room_head, không phụ thuộc ngày.
            assertThat(append(c, room, epoch, 4, "dup")).isNull();
        }
    }

    @Test
    void placedRoomRejectsExpiredOwnerAndStaysInTheCellThatRecoveredIt() throws SQLException {
        long room = 5003;
        try (var c = connect(); var s = c.createStatement()) {
            s.execute("SELECT bzn_room_create(5003), bzn_node_renew('p-a', 'a', 30000), bzn_node_renew('p-b', 'b', 30000)");
            s.execute("SELECT bzn_place_room(5003, 'journal-one', 'a', 'b')");
            assertThat(fence(c, room, "p-b", 0)).isNull();
            assertThat(fence(c, room, "p-a", 0)).isEqualTo(1);
            assertThat(append(c, room, 1, 0, "before-loss")).isEqualTo(1);
            s.execute("UPDATE node_lease SET expires_at = clock_timestamp() - interval '1 second' WHERE node_id = 'p-a'");
            assertThat(append(c, room, 1, 1, "expired")).isNull();
            assertThat(fence(c, room, "p-b", 1)).isEqualTo(2);
            s.execute("SELECT bzn_node_renew('p-a', 'a', 30000)");
            assertThat(fence(c, room, "p-a", 2)).isNull();
            assertThat(append(c, room, 2, 1, "after-handoff")).isEqualTo(2);
            try (var rows = s.executeQuery("SELECT active_cell, placement_epoch FROM room_placement WHERE room_id = 5003")) {
                assertThat(rows.next()).isTrue();
                assertThat(rows.getString(1)).isEqualTo("b");
                assertThat(rows.getLong(2)).isEqualTo(2);
            }
        }
    }

    @Test
    void maintenanceDeniesNewIntentsButAllowsRecoveryAndResume() throws SQLException {
        try (var c = connect(); var s = c.createStatement()) {
            c.setAutoCommit(false);
            long epoch = fence(c, 5088, "manual-pause", 0);
            assertThat(append(c, 5088, epoch, 0, "accepted")).isEqualTo(1);
            s.execute("""
                    INSERT INTO room_module(room_id, module_id, rules_version, archetype, game_id, betting_ms, accepting)
                    VALUES (5088, 'manual', 1, 'manual', 1, 0, false)
                    """);
            try (var cmd = c.prepareStatement("""
                    SELECT bzn_journal_append(5088, 1, 1, gen_random_uuid(), ?::smallint, ''::bytea)
                    """)) {
                for (int kind : List.of(1, 13, 15)) {
                    var save = c.setSavepoint();
                    cmd.setInt(1, kind);
                    assertThatThrownBy(cmd::execute)
                            .isInstanceOfSatisfying(SQLException.class, e -> assertThat(e.getSQLState()).isEqualTo("BZ001"));
                    c.rollback(save);
                }
                cmd.setInt(1, 2);
                try (var result = cmd.executeQuery()) {
                    assertThat(result.next()).isTrue();
                    assertThat(result.getLong(1)).isEqualTo(2);
                }
            }
            s.execute("UPDATE room_module SET accepting=true WHERE room_id=5088");
            assertThat(append(c, 5088, epoch, 2, "resumed")).isEqualTo(3);
            c.rollback();
        }
    }

    @Test
    void delayedOrWrongTimelineRejectsNewIntentWithoutBlockingCommittedBet() throws SQLException {
        long room = 5004;
        try (var c = connect(); var s = c.createStatement()) {
            c.setAutoCommit(false);
            long epoch = fence(c, room, "test-dr", 0);
            assertThat(append(c, room, epoch, 0, "accepted-intent")).isEqualTo(1);
            s.execute("""
                    INSERT INTO dr_admission(reduced_bets_per_second, approved, observed_at, replayed_at, replayed_timeline)
                    SELECT 2, true, clock_timestamp(), clock_timestamp(), timeline_id + 1 FROM pg_control_checkpoint()
                    """);
            var beforeRejection = c.setSavepoint();
            assertThatThrownBy(() -> append(c, room, epoch, 1, "wrong-timeline"))
                    .isInstanceOfSatisfying(SQLException.class, e -> assertThat(e.getSQLState()).isEqualTo("BZ001"));
            c.rollback(beforeRejection);
            s.execute("UPDATE dr_admission SET replayed_timeline = (SELECT timeline_id FROM pg_control_checkpoint()), "
                    + "observed_at=clock_timestamp()-interval '4 sec', replayed_at=clock_timestamp()");
            beforeRejection = c.setSavepoint();
            assertThatThrownBy(() -> append(c, room, epoch, 1, "stale-sample"))
                    .isInstanceOfSatisfying(SQLException.class, e -> assertThat(e.getSQLState()).isEqualTo("BZ001"));
            c.rollback(beforeRejection);
            try (var result = s.executeQuery("""
                    SELECT bzn_journal_append(5004, 1, 1, gen_random_uuid(), 2::smallint, ''::bytea)
                    """)) {
                assertThat(result.next()).isTrue();
                assertThat(result.getLong(1)).isEqualTo(2);
            }
            c.rollback();
        }
    }

    @Test
    void oldOwnerCannotWriteAfterFenceAndNewOwnerSeesEverythingCommittedBefore() throws Exception {
        long room = 5002;
        try (Connection a = connect(); Connection b = connect()) {
            long epochA = fence(a, room, "node-a", 0);
            assertThat(append(a, room, epochA, 0, "a1")).isEqualTo(1);

            // A đang ghi (giữ khoá dòng room_head) đúng lúc B rào: B phải chờ A commit, rồi thấy bản ghi của A.
            a.setAutoCommit(false);
            assertThat(append(a, room, epochA, 1, "a2-in-flight")).isEqualTo(2);
            CompletableFuture<Long> fenceB = CompletableFuture.supplyAsync(() -> {
                try {
                    return fence(b, room, "node-b", epochA);
                } catch (SQLException e) {
                    throw new IllegalStateException(e);
                }
            });
            Thread.sleep(300);
            assertThat(fenceB).isNotDone();
            a.commit();
            a.setAutoCommit(true);
            long epochB = fenceB.get(10, TimeUnit.SECONDS);
            assertThat(epochB).isEqualTo(epochA + 1);

            // Phục hồi SAU khi rào: thấy đủ cả bản ghi đang dở của A.
            try (Statement s = b.createStatement();
                 ResultSet rs = s.executeQuery("SELECT max(seq) FROM room_journal WHERE room_id = " + room)) {
                rs.next();
                assertThat(rs.getLong(1)).isEqualTo(2);
            }
            // Mọi lần ghi của chủ cũ sau rào đều bị từ chối, trước cả khi chủ mới ghi gì.
            assertThat(append(a, room, epochA, 2, "a3-stale")).isNull();
            // Rào lần hai với thế hệ cũ cũng không được.
            assertThat(fence(a, room, "node-a", epochA)).isNull();
            assertThat(append(b, room, epochB, 2, "b1")).isEqualTo(3);
        }
    }
}
