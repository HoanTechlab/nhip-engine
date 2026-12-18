package bzn.cell;

import static bzn.cell.LobbyRoutes.error;

import bzn.gateway.bus.NatsHeaders;
import bzn.gateway.bus.Subjects;
import bzn.protocol.client.v1alpha1.ChatHistory;
import bzn.protocol.client.v1alpha1.ChatModeration;
import bzn.protocol.client.v1alpha1.Envelope;
import bzn.protocol.client.v1alpha1.RoomChatEvent;
import bzn.protocol.client.v1alpha1.RoomChatRequest;
import bzn.protocol.client.v1alpha1.SystemOp;
import bzn.protocol.common.v1alpha1.ErrorCode;
import com.google.protobuf.InvalidProtocolBufferException;
import io.nats.client.Message;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.text.Normalizer;
import javax.sql.DataSource;

/** Mỗi thao tác kiểm quyền tại nơi ghi. Không tin danh tính do thân yêu cầu cung cấp. */
final class ManagedChat {
    private ManagedChat() {}

    static Envelope handle(DataSource db, io.nats.client.Connection bus, Message message, Envelope frame, long user)
            throws SQLException, InvalidProtocolBufferException {
        long room = frame.getRoom();
        int op = frame.getOp();
        if (room < 0 || room > 0 && !Long.toString(room).equals(message.getHeaders().getFirst(NatsHeaders.JOINED_ROOM))
                || room == 0 && op == SystemOp.SYSTEM_OP_ROOM_CHAT_VALUE
                || room != 0 && op == SystemOp.SYSTEM_OP_LOBBY_CHAT_VALUE) {
            return error(ErrorCode.ERROR_CODE_PERMISSION_DENIED);
        }
        var headers = new io.nats.client.impl.Headers();
        Envelope result;
        if (op == SystemOp.SYSTEM_OP_ROOM_CHAT_VALUE || op == SystemOp.SYSTEM_OP_LOBBY_CHAT_VALUE) {
            String body = clean(RoomChatRequest.parseFrom(frame.getBody()).getText(), 240);
            result = send(db, room, user, RequestUser.issued(message), body, HostedRooms.membership(message), headers);
        } else {
            result = manage(db, message, frame, user);
        }
        if (result.getOp() == SystemOp.SYSTEM_OP_CHAT_EVENT_VALUE) {
            var subject = room == 0 ? Subjects.LOBBY_CHAT : Subjects.roomOut(room);
            if (headers.isEmpty()) bus.publish(subject, result.toByteArray());
            else bus.publish(subject, headers, result.toByteArray());
            return Envelope.getDefaultInstance();
        }
        return result;
    }

    private static Envelope manage(DataSource db, Message message, Envelope frame, long user)
            throws SQLException, InvalidProtocolBufferException {
        long room = frame.getRoom();
        int op = frame.getOp();
        try (var c = db.getConnection()) {
            c.setAutoCommit(false);
            try {
                if (!RequestUser.allowed(c, user, message) || room != 0 && !HostedRooms.allowed(c, message, room, user,
                        op == SystemOp.SYSTEM_OP_CHAT_HISTORY_VALUE, false)) {
                    c.rollback();
                    return error(ErrorCode.ERROR_CODE_PERMISSION_DENIED);
                }
                if (op != SystemOp.SYSTEM_OP_CHAT_HISTORY_VALUE) {
                    // Thứ tự cấp mã, kiểm mute và thu hồi phải như nhau trên mọi nút.
                    try (var lock = query(c, "SELECT pg_advisory_xact_lock(hashtextextended('chat:' || ?::text,0))", room)) {
                        lock.execute();
                    }
                }
                Envelope result = switch (op) {
                    case SystemOp.SYSTEM_OP_CHAT_HISTORY_VALUE -> history(c, room, user);
                    case SystemOp.SYSTEM_OP_CHAT_MODERATE_VALUE ->
                            moderate(c, room, user, ChatModeration.parseFrom(frame.getBody()));
                    default -> throw new IllegalArgumentException();
                };
                if (result.hasError()) c.rollback();
                else c.commit();
                return result;
            } catch (SQLException | RuntimeException | InvalidProtocolBufferException ex) {
                c.rollback();
                throw ex;
            }
        }
    }

    static String clean(String raw, int limit) {
        String text = Normalizer.normalize(raw, Normalizer.Form.NFKC).strip();
        if (text.isBlank() || text.codePointCount(0, text.length()) > limit || raw.codePoints().anyMatch(x ->
                Character.isISOControl(x) || Character.getType(x) == Character.FORMAT || x == 0x2028 || x == 0x2029)) {
            throw new IllegalArgumentException();
        }
        return text;
    }

    private static PreparedStatement query(Connection c, String sql, Object... args) throws SQLException {
        var q = c.prepareStatement(sql);
        try {
            for (int i = 0; i < args.length; i++) q.setObject(i + 1, args[i]);
            return q;
        } catch (SQLException e) {
            q.close();
            throw e;
        }
    }

    private static boolean exists(Connection c, String sql, Object... args) throws SQLException {
        try (var q = query(c, sql, args); var r = q.executeQuery()) {
            return r.next();
        }
    }

    private static boolean moderator(Connection c, long room, long user) throws SQLException {
        return exists(c, "SELECT 1 FROM chat_moderator WHERE room_id=? AND user_id=? FOR SHARE", room, user);
    }

    private static boolean muted(Connection c, long room, long user) throws SQLException {
        return exists(c, "SELECT 1 FROM chat_mute WHERE room_id=? AND user_id=? AND until_at>clock_timestamp()", room, user);
    }

    private static Envelope history(Connection c, long room, long user) throws SQLException {
        var history = ChatHistory.newBuilder().setModerator(moderator(c, room, user)).setMuted(muted(c, room, user));
        try (var q = query(c, """
                SELECT message_id,user_id,body FROM chat_message LEFT JOIN hosted_room USING(room_id)
                WHERE room_id=? AND message_id>coalesce(chat_floor,0) ORDER BY message_id
                """, room);
                var r = q.executeQuery()) {
            while (r.next()) {
                history.addMessages(RoomChatEvent.newBuilder().setRoomId(room).setMessageId(r.getLong(1))
                        .setUserId(r.getLong(2)).setText(r.getString(3)));
            }
        }
        return Envelope.newBuilder().setBody(history.build().toByteString()).build();
    }

    private static Envelope event(long room, long user, long id, String text) {
        var body = RoomChatEvent.newBuilder().setRoomId(room).setUserId(user).setMessageId(id)
                .setRemoved(text.isEmpty()).setText(text).build();
        return Envelope.newBuilder().setOp(SystemOp.SYSTEM_OP_CHAT_EVENT_VALUE).setRoom(room)
                .setBody(body.toByteString()).build();
    }

    private static Envelope send(DataSource db, long room, long user, long issued, String text,
                                 java.util.UUID membership, io.nats.client.impl.Headers headers) throws SQLException {
        // Chỉ phát tin sau khi câu lệnh duy nhất đã ghi thành công.
        try (var c = db.getConnection()) {
            if (!c.getAutoCommit()) c.setAutoCommit(true);
            try (var q = query(c, "SELECT status,id,audience FROM bzn_hosted_chat(?,?,?,?,?)", room, user, issued, text, membership);
                    var r = q.executeQuery()) {
                if (!r.next()) throw new SQLException("Thiếu kết quả gửi tin");
                if (r.getString(3) != null) headers.add(NatsHeaders.AUDIENCE, r.getString(3));
                return switch (r.getString(1)) {
                    case "OK" -> event(room, user, r.getLong(2), text);
                    case "DENIED" -> error(ErrorCode.ERROR_CODE_PERMISSION_DENIED);
                    case "LIMITED" -> error(ErrorCode.ERROR_CODE_RATE_LIMITED);
                    case "UNAVAILABLE" -> error(ErrorCode.ERROR_CODE_UNAVAILABLE);
                    default -> throw new SQLException("Kết quả gửi tin không hợp lệ");
                };
            }
        }
    }

    private static Envelope moderate(Connection c, long room, long actor, ChatModeration cmd) throws SQLException {
        if (!moderator(c, room, actor)) return error(ErrorCode.ERROR_CODE_PERMISSION_DENIED);
        String reason = clean(cmd.getReason(), 160);
        long user = cmd.getUserId();
        long id = cmd.getMessageId();
        int seconds = cmd.getDurationSeconds();
        String action;
        switch (cmd.getAction()) {
            case CHAT_ACTION_MUTE -> {
                if (seconds < 1 || seconds > 86400 || user <= 0 || user == actor || id != 0) throw new IllegalArgumentException();
                if (moderator(c, room, user)) return error(ErrorCode.ERROR_CODE_PERMISSION_DENIED);
                action = "MUTE";
                try (var q = query(c, """
                        INSERT INTO chat_mute VALUES(?,?,clock_timestamp()+?*interval '1 second')
                        ON CONFLICT(room_id,user_id) DO UPDATE SET until_at=excluded.until_at
                        """, room, user, seconds)) {
                    q.executeUpdate();
                }
            }
            case CHAT_ACTION_UNMUTE -> {
                if (user <= 0 || id != 0 || seconds != 0) throw new IllegalArgumentException();
                action = "UNMUTE";
                try (var q = query(c, "DELETE FROM chat_mute WHERE room_id=? AND user_id=?", room, user)) {
                    if (q.executeUpdate() == 0) return error(ErrorCode.ERROR_CODE_STALE_STATE);
                }
            }
            case CHAT_ACTION_REMOVE -> {
                if (id <= 0 || user != 0 || seconds != 0) throw new IllegalArgumentException();
                action = "REMOVE";
                try (var q = query(c, """
                        DELETE FROM chat_message WHERE room_id=? AND message_id=? AND user_id IS NOT NULL RETURNING user_id
                        """, room, id);
                        var r = q.executeQuery()) {
                    if (!r.next()) return error(ErrorCode.ERROR_CODE_STALE_STATE);
                    user = r.getLong(1);
                }
            }
            default -> throw new IllegalArgumentException();
        }
        try (var q = query(c, """
                INSERT INTO chat_audit(room_id,actor_id,action,user_id,message_id,duration_seconds,reason)
                VALUES(?,?,?,?,?,?,?)
                """, room, actor, action, user, id == 0 ? null : id, seconds, reason)) {
            q.executeUpdate();
        }
        return id == 0 ? Envelope.getDefaultInstance() : event(room, user, id, "");
    }
}
