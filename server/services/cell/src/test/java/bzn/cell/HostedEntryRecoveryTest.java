package bzn.cell;

import static bzn.protocol.client.v1alpha1.RoomOperation.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import bzn.cluster.room.StateRules;
import bzn.core.id.Uuid7Generator;
import bzn.gateway.bus.NatsHeaders;
import bzn.journal.JournalSchema;
import bzn.protocol.client.v1alpha1.Envelope;
import bzn.protocol.client.v1alpha1.RoomControl;
import bzn.protocol.client.v1alpha1.RoomEntry;
import bzn.protocol.client.v1alpha1.RoomRole;
import bzn.protocol.client.v1alpha1.RoomView;
import bzn.protocol.client.v1alpha1.StateCommand;
import bzn.protocol.client.v1alpha1.SystemOp;
import bzn.testkit.containers.BznContainers;
import io.nats.client.Nats;
import io.nats.client.impl.Headers;
import io.nats.client.impl.NatsMessage;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Map;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;

/** Cắt đúng kết nối PostgreSQL ở ranh giới ghi, không dùng dữ liệu hoặc dịch vụ bên ngoài. */
final class HostedEntryRecoveryTest {
    private final Uuid7Generator ids = Uuid7Generator.system();
    private static final class Counter implements StateRules.Timed, StateRules.HostStart {
        @Override public int minimumPlayers() { return 2; }
        @Override public byte[] initialState() { return new byte[] {0}; }
        @Override public Turn turn(byte[] state) { return new Turn(state[0] + 1, 21L, 60000); }
        @Override public byte[] timeout(byte[] state) { return new byte[] {9}; }
        @Override public Transition apply(byte[] state, long user, int command, byte[] payload) {
            return new Transition(new byte[] {(byte) (state[0] + 1)}, new byte[0]);
        }
        @Override public boolean finished(byte[] state) { return state[0] >= 9; }
        @Override public byte[] view(byte[] state) { return state.clone(); }
    }

    private enum Cut { BEFORE, AFTER }
    private static final class TestDb extends PGSimpleDataSource {
        private final transient Thread caller = Thread.currentThread();
        private transient Cut next;
        @Override public Connection getConnection() throws SQLException {
            var db = super.getConnection();
            if (caller != Thread.currentThread() || next == null) return db;
            Cut when = next;
            next = null;
            return (Connection) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] {Connection.class},
                    (proxy, method, args) -> {
                        if (method.getName().equals("commit")) {
                            if (when == Cut.AFTER) db.commit();
                            db.close();
                            throw new SQLException("Đứt kết nối ở biên giao dịch");
                        }
                        try {
                            return method.invoke(db, args);
                        } catch (InvocationTargetException e) {
                            throw e.getCause();
                        }
                    });
        }
    }

    private RoomControl open(String name) {
        return RoomControl.newBuilder().setOperation(ROOM_OPERATION_OPEN).setRole(RoomRole.ROOM_ROLE_PLAYER)
                .setNickname(name).setEntry(RoomEntry.newBuilder().setFirstRoom(2).setRoomCount(1)
                        .setRequestId(ids.next().toString()).setModuleId("counter").setRulesVersion(1)).build();
    }

    private static RoomView send(HostedRooms rooms, long user, long id, String member, RoomControl command)
            throws Exception {
        var headers = new Headers();
        headers.add(NatsHeaders.USER, Long.toString(user));
        if (member != null) {
            headers.add(NatsHeaders.JOINED_ROOM, Long.toString(id));
            headers.add(NatsHeaders.MEMBERSHIP, member);
        }
        var message = NatsMessage.builder().subject("test.entry").headers(headers).data(new byte[0]).build();
        var frame = Envelope.newBuilder().setRoom(id).setOp(SystemOp.SYSTEM_OP_ROOM_CONTROL_VALUE)
                .setBody(command.toByteString()).build();
        var response = rooms.handle(message, frame, user);
        assertThat(response.hasError()).as(response.getError().toString()).isFalse();
        return RoomView.parseFrom(response.getBody());
    }

    @Test void migrateThenRetryAfterLosingConnectionEitherSideOfCommit() throws Exception {
        try (var pg = BznContainers.postgres(); var broker = BznContainers.nats()) {
            pg.start();
            broker.start();
            var ds = new TestDb();
            ds.setUrl(pg.getJdbcUrl());
            ds.setUser(pg.getUsername());
            ds.setPassword(pg.getPassword());
            Flyway.configure().dataSource(ds).locations(JournalSchema.LOCATION).table("flyway_journal_history")
                    .target("29").load().migrate();
            try (var c = ds.getConnection(); var q = c.createStatement()) {
                q.execute("""
                        INSERT INTO node_lease(node_id,cell,expires_at)
                            VALUES ('n1','a',now()+interval '1 hour'),('n2','a',now()+interval '1 hour');
                        INSERT INTO room_head(room_id,owner_node,owner_epoch) VALUES (1,'n1',1),(2,'n1',1);
                        INSERT INTO room_module(room_id,module_id,rules_version,archetype,game_id,betting_ms)
                            SELECT room_id,'counter',1,'state',0,0 FROM room_head;
                        INSERT INTO room_seating(room_id,capacity,hold_ms) SELECT room_id,2,15000 FROM room_head;
                        SELECT bzn_enable_hosted(1,300);
                        SELECT bzn_enable_hosted(2,300);
                        SELECT bzn_hosted_act(1,99,'CREATE',0,'PLAYER',NULL,NULL,0,NULL,'Cũ',false,0,NULL);
                        """);
                JournalSchema.migrate(ds);
                JournalSchema.migrate(ds);
                try (var check = q.executeQuery("SELECT nickname FROM hosted_member WHERE room_id=1 AND user_id=99")) {
                    assertThat(check.next()).isTrue();
                    assertThat(check.getString(1)).isEqualTo("Cũ");
                }
                // Hai lần đổi ngược nhau giữa hai lần phát vẫn phải gỡ ảnh mà khách đã đọc ở giữa.
                q.executeUpdate("UPDATE hosted_room SET directory_dirty=false,published=revision WHERE room_id=1");
                q.executeUpdate("UPDATE hosted_room SET invite_only=true,revision=revision+1 WHERE room_id=1");
                q.executeUpdate("UPDATE hosted_room SET invite_only=false,revision=revision+1 WHERE room_id=1");
                try (var check = q.executeQuery("SELECT directory_dirty FROM hosted_room WHERE room_id=1")) {
                    check.next();
                    assertThat(check.getBoolean(1)).isTrue();
                }
                q.executeUpdate("UPDATE hosted_room SET invite_only=true,revision=revision+1 WHERE room_id=1");
                q.executeUpdate("UPDATE hosted_room SET directory_dirty=false,published=revision WHERE room_id=1");
                q.executeUpdate("UPDATE hosted_room SET revision=revision+1 WHERE room_id=1");
                try (var check = q.executeQuery("SELECT directory_dirty FROM hosted_room WHERE room_id=1")) {
                    check.next();
                    assertThat(check.getBoolean(1)).isFalse();
                }
                var games = Map.of(2L, new HostedRooms.Binding("counter", null, new Counter()));
                var create = open("An");
                var enter = open("Bình");
                String host;
                RoomControl move;
                var primary = Nats.connect(BznContainers.natsUrl(broker));
                try (var rooms = new HostedRooms(ds, primary, games, false)) {
                    ds.next = Cut.BEFORE;
                    assertThatThrownBy(() -> send(rooms, 21, 0, null, create)).isInstanceOf(SQLException.class);
                    try (var check = q.executeQuery("SELECT host_id FROM hosted_room WHERE room_id=2")) {
                        check.next();
                        assertThat(check.getObject(1)).isNull();
                    }
                    ds.next = Cut.AFTER;
                    assertThatThrownBy(() -> send(rooms, 21, 0, null, create)).isInstanceOf(SQLException.class);
                    var view = send(rooms, 21, 0, null, create);
                    host = view.getMembershipId();
                    assertThat(view.getMembersCount()).isOne();
                    var guest = send(rooms, 22, 2, null, enter);
                    send(rooms, 22, 2, guest.getMembershipId(),
                            RoomControl.newBuilder().setOperation(ROOM_OPERATION_READY).build());
                    var first = send(rooms, 21, 2, host,
                            RoomControl.newBuilder().setOperation(ROOM_OPERATION_START).build()).getCurrent();
                    move = RoomControl.newBuilder().setOperation(ROOM_OPERATION_PLAY).setMatch(first.getMatch())
                            .setPlay(StateCommand.newBuilder().setCommand(1).setActionId(ids.next().toString())
                                    .setExpectedVersion(first.getVersion()).setTurn(first.getTurn())).build();
                    ds.next = Cut.BEFORE;
                    assertThatThrownBy(() -> send(rooms, 21, 2, host, move)).isInstanceOf(SQLException.class);
                    assertThat(send(rooms, 21, 0, null, create).getCurrent().getVersion()).isZero();
                    ds.next = Cut.AFTER;
                    assertThatThrownBy(() -> send(rooms, 21, 2, host, move)).isInstanceOf(SQLException.class);
                } finally {
                    primary.close();
                }
                q.executeUpdate("UPDATE room_head SET owner_node='n2',owner_epoch=2 WHERE room_id=2");
                var secondary = Nats.connect(BznContainers.natsUrl(broker));
                try (var rooms = new HostedRooms(ds, secondary, games, false)) {
                    var replay = send(rooms, 21, 0, null, create);
                    assertThat(replay.getMembershipId()).isEqualTo(host);
                    assertThat(replay.getMembersCount()).isEqualTo(2);
                    var repeated = send(rooms, 21, 2, host, move);
                    assertThat(repeated.getReceipt().getVersion()).isOne();
                    assertThat(repeated.getCurrent().getTurn()).isEqualTo(2);
                    assertThat(repeated.getCurrent().getTurnDeadlineMs()).isEqualTo(replay.getCurrent().getTurnDeadlineMs());
                    assertThat(repeated.getCurrent().getPublicState().toByteArray()).containsExactly(1);
                } finally {
                    secondary.close();
                }
                q.executeUpdate("""
                        INSERT INTO hosted_entry(user_id,request_id,fingerprint,room_id,group_id,membership_id,created_at)
                        SELECT user_id,uuidv7(interval '-3 hours'),fingerprint,room_id,group_id,membership_id,
                               now()-interval '3 hours' FROM hosted_entry
                        """);
                assertThat(HostedEntry.prune(c)).isFalse();
                try (var check = q.executeQuery("SELECT count(*) FROM hosted_entry")) {
                    check.next();
                    assertThat(check.getInt(1)).isEqualTo(2);
                }
            }
        }
    }
}
