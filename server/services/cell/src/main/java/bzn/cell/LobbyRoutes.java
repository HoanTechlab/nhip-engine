package bzn.cell;

import bzn.core.time.Clock;
import bzn.gateway.bus.NatsHeaders;
import bzn.gateway.bus.Subjects;
import bzn.protocol.client.v1alpha1.Envelope;
import bzn.protocol.client.v1alpha1.LobbyListRequest;
import bzn.protocol.client.v1alpha1.LobbyListResponse;
import bzn.protocol.client.v1alpha1.LobbyRoom;
import bzn.protocol.client.v1alpha1.RoomAvailability;
import bzn.protocol.client.v1alpha1.RoomChatEvent;
import bzn.protocol.client.v1alpha1.RoomChatRequest;
import bzn.protocol.client.v1alpha1.SystemOp;
import bzn.protocol.common.v1alpha1.Error;
import bzn.protocol.common.v1alpha1.ErrorCode;
import bzn.protocol.internal.lobby.v1alpha1.GatewayPresence;
import com.google.protobuf.InvalidProtocolBufferException;
import io.nats.client.Connection;
import io.nats.client.Dispatcher;
import io.nats.client.Message;
import java.sql.ResultSet;
import java.sql.SQLException;
import javax.sql.DataSource;

/** Một người có thể có nhiều phiên. Chỉ gateway xác thực mới đặt các header nội bộ. */
public final class LobbyRoutes implements AutoCloseable {
    private static final int PAGE = 50;
    private static final String LIST = """
            SELECT m.room_id, m.module_id, m.game_id,
                   CASE WHEN d.room_id IS NULL THEN m.archetype ELSE 'table' END AS archetype,
                   m.rules_version, m.accepting, m.notice,
                   m.jackpot_id, m.fee_code, coalesce(d.finished,m.completed_rounds) AS completed_rounds,
                   m.cancelled_rounds, s.capacity,
                   l.expires_at > statement_timestamp() AS live, f.room_id IS NOT NULL AS fault,
                   (SELECT bzn_dr_admission_state()) AS admission
              FROM game_room_catalog m JOIN room_head h USING(room_id)
              LEFT JOIN room_seating s USING(room_id)
              LEFT JOIN duel_table d USING(room_id)
              LEFT JOIN node_lease l ON l.node_id=h.owner_node
              LEFT JOIN room_faulted f ON f.room_id=m.room_id
             WHERE m.room_id > ? ORDER BY m.room_id LIMIT ?
            """;
    private static final String CHAT = """
            WITH available AS (
                SELECT m.room_id FROM room_module m JOIN room_head h USING(room_id)
                JOIN node_lease l ON l.node_id=h.owner_node
                WHERE m.room_id=? AND m.accepting AND l.expires_at > statement_timestamp()
                  AND NOT EXISTS (SELECT 1 FROM room_faulted f WHERE f.room_id=m.room_id)
            ), admitted AS (
                INSERT INTO lobby_chat_clock AS c(user_id, sent_at)
                SELECT ?, clock_timestamp() FROM available
                ON CONFLICT(user_id) DO UPDATE SET sent_at=excluded.sent_at
                WHERE c.sent_at <= excluded.sent_at - interval '1 second' RETURNING user_id
            )
            SELECT EXISTS (SELECT FROM available), EXISTS (SELECT FROM admitted)
            """;
    private final Connection nats;
    private final DataSource db;
    private final Clock clock;
    private final LobbyPresence presence = new LobbyPresence();
    private final Dispatcher updates;
    private final Dispatcher commands;
    private final RoomReports reports;

    public LobbyRoutes(Connection nats, DataSource db, Clock clock) {
        this.nats = nats;
        this.db = db;
        this.clock = clock;
        updates = nats.createDispatcher(message -> {
            try {
                presence.accept(GatewayPresence.parseFrom(message.getData()), clock.nanos());
            } catch (InvalidProtocolBufferException ignored) {
                // Bản tin đầy đủ tiếp theo sẽ thay thế ảnh cũ.
            }
        });
        updates.subscribe(Subjects.PRESENCE);
        commands = nats.createDispatcher(this::onRequest);
        commands.subscribe(Subjects.LOBBY, "lobby-workers");
        reports = new RoomReports(db);
        reports.start();
    }

    private void onRequest(Message message) {
        String inbox = message.getReplyTo();
        if (inbox == null) {
            return;
        }
        Envelope response;
        try {
            long user = RequestUser.parse(message);
            var frame = Envelope.parseFrom(message.getData());
            if (frame.getFlags() != 0) {
                throw new IllegalArgumentException();
            }
            response = switch (frame.getOp()) {
                case SystemOp.SYSTEM_OP_LOBBY_LIST_VALUE -> list(frame);
                case SystemOp.SYSTEM_OP_TABLE_VALUE -> DuelTable.handle(db, message, frame, user);
                case SystemOp.SYSTEM_OP_ROOM_SEATS_VALUE -> RoomSeats.handle(db, message, frame, user);
                case SystemOp.SYSTEM_OP_ROOM_CHAT_VALUE -> chat(message, frame, user);
                default -> error(ErrorCode.ERROR_CODE_INVALID_ARGUMENT);
            };
        } catch (InvalidProtocolBufferException | IllegalArgumentException e) {
            response = error(ErrorCode.ERROR_CODE_INVALID_ARGUMENT);
        } catch (SQLException e) {
            response = error(ErrorCode.ERROR_CODE_UNAVAILABLE);
        }
        nats.publish(inbox, response.toByteArray());
    }

    private Envelope list(Envelope frame) throws SQLException, InvalidProtocolBufferException {
        long after = LobbyListRequest.parseFrom(frame.getBody()).getAfterRoomId();
        if (frame.getRoom() != 0 || after < 0) {
            return error(ErrorCode.ERROR_CODE_INVALID_ARGUMENT);
        }
        var counts = presence.counts(clock.nanos());
        var result = LobbyListResponse.newBuilder().setOnlinePlayers(counts.online());
        try (var c = db.getConnection(); var query = c.prepareStatement(LIST)) {
            query.setLong(1, after);
            query.setInt(2, PAGE + 1);
            try (var r = query.executeQuery()) {
                while (r.next()) {
                    if (result.getRoomsCount() == PAGE) {
                        result.setNextAfterRoomId(result.getRooms(PAGE - 1).getRoomId());
                        break;
                    }
                    long room = r.getLong("room_id");
                    result.addRooms(LobbyRoom.newBuilder().setRoomId(room).setModuleId(r.getString("module_id"))
                            .setArchetype(r.getString("archetype")).setGameId(r.getLong("game_id"))
                            .setRulesVersion(r.getInt("rules_version")).setNotice(r.getString("notice"))
                            .setSeatCapacity(r.getInt("capacity"))
                            .setJackpotId(r.getLong("jackpot_id"))
                            .setFeeCode(java.util.Objects.requireNonNullElse(r.getString("fee_code"), ""))
                            .setCompletedRounds(r.getLong("completed_rounds")).setCancelledRounds(r.getLong("cancelled_rounds"))
                            .setAvailability(availability(r)).setOnlinePlayers(counts.rooms().getOrDefault(room, 0)));
                }
            }
        }
        return Envelope.newBuilder().setBody(result.build().toByteString()).build();
    }

    private static RoomAvailability availability(ResultSet r) throws SQLException {
        if (r.getBoolean("fault")) {
            return RoomAvailability.ROOM_AVAILABILITY_FAULTED;
        }
        if (!r.getBoolean("live")) {
            return RoomAvailability.ROOM_AVAILABILITY_OFFLINE;
        }
        boolean money = !"state".equals(r.getString("archetype"));
        if (!r.getBoolean("accepting") || money && "blocked".equals(r.getString("admission"))) {
            return RoomAvailability.ROOM_AVAILABILITY_MAINTENANCE;
        }
        return money && "limited".equals(r.getString("admission"))
                ? RoomAvailability.ROOM_AVAILABILITY_LIMITED : RoomAvailability.ROOM_AVAILABILITY_ONLINE;
    }

    private Envelope chat(Message message, Envelope frame, long user)
            throws SQLException, InvalidProtocolBufferException {
        long room = frame.getRoom();
        if (room <= 0 || !Long.toString(room).equals(message.getHeaders().getFirst(NatsHeaders.JOINED_ROOM))) {
            return error(ErrorCode.ERROR_CODE_PERMISSION_DENIED);
        }
        String raw = RoomChatRequest.parseFrom(frame.getBody()).getText();
        String text = raw.strip();
        if (text.isEmpty() || text.codePointCount(0, text.length()) > 240 || raw.codePoints().anyMatch(Character::isISOControl)) {
            return error(ErrorCode.ERROR_CODE_INVALID_ARGUMENT);
        }
        try (var c = db.getConnection(); var query = c.prepareStatement(CHAT)) {
            query.setLong(1, room);
            query.setLong(2, user);
            try (var r = query.executeQuery()) {
                if (!r.next() || !r.getBoolean(1)) {
                    return error(ErrorCode.ERROR_CODE_UNAVAILABLE);
                }
                if (!r.getBoolean(2)) {
                    return error(ErrorCode.ERROR_CODE_RATE_LIMITED);
                }
            }
        }
        var event = RoomChatEvent.newBuilder().setRoomId(room).setUserId(user).setText(text).build();
        var out = Envelope.newBuilder().setOp(SystemOp.SYSTEM_OP_CHAT_EVENT_VALUE).setRoom(room)
                .setBody(event.toByteString()).build();
        nats.publish(Subjects.roomOut(room), out.toByteArray());
        return Envelope.getDefaultInstance();
    }

    static Envelope error(ErrorCode code) {
        return Envelope.newBuilder().setError(Error.newBuilder().setCode(code)
                .setRetryAfterMs(code == ErrorCode.ERROR_CODE_RATE_LIMITED ? 1_000 : 0)).build();
    }

    @Override
    public void close() {
        reports.close();
        nats.closeDispatcher(commands);
        nats.closeDispatcher(updates);
    }
}
