package bzn.cell;

import static bzn.cell.HostedRooms.query;
import static bzn.cell.RoomControlFixture.request;
import static bzn.cell.RoomControlFixture.send;
import static bzn.protocol.client.v1alpha1.RoomOperation.*;
import static bzn.protocol.client.v1alpha1.RoomRole.*;
import static bzn.protocol.common.v1alpha1.ErrorCode.ERROR_CODE_STALE_STATE;
import static org.assertj.core.api.Assertions.assertThat;

import bzn.core.id.Uuid7Generator;
import bzn.core.time.Clock;
import bzn.journal.JournalSchema;
import bzn.protocol.client.v1alpha1.RoomControl;
import bzn.protocol.client.v1alpha1.RoomEntry;
import bzn.protocol.client.v1alpha1.RoomOperation;
import bzn.protocol.client.v1alpha1.RoomView;
import bzn.protocol.client.v1alpha1.StateCommand;
import bzn.protocol.spy.v1.Board;
import bzn.testkit.containers.BznContainers;
import com.google.protobuf.ByteString;
import io.nats.client.Nats;
import java.io.DataOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.postgresql.ds.PGSimpleDataSource;

/** Thử trên PostgreSQL ghi bền. Mỗi lần chỉ dừng đúng JVM con đã báo đứng tại biên ghi. */
final class HostedProcessRecoveryTest {
    @TempDir Path scratch;
    private final Uuid7Generator ids = Uuid7Generator.system();
    private final PGSimpleDataSource db = new PGSimpleDataSource();
    private static final String CLUE = "Một buổi chiều";
    private static final RoomControl VIEW = op(ROOM_OPERATION_VIEW);

    private static RoomControl op(RoomOperation operation) {
        return RoomControl.newBuilder().setOperation(operation).build();
    }

    @Test void handOffAtClueDeadlineAcrossProcessDeaths() throws Exception {
        try (var pg = BznContainers.postgresDurable(1, "64MB"); var broker = BznContainers.nats()) {
            pg.start();
            broker.start();
            db.setUrl(pg.getJdbcUrl());
            db.setUser(pg.getUsername());
            db.setPassword(pg.getPassword());
            JournalSchema.migrate(db);
            String url = BznContainers.natsUrl(broker);
            try (var c = db.getConnection(); var q = c.createStatement()) {
                q.execute("""
                        SET lock_timeout='3s';
                        INSERT INTO node_lease(node_id,cell,expires_at)
                            VALUES ('n1','a',now()+interval '1 hour'),('n2','a',now()+interval '1 hour');
                        INSERT INTO room_head(room_id,owner_node,owner_epoch)
                            SELECT n,'n1',1 FROM generate_series(1,4) n;
                        INSERT INTO room_module(room_id,module_id,rules_version,archetype,game_id,betting_ms)
                            SELECT room_id,'spy',6,'state',0,0 FROM room_head;
                        INSERT INTO room_seating(room_id,capacity,hold_ms) SELECT room_id,3,15000 FROM room_head;
                        SELECT bzn_enable_hosted(room_id,300) FROM room_head;
                        """);
                var bus = Nats.connect(url);
                try {
                    exercise(c, bus, url, 1, false, false);
                    exercise(c, bus, url, 2, false, true);
                    exercise(c, bus, url, 3, true, false);
                    exercise(c, bus, url, 4, true, true);
                } finally {
                    bus.close();
                }
            }
        }
    }

    private record Game(Map<Long, String> members, Map<Long, ByteString> hands, long speaker, RoomControl move) {}

    private Game start(io.nats.client.Connection bus, long room) throws Exception {
        var games = Map.of(room, TurnWriter.spy(room, true));
        try (var rooms = new HostedRooms(db, bus, games, false)) {
            var members = new LinkedHashMap<Long, String>();
            long host = room * 10 + 21;
            for (long user = host; user < host + 4; user++) {
                var entry = RoomControl.newBuilder().setOperation(ROOM_OPERATION_OPEN).setNickname("Bạn " + user)
                        .setRole(user == host + 3 ? ROOM_ROLE_OBSERVER : ROOM_ROLE_PLAYER)
                        .setEntry(RoomEntry.newBuilder().setRequestId(ids.next().toString())
                                .setModuleId("spy").setRulesVersion(6).setFirstRoom(room).setRoomCount(1)).build();
                var member = send(rooms, user, user == host ? 0 : room, null, entry).getMembershipId();
                members.put(user, member);
                if (user == host + 1 || user == host + 2) {
                    send(rooms, user, room, member, op(ROOM_OPERATION_READY));
                }
            }
            var first = send(rooms, host, room, members.get(host), op(ROOM_OPERATION_START)).getCurrent();
            assertThat(first.getTurn()).isOne();
            var hands = new LinkedHashMap<Long, ByteString>();
            for (var user : members.keySet()) {
                var hand = send(rooms, user, room, members.get(user), VIEW).getPersonalState();
                assertThat(hand.isEmpty()).isEqualTo(user == host + 3);
                hands.put(user, hand);
            }
            // Hai từ khác nhau giữa các vai, cùng ảnh trống riêng cho người xem.
            assertThat(hands.values().stream().distinct().count()).isEqualTo(3);
            var move = RoomControl.newBuilder().setOperation(ROOM_OPERATION_PLAY).setMatch(first.getMatch())
                    .setPlay(StateCommand.newBuilder().setActionId(ids.next().toString()).setCommand(1)
                            .setExpectedVersion(first.getVersion()).setTurn(first.getTurn())
                            .setPayload(ByteString.copyFromUtf8(CLUE))).build();
            return new Game(members, hands, first.getTurnPlayer(), move);
        }
    }

    private static void await(Process child, Path log, String marker) throws Exception {
        long limit = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
        while (child.isAlive() && System.nanoTime() < limit) {
            if (Files.readString(log).contains(marker)) return;
            Thread.sleep(5);
        }
        throw new AssertionError("Thiếu " + marker + " trong tiến trình thử\n" + Files.readString(log));
    }

    private static long number(Connection c, String sql, Object... args) throws Exception {
        try (var q = query(c, sql, args); var rows = q.executeQuery()) {
            assertThat(rows.next()).as(sql).isTrue();
            return rows.getLong(1);
        }
    }

    private long crash(Connection c, String url, long room, Game game, boolean timeout, boolean after)
            throws Exception {
        var log = scratch.resolve("turn-" + room + ".log");
        var child = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp", System.getProperty("java.class.path"), TurnWriter.class.getName())
                .redirectErrorStream(true).redirectOutput(log.toFile()).start();
        try (var out = new DataOutputStream(child.getOutputStream())) {
            out.writeBoolean(timeout);
            out.writeBoolean(after);
            out.writeUTF(db.getUrl());
            out.writeUTF(db.getUser());
            out.writeUTF(db.getPassword());
            out.writeUTF(url);
            out.writeLong(room);
            out.writeLong(game.speaker());
            out.writeUTF(game.members().get(game.speaker()));
            game.move().writeDelimitedTo(out);
            out.flush();
            await(child, log, "TURN_READY");
            // Rút ngắn đúng lượt đầu trong dữ liệu thử. Tất cả thời điểm bên dưới cùng đồng hồ PostgreSQL.
            long due = number(c, """
                    UPDATE hosted_match SET due_ms=floor(extract(epoch FROM clock_timestamp())*1000)::bigint+?
                    WHERE room_id=? AND version=0 RETURNING due_ms
                    """, timeout ? 250 : 2000, room);
            out.write(1);
            out.flush();
            await(child, log, "TURN_BARRIER");
            assertThat(number(c, "SELECT version FROM hosted_match WHERE room_id=?", room)).isEqualTo(after ? 1 : 0);
            if (!timeout) {
                try (var sleep = query(c, "SELECT pg_sleep(greatest(0,? / 1000.0-extract(epoch FROM clock_timestamp())))",
                        due - 30)) {
                    sleep.execute();
                }
            }
            assertThat(child.isAlive()).isTrue();
            assertThat(child.destroyForcibly().waitFor(5, TimeUnit.SECONDS)).isTrue();
            assertThat(child.exitValue()).isNotZero();
            return due;
        } finally {
            if (child.isAlive()) child.destroyForcibly().waitFor(5, TimeUnit.SECONDS);
        }
    }

    private void exercise(Connection c, io.nats.client.Connection bus, String url, long room,
                          boolean timeout, boolean after) throws Exception {
        var game = start(bus, room);
        long due = crash(c, url, room, game, timeout, after);
        long delta = number(c, """
                UPDATE room_head SET owner_node='n2',owner_epoch=owner_epoch+1
                WHERE room_id=? AND owner_node='n1' AND owner_epoch=1
                RETURNING floor(extract(epoch FROM clock_timestamp())*1000)::bigint-?
                """, room, due);
        assertThat(delta).isBetween(-100L, 1500L);
        long persisted = number(c, "SELECT due_ms FROM hosted_match WHERE room_id=?", room);
        if (after) assertThat(persisted).isGreaterThan(due);
        else assertThat(persisted).isEqualTo(due);
        var bindings = Map.of(room, TurnWriter.spy(room, false));
        try (var loop = new MatchLoop(db, bus, bindings, "n2", () -> true, Clock.system());
                var rooms = new HostedRooms(db, bus, bindings, false)) {
            assertThat(loop.realtime(room)).isFalse();
            long limit = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (number(c, "SELECT version FROM hosted_match WHERE room_id=?", room) == 0
                    && System.nanoTime() < limit) Thread.sleep(10);
            boolean accepted = after && !timeout;
            long speaker = game.speaker();
            String member = game.members().get(speaker);
            var replay = request(rooms, speaker, room, member, game.move());
            if (accepted) {
                assertThat(replay.hasError()).isFalse();
                assertThat(RoomView.parseFrom(replay.getBody()).getReceipt().getVersion()).isOne();
            } else {
                assertThat(replay.getError().getCode()).isEqualTo(ERROR_CODE_STALE_STATE);
            }
            var current = send(rooms, speaker, room, member, VIEW).getCurrent();
            assertThat(current.getVersion()).isOne();
            assertThat(current.getTurn()).isEqualTo(2);
            if (after) assertThat(current.getTurnDeadlineMs()).isEqualTo(persisted);
            assertThat(current.getTurnDeadlineMs()).isGreaterThan(due);
            var board = Board.parseFrom(current.getPublicState());
            assertThat(board.getCluesCount()).isOne();
            assertThat(board.getClues(0).getPlayer()).isEqualTo(speaker);
            assertThat(board.getClues(0).getText()).isEqualTo(accepted ? CLUE : "");
            for (var user : game.members().keySet()) {
                var view = send(rooms, user, room, game.members().get(user), VIEW);
                assertThat(view.getCurrent()).isEqualTo(current);
                assertThat(view.getPersonalState()).isEqualTo(game.hands().get(user));
            }
            assertThat(number(c, "SELECT count(*) FROM hosted_action WHERE room_id=?", room)).isEqualTo(accepted ? 1 : 0);
            assertThat(number(c, "SELECT count(*) FROM hosted_frame WHERE room_id=?", room)).isEqualTo(2);
            assertThat(number(c, """
                    SELECT count(*) FROM hosted_frame WHERE room_id=? AND version=1 AND public_state=?
                    """, room, current.getPublicState().toByteArray())).isOne();
            System.out.printf("TURN_RECOVERY timeout=%b after=%b handoffMs=%d accepted=%b%n",
                    timeout, after, delta, accepted);
        }
    }
}
