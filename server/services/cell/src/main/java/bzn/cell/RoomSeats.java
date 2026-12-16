package bzn.cell;

import bzn.core.id.Uuid7;
import bzn.gateway.bus.NatsHeaders;
import bzn.protocol.client.v1alpha1.Envelope;
import bzn.protocol.client.v1alpha1.RoomSeat;
import bzn.protocol.client.v1alpha1.SeatAction;
import bzn.protocol.client.v1alpha1.SeatRequest;
import bzn.protocol.client.v1alpha1.SeatSnapshot;
import bzn.protocol.common.v1alpha1.ErrorCode;
import com.google.protobuf.InvalidProtocolBufferException;
import io.nats.client.Message;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.UUID;
import javax.sql.DataSource;

/** Mã giữ ghế gắn tài khoản và lần đặt. Không trả mã hay danh tính của người khác. */
final class RoomSeats {
    private RoomSeats() {}

    static Envelope handle(DataSource db, Message message, Envelope frame, long user)
            throws SQLException, InvalidProtocolBufferException {
        long room = frame.getRoom();
        if (room <= 0 || !Long.toString(room).equals(message.getHeaders().getFirst(NatsHeaders.JOINED_ROOM))) {
            return LobbyRoutes.error(ErrorCode.ERROR_CODE_PERMISSION_DENIED);
        }
        var req = SeatRequest.parseFrom(frame.getBody());
        var action = req.getAction();
        if (action == SeatAction.UNRECOGNIZED || action == SeatAction.SEAT_ACTION_UNSPECIFIED) {
            throw new IllegalArgumentException();
        }
        try (var c = db.getConnection()) {
            c.setAutoCommit(false);
            if (!RequestUser.allowed(c, user, message)) return LobbyRoutes.error(ErrorCode.ERROR_CODE_PERMISSION_DENIED);
            if (!HostedRooms.allowed(c, message, room, user, action == SeatAction.SEAT_ACTION_LIST, true)) {
                return LobbyRoutes.error(ErrorCode.ERROR_CODE_PERMISSION_DENIED);
            }
            int capacity;
            int hold;
            boolean available;
            boolean paid;
            try (var policy = c.prepareStatement("""
                    SELECT s.capacity,s.hold_ms,
                           m.accepting AND l.expires_at > clock_timestamp() AND f.room_id IS NULL
                             AND ((m.archetype='state' AND NOT EXISTS (SELECT FROM duel_table t WHERE t.room_id=s.room_id))
                                  OR bzn_dr_admission_state()<>'blocked'),
                           EXISTS (SELECT FROM duel_table t WHERE t.room_id=s.room_id)
                    FROM room_seating s JOIN room_module m USING(room_id) JOIN room_head h USING(room_id)
                    LEFT JOIN node_lease l ON l.node_id=h.owner_node
                    LEFT JOIN room_faulted f ON f.room_id=s.room_id
                    WHERE s.room_id=? FOR UPDATE OF s FOR SHARE OF m
                    """)) {
                policy.setLong(1, room);
                try (var rows = policy.executeQuery()) {
                    if (!rows.next()) return LobbyRoutes.error(ErrorCode.ERROR_CODE_NOT_FOUND);
                    capacity = rows.getInt(1);
                    hold = rows.getInt(2);
                    available = rows.getBoolean(3);
                    paid = rows.getBoolean(4);
                }
            }
            if (paid && action == SeatAction.SEAT_ACTION_CONFIRM) {
                return LobbyRoutes.error(ErrorCode.ERROR_CODE_PERMISSION_DENIED);
            }
            if (paid && action == SeatAction.SEAT_ACTION_RELEASE) {
                try (var lock = c.prepareStatement("""
                        SELECT FROM lobby_seat WHERE room_id=? AND user_id=? AND confirmed AND released_ms IS NULL
                        """)) {
                    lock.setLong(1, room);
                    lock.setLong(2, user);
                    try (var r = lock.executeQuery()) {
                        if (r.next()) return LobbyRoutes.error(ErrorCode.ERROR_CODE_PERMISSION_DENIED);
                    }
                }
            }
            if (!available && (action == SeatAction.SEAT_ACTION_RESERVE || action == SeatAction.SEAT_ACTION_CONFIRM)) {
                return LobbyRoutes.error(ErrorCode.ERROR_CODE_UNAVAILABLE);
            }
            long now;
            try (var clock = c.createStatement();
                 var value = clock.executeQuery("SELECT floor(extract(epoch FROM clock_timestamp())*1000)::bigint")) {
                value.next();
                now = value.getLong(1);
            }
            try (var expire = c.prepareStatement("""
                    UPDATE lobby_seat SET released_ms=?
                    WHERE room_id=? AND released_ms IS NULL AND NOT confirmed AND expires_ms<=?
                    """)) {
                expire.setLong(1, now);
                expire.setLong(2, room);
                expire.setLong(3, now);
                expire.executeUpdate();
            }
            if (action != SeatAction.SEAT_ACTION_LIST) {
                var error = change(c, room, user, req, capacity, now, hold);
                if (error != null) {
                    c.commit();
                    return LobbyRoutes.error(error);
                }
            }
            var result = SeatSnapshot.newBuilder().setCapacity(capacity);
            try (var list = c.prepareStatement("""
                    SELECT position,confirmed,expires_ms,CASE WHEN user_id=? THEN reservation_id END
                    FROM lobby_seat WHERE room_id=? AND released_ms IS NULL ORDER BY position
                    """)) {
                list.setLong(1, user);
                list.setLong(2, room);
                try (var rows = list.executeQuery()) {
                    while (rows.next()) {
                        var seat = RoomSeat.newBuilder().setPosition(rows.getInt(1)).setConfirmed(rows.getBoolean(2));
                        if (!seat.getConfirmed()) seat.setExpiresAtMs(rows.getLong(3));
                        if (rows.getString(4) != null) seat.setReservationId(rows.getString(4));
                        result.addOccupied(seat);
                    }
                }
            }
            c.commit();
            return Envelope.newBuilder().setBody(result.build().toByteString()).build();
        }
    }

    private static ErrorCode change(Connection c, long room, long user, SeatRequest req, int capacity,
                                    long now, int hold) throws SQLException {
        var id = UUID.fromString(req.getReservationId());
        if (!id.toString().equalsIgnoreCase(req.getReservationId()) || !Uuid7.isV7(id)
                || req.getPosition() < 0 || req.getPosition() >= capacity) throw new IllegalArgumentException();
        boolean reserve = req.getAction() == SeatAction.SEAT_ACTION_RESERVE;
        boolean release = req.getAction() == SeatAction.SEAT_ACTION_RELEASE;
        if (reserve) {
            long age = now - Uuid7.timestampMillis(id);
            if (age < -60_000 || age > 300_000) return ErrorCode.ERROR_CODE_ACTION_EXPIRED;
            try (var insert = c.prepareStatement("""
                    INSERT INTO lobby_seat(reservation_id,room_id,position,user_id,expires_ms)
                    VALUES(?,?,?,?,?) ON CONFLICT DO NOTHING
                    """)) {
                insert.setObject(1, id);
                insert.setLong(2, room);
                insert.setInt(3, req.getPosition());
                insert.setLong(4, user);
                insert.setLong(5, now + hold);
                if (insert.executeUpdate() == 1) return null;
            }
        }
        try (var check = c.prepareStatement("""
                SELECT position,released_ms IS NOT NULL FROM lobby_seat
                WHERE reservation_id=? AND room_id=? AND user_id=?
                """)) {
            check.setObject(1, id);
            check.setLong(2, room);
            check.setLong(3, user);
            try (var r = check.executeQuery()) {
                if (!r.next()) return reserve ? ErrorCode.ERROR_CODE_STALE_STATE : ErrorCode.ERROR_CODE_PERMISSION_DENIED;
                if (r.getInt(1) != req.getPosition()) return ErrorCode.ERROR_CODE_DUPLICATE_ACTION_MISMATCH;
                if (r.getBoolean(2)) return release ? null : ErrorCode.ERROR_CODE_ACTION_EXPIRED;
                if (reserve) return null;
            }
        }
        try (var save = c.prepareStatement(release
                ? "UPDATE lobby_seat SET released_ms=? WHERE reservation_id=?"
                : "UPDATE lobby_seat SET confirmed=true WHERE reservation_id=?")) {
            if (release) save.setLong(1, now);
            save.setObject(release ? 2 : 1, id);
            save.executeUpdate();
        }
        return null;
    }
}
