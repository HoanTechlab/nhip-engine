package bzn.cell;

import static bzn.cell.HostedRooms.query;
import static bzn.cell.LobbyRoutes.error;

import bzn.gateway.bus.NatsHeaders;
import bzn.gateway.bus.Subjects;
import bzn.protocol.client.v1alpha1.Envelope;
import bzn.protocol.client.v1alpha1.RoomChatEvent;
import bzn.protocol.client.v1alpha1.RoomMatch;
import bzn.protocol.client.v1alpha1.SystemOp;
import bzn.protocol.client.v1alpha1.TeamChatEvent;
import bzn.protocol.client.v1alpha1.TeamChatHistory;
import bzn.protocol.client.v1alpha1.TeamChatRequest;
import bzn.protocol.common.v1alpha1.ErrorCode;
import com.google.protobuf.InvalidProtocolBufferException;
import io.nats.client.Message;
import io.nats.client.impl.Headers;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;

/** Đội được chốt theo ghế ở đầu trận. Không nhận mã đội hoặc danh sách người nhận từ khách. */
final class TeamChat {
    private TeamChat() { }

    static Integer[] validate(List<Long> players, Map<Long, Integer> assignment, int teams) {
        if (assignment == null || !assignment.keySet().equals(new HashSet<>(players))
                || assignment.values().stream().anyMatch(id -> id == null || id < 1 || id > teams)
                || new HashSet<>(assignment.values()).size() != teams) {
            throw new IllegalArgumentException("Đội hình thiếu người, dư người hoặc sai số đội");
        }
        return players.stream().map(assignment::get).toArray(Integer[]::new);
    }

    static void assign(Connection c, long room, long match, List<Long> players,
                       Map<Long, Integer> assignment, int teams) throws SQLException {
        Integer[] numbers = validate(players, assignment, teams);
        try (var q = query(c, """
                UPDATE hosted_team t SET team=x.number
                  FROM unnest(?::bigint[], ?::int[]) AS x(player,number)
                 WHERE t.room_id=? AND t.match_no=? AND t.user_id=x.player
                """, c.createArrayOf("bigint", players.toArray()), c.createArrayOf("integer", numbers), room, match)) {
            if (q.executeUpdate() != players.size()) throw new SQLException("Thiếu thành viên trong trận");
        }
    }

    static void describe(Connection c, long room, RoomMatch.Builder match, long user) throws SQLException {
        try (var q = query(c, """
                SELECT t.team,t.user_id FROM hosted_team me JOIN hosted_team t USING(room_id,match_no,team)
                WHERE me.room_id=? AND me.match_no=? AND me.user_id=? ORDER BY t.user_id
                """, room, match.getMatch(), user); var r = q.executeQuery()) {
            while (r.next()) {
                match.setMyTeam(r.getInt(1));
                if (r.getLong(2) != user) match.addTeammates(r.getLong(2));
            }
        }
    }

    static Envelope handle(DataSource db, io.nats.client.Connection bus, Message message, Envelope frame, long user)
            throws SQLException, InvalidProtocolBufferException {
        long room = frame.getRoom();
        if (room <= 0 || frame.getBody().size() > 2048) throw new IllegalArgumentException();
        var input = TeamChatRequest.parseFrom(frame.getBody());
        long match = input.getMatch();
        boolean read = frame.getOp() == SystemOp.SYSTEM_OP_TEAM_HISTORY_VALUE;
        boolean remove = input.getRemoveMessageId() > 0;
        if (match <= 0 || input.getRemoveMessageId() < 0 || (read || remove) && !input.getText().isEmpty()
                || read && remove) throw new IllegalArgumentException();
        String text = read || remove ? "" : ManagedChat.clean(input.getText(), 240);
        String recipients;
        TeamChatEvent event;
        try (var c = db.getConnection()) {
            c.setAutoCommit(false);
            try {
                if (!RequestUser.allowed(c, user, message) || HostedRooms.membership(message) == null
                        || !HostedRooms.allowed(c, message, room, user, true, false)) {
                    return error(ErrorCode.ERROR_CODE_PERMISSION_DENIED);
                }
                int team;
                try (var q = query(c, """
                        SELECT me.team,string_agg(m.membership_id::text,',') FROM hosted_team me
                          JOIN hosted_match a USING(room_id,match_no)
                          JOIN hosted_team t USING(room_id,match_no,team)
                          JOIN hosted_member m ON m.room_id=t.room_id AND m.user_id=t.user_id
                        WHERE me.room_id=? AND me.match_no=? AND me.user_id=? AND a.stage='PLAYING'
                        AND m.role='PLAYER' AND m.idle_until>clock_timestamp()
                        GROUP BY me.team HAVING bool_or(m.user_id=?)
                        """, room, match, user, user); var r = q.executeQuery()) {
                    if (!r.next()) return error(ErrorCode.ERROR_CODE_PERMISSION_DENIED);
                    team = r.getInt(1);
                    recipients = r.getString(2);
                }
                if (read) return history(c, room, match, team);
                long id = input.getRemoveMessageId();
                long author = user;
                if (remove) {
                    try (var q = query(c, """
                            DELETE FROM hosted_team_message WHERE room_id=? AND match_no=? AND team=? AND id=?
                              AND (user_id=? OR EXISTS(SELECT FROM chat_moderator WHERE room_id=? AND user_id=?))
                            RETURNING user_id
                            """, room, match, team, id, user, room, user); var r = q.executeQuery()) {
                        if (!r.next()) return error(ErrorCode.ERROR_CODE_PERMISSION_DENIED);
                        author = r.getLong(1);
                    }
                    try (var audit = query(c, """
                            INSERT INTO chat_audit(room_id,actor_id,action,user_id,message_id,duration_seconds,reason)
                            VALUES(?,?,'REMOVE',?,?,0,?)
                            """, room, user, author, id, "TEAM " + match + "/" + team)) {
                        audit.executeUpdate();
                    }
                } else {
                    try (var q = query(c, """
                            SELECT EXISTS(SELECT FROM chat_mute WHERE room_id=? AND user_id=? AND until_at>clock_timestamp())
                                OR EXISTS(SELECT FROM chat_blocked_phrase WHERE strpos(lower(?),lower(phrase))>0)
                            """, room, user, text); var r = q.executeQuery()) {
                        r.next();
                        if (r.getBoolean(1)) return error(ErrorCode.ERROR_CODE_PERMISSION_DENIED);
                    }
                    try (var rate = query(c, """
                            INSERT INTO lobby_chat_clock AS t(user_id,sent_at) VALUES(?,clock_timestamp())
                            ON CONFLICT(user_id) DO UPDATE SET sent_at=excluded.sent_at
                              WHERE t.sent_at<=excluded.sent_at-interval '1 second'
                            """, user)) {
                        if (rate.executeUpdate() == 0) return error(ErrorCode.ERROR_CODE_RATE_LIMITED);
                    }
                    try (var send = query(c, """
                            INSERT INTO hosted_team_message(room_id,match_no,team,user_id,body)
                            VALUES(?,?,?,?,?) RETURNING id
                            """, room, match, team, user, text); var r = send.executeQuery()) {
                        r.next();
                        id = r.getLong(1);
                    }
                    try (var trim = query(c, """
                            DELETE FROM hosted_team_message WHERE id IN (SELECT id FROM hosted_team_message
                               WHERE room_id=? AND match_no=? AND team=? ORDER BY id DESC OFFSET 50)
                            """, room, match, team)) {
                        trim.executeUpdate();
                    }
                }
                try (var q = query(c, "SELECT bzn_hosted_touch(?,?)", room, user); var r = q.executeQuery()) {
                    r.next();
                    if (!r.getBoolean(1)) return error(ErrorCode.ERROR_CODE_PERMISSION_DENIED);
                }
                event = TeamChatEvent.newBuilder().setMatch(match).setTeam(team)
                        .setMessage(RoomChatEvent.newBuilder().setRoomId(room).setUserId(author).setText(text)
                                .setRemoved(remove).setMessageId(id)).build();
                c.commit();
            } finally {
                c.rollback();
            }
        }
        var headers = new Headers();
        headers.add(NatsHeaders.AUDIENCE, recipients);
        bus.publish(Subjects.roomOut(room), headers, Envelope.newBuilder().setRoom(room)
                .setOp(SystemOp.SYSTEM_OP_TEAM_EVENT_VALUE).setBody(event.toByteString()).build().toByteArray());
        return Envelope.newBuilder().setBody(event.toByteString()).build();
    }

    private static Envelope history(Connection c, long room, long match, int team) throws SQLException {
        var messages = TeamChatHistory.newBuilder().setMatch(match).setTeam(team);
        try (var q = query(c, """
                SELECT id,user_id,body FROM hosted_team_message WHERE room_id=? AND match_no=? AND team=? ORDER BY id
                """, room, match, team); var r = q.executeQuery()) {
            while (r.next()) messages.addMessages(RoomChatEvent.newBuilder().setRoomId(room)
                    .setMessageId(r.getLong(1)).setUserId(r.getLong(2)).setText(r.getString(3)));
        }
        return Envelope.newBuilder().setBody(messages.build().toByteString()).build();
    }
}
