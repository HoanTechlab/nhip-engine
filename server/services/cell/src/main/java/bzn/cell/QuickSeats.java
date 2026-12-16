package bzn.cell;

import static bzn.cell.LobbyRoutes.error;

import bzn.core.id.Uuid7;
import bzn.protocol.client.v1alpha1.Envelope;
import bzn.protocol.client.v1alpha1.QuickSeatRequest;
import bzn.protocol.client.v1alpha1.QuickSeatResponse;
import bzn.protocol.client.v1alpha1.RoomSeat;
import bzn.protocol.client.v1alpha1.SeatGroup;
import bzn.protocol.common.v1alpha1.ErrorCode;
import com.google.protobuf.InvalidProtocolBufferException;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.UUID;
import javax.sql.DataSource;

/** Tìm và giữ chỗ. Không mua ghế, không thêm người chơi vào danh sách nhận sự kiện. */
final class QuickSeats {
    private QuickSeats() {}

    static Envelope reserve(DataSource db, Envelope frame, long user, long issued) throws SQLException, InvalidProtocolBufferException {
        var req = QuickSeatRequest.parseFrom(frame.getBody());
        var group = req.getGroup();
        var id = UUID.fromString(req.getReservationId());
        if (frame.getRoom() != 0 || !Uuid7.isV7(id) || !id.toString().equalsIgnoreCase(req.getReservationId())
                || group.getModuleId().isBlank() || group.getModuleId().length() > 128 || group.getRulesVersion() <= 0
                || group.getCurrencyValue() > 2 || group.getCurrencyValue() < 0 || group.getBuyIn() < 0
                || group.getStake() < 0 || group.getFee() < 0 || !group.getUnknownFields().asMap().isEmpty()) {
            throw new IllegalArgumentException();
        }
        try (var c = db.getConnection()) {
            c.setAutoCommit(false);
            try {
                if (!RequestUser.allowed(c, user, issued)) {
                    c.rollback();
                    return error(ErrorCode.ERROR_CODE_PERMISSION_DENIED);
                }
                var reply = choose(c, user, id, group);
                if (reply.hasError()) c.rollback();
                else c.commit();
                return reply;
            } catch (SQLException | RuntimeException ex) {
                c.rollback();
                throw ex;
            }
        }
    }

    private static Envelope choose(Connection c, long user, UUID id, SeatGroup group) throws SQLException {
        try (var lock = c.prepareStatement("SELECT pg_advisory_xact_lock(hashtextextended('quick:' || ?::text,0))")) {
            lock.setLong(1, user);
            lock.execute();
        }
        long now = now(c);
        byte[] key = group.toByteArray();
        try (var existing = c.prepareStatement("""
                SELECT room_id,position,confirmed,expires_ms,user_id,quick_group,released_ms
                FROM lobby_seat WHERE reservation_id=?
                """)) {
            existing.setObject(1, id);
            try (var r = existing.executeQuery()) {
                if (r.next()) {
                    if (r.getLong(5) != user) return error(ErrorCode.ERROR_CODE_PERMISSION_DENIED);
                    if (!Arrays.equals(key, r.getBytes(6))) return error(ErrorCode.ERROR_CODE_DUPLICATE_ACTION_MISMATCH);
                    if (r.getObject(7) != null || !r.getBoolean(3) && r.getLong(4) <= now)
                        return error(ErrorCode.ERROR_CODE_ACTION_EXPIRED);
                    return answer(id, r.getLong(1), r.getInt(2), r.getBoolean(3), r.getLong(4));
                }
            }
        }
        long age = now - Uuid7.timestampMillis(id);
        if (age < -60_000 || age > 300_000) return error(ErrorCode.ERROR_CODE_ACTION_EXPIRED);
        try (var active = c.prepareStatement("""
                SELECT FROM lobby_seat WHERE user_id=? AND quick_group=? AND released_ms IS NULL
                  AND (confirmed OR expires_ms>?)
                """)) {
            active.setLong(1, user);
            active.setBytes(2, key);
            active.setLong(3, now);
            try (var r = active.executeQuery()) {
                if (r.next()) return error(ErrorCode.ERROR_CODE_STALE_STATE);
            }
        }
        long cursor = 0;
        // Khóa cùng dòng với đặt tay. Đọc lại vị trí sau khi có khóa để thấy người vừa đặt.
        try (var q = c.prepareStatement("""
                SELECT s.room_id,s.capacity,s.hold_ms FROM room_seating s JOIN room_module m USING(room_id)
                JOIN room_head h USING(room_id) JOIN node_lease l ON l.node_id=h.owner_node
                LEFT JOIN duel_table d ON d.room_id=s.room_id
                WHERE m.module_id=? AND m.rules_version=? AND s.room_id>? AND m.accepting
                  AND NOT EXISTS(SELECT FROM hosted_room WHERE room_id=s.room_id)
                  AND l.expires_at>clock_timestamp() AND NOT EXISTS(SELECT FROM room_faulted f WHERE f.room_id=s.room_id)
                  AND ((m.archetype='state' AND d.room_id IS NULL) OR bzn_dr_admission_state()<>'blocked')
                  AND coalesce(d.currency,0)=? AND coalesce(d.stake,0)=? AND coalesce(d.buy_in,0)=? AND coalesce(d.fee,0)=?
                  AND s.capacity > (SELECT count(*) FROM lobby_seat b WHERE b.room_id=s.room_id AND b.released_ms IS NULL
                      AND (b.confirmed OR b.expires_ms>?))
                ORDER BY s.room_id LIMIT 1 FOR UPDATE OF s FOR SHARE OF m
                """)) {
            q.setString(1, group.getModuleId());
            q.setInt(2, group.getRulesVersion());
            q.setInt(4, group.getCurrencyValue());
            q.setLong(5, group.getStake());
            q.setLong(6, group.getBuyIn());
            q.setLong(7, group.getFee());
            q.setLong(8, now);
            while (true) {
                q.setLong(3, cursor);
                try (var r = q.executeQuery()) {
                    if (!r.next()) return error(ErrorCode.ERROR_CODE_UNAVAILABLE);
                    cursor = r.getLong(1);
                    var reply = hold(c, user, id, key, cursor, r.getInt(2), r.getInt(3));
                    if (reply != null) return reply;
                }
            }
        }
    }

    private static long now(Connection c) throws SQLException {
        try (var q = c.createStatement(); var r = q.executeQuery("SELECT floor(extract(epoch FROM clock_timestamp())*1000)")) {
            r.next();
            return r.getLong(1);
        }
    }

    private static Envelope hold(Connection c, long user, UUID id, byte[] key, long room, int capacity, int hold)
            throws SQLException {
        long now = now(c);
        try (var expire = c.prepareStatement("""
                UPDATE lobby_seat SET released_ms=? WHERE room_id=? AND released_ms IS NULL AND NOT confirmed AND expires_ms<=?
                """)) {
            expire.setLong(1, now);
            expire.setLong(2, room);
            expire.setLong(3, now);
            expire.executeUpdate();
        }
        try (var insert = c.prepareStatement("""
                INSERT INTO lobby_seat(reservation_id,room_id,position,user_id,expires_ms,quick_group)
                SELECT ?,?,pos,?,?,? FROM generate_series(0,?-1) pos
                WHERE NOT EXISTS (SELECT FROM lobby_seat WHERE room_id=? AND released_ms IS NULL AND position=pos)
                ORDER BY pos LIMIT 1 ON CONFLICT DO NOTHING RETURNING position
                """)) {
            insert.setObject(1, id);
            insert.setLong(2, room);
            insert.setLong(3, user);
            insert.setLong(4, now + hold);
            insert.setBytes(5, key);
            insert.setInt(6, capacity);
            insert.setLong(7, room);
            try (var r = insert.executeQuery()) {
                return r.next() ? answer(id, room, r.getInt(1), false, now + hold) : null;
            }
        }
    }

    private static Envelope answer(UUID id, long room, int position, boolean confirmed, long expires) {
        var seat = RoomSeat.newBuilder().setPosition(position).setReservationId(id.toString())
                .setConfirmed(confirmed).setExpiresAtMs(confirmed ? 0 : expires);
        var response = QuickSeatResponse.newBuilder().setRoomId(room).setSeat(seat).build();
        return Envelope.newBuilder().setBody(response.toByteString()).build();
    }
}
