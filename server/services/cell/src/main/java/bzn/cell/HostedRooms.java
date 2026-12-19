package bzn.cell;

import static bzn.cell.LobbyRoutes.error;

import bzn.cluster.room.StateRules;
import bzn.core.id.Uuid7;
import bzn.core.id.Uuid7Generator;
import bzn.gateway.bus.NatsHeaders;
import bzn.gateway.bus.Subjects;
import bzn.protocol.client.v1alpha1.Envelope;
import bzn.protocol.client.v1alpha1.MatchScore;
import bzn.protocol.client.v1alpha1.QueueAction;
import bzn.protocol.client.v1alpha1.QueuePhase;
import bzn.protocol.client.v1alpha1.QueueRequest;
import bzn.protocol.client.v1alpha1.QueueTicket;
import bzn.protocol.client.v1alpha1.RoomMode;
import bzn.protocol.client.v1alpha1.RoomBallot;
import bzn.protocol.client.v1alpha1.RoomControl;
import bzn.protocol.client.v1alpha1.RoomInvitation;
import bzn.protocol.client.v1alpha1.RoomMatch;
import bzn.protocol.client.v1alpha1.RoomMember;
import bzn.protocol.client.v1alpha1.RoomOperation;
import bzn.protocol.client.v1alpha1.RoomRole;
import bzn.protocol.client.v1alpha1.RoomProfile;
import bzn.protocol.client.v1alpha1.RoomView;
import bzn.protocol.client.v1alpha1.StateReceipt;
import bzn.protocol.client.v1alpha1.SystemOp;
import bzn.protocol.common.v1alpha1.ErrorCode;
import com.google.protobuf.ByteString;
import com.google.protobuf.InvalidProtocolBufferException;
import io.nats.client.Message;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.text.Normalizer;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import javax.sql.DataSource;

/** Bộ điều phối phòng do người chơi mở. Mọi thay đổi của một lệnh dùng chung giao dịch và khóa phòng. */
public final class HostedRooms implements AutoCloseable {
    public record Binding(String module, UUID pin, StateRules rules) {}
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Uuid7Generator IDS = Uuid7Generator.system();
    private final DataSource db;
    private final io.nats.client.Connection bus;
    private final Map<Long, Binding> rules;
    private final RoomMaintenance maintenance;
    private final boolean voiceEnabled;

    HostedRooms(DataSource db, io.nats.client.Connection bus, Map<Long, Binding> rules, boolean voiceEnabled) {
        this.voiceEnabled = voiceEnabled;
        this.db = db;
        this.bus = bus;
        this.rules = Map.copyOf(rules);
        maintenance = new RoomMaintenance(db, bus);
    }

    static PreparedStatement query(Connection c, String sql, Object... args) throws SQLException {
        var q = c.prepareStatement(sql);
        try {
            for (int i = 0; i < args.length; i++) q.setObject(i + 1, args[i]);
            return q;
        } catch (SQLException e) {
            q.close();
            throw e;
        }
    }

    static UUID uuid(String value) {
        if (value.isEmpty()) return null;
        UUID id = UUID.fromString(value);
        if (!Uuid7.isV7(id) || !id.toString().equals(value)) throw new IllegalArgumentException();
        return id;
    }

    static RoomMode mode(boolean wallet, String season) {
        if (wallet) return RoomMode.ROOM_MODE_WALLET;
        return season.isEmpty() ? RoomMode.ROOM_MODE_CASUAL : RoomMode.ROOM_MODE_RANKED;
    }

    static UUID membership(Message msg) {
        String text = msg.getHeaders().getFirst(NatsHeaders.MEMBERSHIP);
        return text == null ? null : uuid(text);
    }

    static boolean allowed(Connection c, Message message, long room, long user, boolean read, boolean seat)
            throws SQLException {
        try (var lock = query(c, "SELECT bzn_hosted_lock(?)", room); var r = lock.executeQuery()) {
            r.next();
            if (!r.getBoolean(1)) return true;
        }
        try (var q = query(c, """
                SELECT role,EXISTS(SELECT FROM duel_table WHERE room_id=m.room_id)
                FROM hosted_member m WHERE room_id=? AND user_id=? AND membership_id=?
                  AND idle_until>clock_timestamp() AND role IN ('PLAYER','OBSERVER')
                """, room, user, membership(message)); var r = q.executeQuery()) {
            if (!r.next()) return false;
            if (read) return true;
            if (!"PLAYER".equals(r.getString(1)) || seat && !r.getBoolean(2)) return false;
        }
        try (var touch = query(c, "SELECT bzn_hosted_touch(?,?)", room, user); var r = touch.executeQuery()) {
            return r.next() && r.getBoolean(1);
        }
    }

    static byte[] digest(byte[] value) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(value);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String nickname(String raw) {
        String name = Normalizer.normalize(raw, Normalizer.Form.NFKC).strip();
        if (name.getBytes(StandardCharsets.UTF_8).length > 48 || name.codePoints().anyMatch(cp ->
                Character.isISOControl(cp) || Character.getType(cp) == Character.FORMAT
                        || cp == 0x2028 || cp == 0x2029)) throw new IllegalArgumentException();
        return name;
    }

    Envelope handle(Message message, Envelope frame, long user) throws SQLException, InvalidProtocolBufferException {
        long room = frame.getRoom();
        if (room < 0 || frame.getBody().size() > 20_000) throw new IllegalArgumentException();
        var cmd = frame.getOp() == SystemOp.SYSTEM_OP_ROOM_LEAVE_VALUE
                ? RoomControl.newBuilder().setOperation(RoomOperation.ROOM_OPERATION_EXIT).build()
                : RoomControl.parseFrom(frame.getBody());
        var op = cmd.getOperation();
        if (op == RoomOperation.UNRECOGNIZED || op == RoomOperation.ROOM_OPERATION_UNSPECIFIED
                || cmd.getRole() == RoomRole.UNRECOGNIZED || cmd.getTarget() < 0 || cmd.getMatch() < 0) {
            throw new IllegalArgumentException();
        }
        boolean open = op == RoomOperation.ROOM_OPERATION_OPEN;
        if (open != cmd.hasEntry() || !open && room == 0) throw new IllegalArgumentException();
        boolean entry = open || switch (op) {
            case ROOM_OPERATION_CREATE, ROOM_OPERATION_ENTER, ROOM_OPERATION_ACCEPT -> true;
            default -> false;
        };
        if (!entry && (!Long.toString(room).equals(message.getHeaders().getFirst(NatsHeaders.JOINED_ROOM))
                || membership(message) == null)) return error(ErrorCode.ERROR_CODE_PERMISSION_DENIED);
        boolean inviting = op == RoomOperation.ROOM_OPERATION_INVITE;
        UUID invite = inviting ? IDS.next() : uuid(cmd.getInvitationId());
        String key = "";
        if (inviting && cmd.getTarget() == 0) {
            byte[] bytes = new byte[32];
            RANDOM.nextBytes(bytes);
            key = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        } else if (op == RoomOperation.ROOM_OPERATION_ACCEPT || open) key = cmd.getKey();
        if (!key.isEmpty() && !key.matches("[A-Za-z0-9_-]{43}")) throw new IllegalArgumentException();
        byte[] hash = key.isEmpty() ? null : digest(key.getBytes(StandardCharsets.US_ASCII));
        RoomView.Builder view = RoomView.newBuilder().setRoomId(room);
        try (var c = db.getConnection()) {
            c.setAutoCommit(false);
            try {
                if (!RequestUser.allowed(c, user, message)) return error(ErrorCode.ERROR_CODE_PERMISSION_DENIED);
                HostedEntry admission = null;
                if (open) {
                    admission = HostedEntry.resolve(c, rules, room, user, cmd);
                    if (admission.error() != null) return error(admission.error());
                    op = room == 0 ? RoomOperation.ROOM_OPERATION_CREATE
                            : invite == null ? RoomOperation.ROOM_OPERATION_ENTER : RoomOperation.ROOM_OPERATION_ACCEPT;
                    room = admission.room();
                    view.setRoomId(room);
                }
                boolean play = op == RoomOperation.ROOM_OPERATION_PLAY;
                if ((op == RoomOperation.ROOM_OPERATION_STOP || op == RoomOperation.ROOM_OPERATION_RESTART
                        || op == RoomOperation.ROOM_OPERATION_YES) && rules.containsKey(room)
                        && rules.get(room).rules() instanceof StateRules.Timed
                        && MatchClock.overdue(c, room, user, membership(message))) {
                    return error(ErrorCode.ERROR_CODE_STALE_STATE);
                }
                if (admission == null || !admission.replay()) {
                    ErrorCode failure = act(c, message, room, user, cmd, op, invite, hash);
                    if (failure != null) return error(failure);
                    if (admission != null) {
                        failure = admission.complete(c, user);
                        if (failure != null) return error(failure);
                    }
                }
                if (op == RoomOperation.ROOM_OPERATION_START || op == RoomOperation.ROOM_OPERATION_YES) {
                    initialize(c, room, rules.get(room));
                }
                if (play) {
                    ErrorCode failure = play(c, room, user, cmd, view);
                    if (failure != null) return error(failure);
                }
                if (inviting) {
                    try (var q = query(c, "SELECT expires_at FROM hosted_invite WHERE invite_id=?", invite);
                            var r = q.executeQuery()) {
                        r.next();
                        view.setInvitation(RoomInvitation.newBuilder().setRoomId(room).setInvitationId(invite.toString())
                                .setRole(cmd.getRole()).setInvitedBy(user).setKey(key).setExpiresMs(r.getTimestamp(1).getTime()));
                    }
                }
                if (op != RoomOperation.ROOM_OPERATION_EXIT) snapshot(c, view, user, cmd);
                if (view.build().getSerializedSize() > 63 * 1024) throw new IllegalArgumentException();
                c.commit();
            } finally {
                if (!c.getAutoCommit()) c.rollback();
            }
        }
        if (inviting && cmd.getTarget() != 0) {
            bus.publish(Subjects.userOut(cmd.getTarget()), Envelope.newBuilder().setRoom(room)
                    .setOp(SystemOp.SYSTEM_OP_ROOM_INVITED_VALUE).setBody(view.getInvitation().toByteString())
                    .build().toByteArray());
        }
        return Envelope.newBuilder().setBody(view.build().toByteString()).build();
    }

    private ErrorCode act(Connection c, Message message, long room, long user, RoomControl cmd,
            RoomOperation op, UUID invite, byte[] hash) throws SQLException {
        String action = op == RoomOperation.ROOM_OPERATION_PLAY ? "VIEW" : op.name().substring("ROOM_OPERATION_".length());
        if (op == RoomOperation.ROOM_OPERATION_CREATE) {
            var binding = rules.get(room);
            boolean notices = binding != null && binding.rules() instanceof StateRules.Notices;
            int minimum = binding != null && binding.rules() instanceof StateRules.HostStart policy
                    ? policy.minimumPlayers() : 0;
            try (var q = query(c, """
                    UPDATE hosted_room h SET last_notice_id=CASE WHEN ? THEN 0 END, start_deadline=NULL,
                        host_start_min=CASE WHEN h.season='' AND NOT EXISTS(
                            SELECT FROM duel_table t WHERE t.room_id=h.room_id) THEN nullif(?,0) END
                    WHERE room_id=? AND bzn_hosted_lock(room_id)
                      AND (?=0 OR ? BETWEEN 2 AND (SELECT capacity FROM room_seating WHERE room_id=h.room_id))
                    """, notices, minimum, room, minimum, minimum)) {
                if (q.executeUpdate() != 1 && minimum > 0) return ErrorCode.ERROR_CODE_UNAVAILABLE;
            }
        }
        try (var q = query(c, "SELECT bzn_hosted_act(?,?,?,?,?,?,?,?,?,?,?,?,?)",
                room, user, action, cmd.getTarget(), cmd.getRole().name().substring("ROOM_ROLE_".length()),
                invite, hash, cmd.getMatch(), uuid(cmd.getVoteId()), nickname(cmd.getNickname()),
                cmd.getInviteOnly(), cmd.getSeat(), membership(message)); var r = q.executeQuery()) {
            r.next();
            int code = r.getInt(1);
            if (code != 0) return ErrorCode.forNumber(code);
        }
        return null;
    }

    Envelope matchmake(Message message, Envelope frame, long user)
            throws SQLException, InvalidProtocolBufferException {
        if (frame.getRoom() <= 0 || frame.getBody().size() > 512) throw new IllegalArgumentException();
        var input = QueueRequest.parseFrom(frame.getBody());
        var op = input.getAction();
        if (op == QueueAction.UNRECOGNIZED || op == QueueAction.QUEUE_ACTION_UNSPECIFIED) {
            throw new IllegalArgumentException();
        }
        if (bzn.core.id.GuestIds.isGuest(user)) return error(ErrorCode.ERROR_CODE_PERMISSION_DENIED);
        try (var c = db.getConnection()) {
            c.setAutoCommit(false);
            try {
                if (!RequestUser.allowed(c, user, message)) return error(ErrorCode.ERROR_CODE_PERMISSION_DENIED);
                try (var q = query(c, "SELECT bzn_queue(?,?,?,?,?,?,?)", frame.getRoom(), user,
                        RequestUser.issued(message), op.name().substring("QUEUE_ACTION_".length()),
                        nickname(input.getNickname()), uuid(input.getTicketId()), uuid(input.getOfferId()));
                        var rows = q.executeQuery()) {
                    rows.next();
                    int code = rows.getInt(1);
                    if (code != 0) return error(ErrorCode.forNumber(code));
                }
                var ticket = QueueTicket.newBuilder();
                try (var q = query(c, """
                        SELECT t.ticket_id,t.phase,t.offer_id,t.expires_at,t.assigned_room,t.match_no,
                               s.rating,bzn_search_radius(t.entered_at),t.module_id,t.rules_version,t.season
                        FROM ranked_ticket t JOIN ranked_skill s USING(module_id,rules_version,season,user_id)
                        WHERE t.user_id=?
                        """, user); var r = q.executeQuery()) {
                    if (!r.next()) throw new SQLException("Thiếu vé tìm trận");
                    var phase = QueuePhase.valueOf("QUEUE_PHASE_" + r.getString(2));
                    ticket.setTicketId(r.getString(1)).setPhase(phase).setRating(r.getInt(7)).setRange(r.getInt(8))
                            .setModuleId(r.getString(9)).setRulesVersion(r.getInt(10)).setSeason(r.getString(11));
                    if (r.getString(3) != null) ticket.setOfferId(r.getString(3));
                    if (phase == QueuePhase.QUEUE_PHASE_MATCHED) {
                        ticket.setRoomId(r.getLong(5)).setMatch(r.getLong(6));
                    } else if (phase == QueuePhase.QUEUE_PHASE_WAITING || phase == QueuePhase.QUEUE_PHASE_OFFERED
                            || phase == QueuePhase.QUEUE_PHASE_CONFIRMED) {
                        ticket.setExpiresMs(r.getTimestamp(4).getTime());
                    }
                }
                if (ticket.getRoomId() > 0) {
                    var binding = rules.get(ticket.getRoomId());
                    if (binding == null || !(binding.rules() instanceof StateRules.Scored)
                            || !binding.module().equals(ticket.getModuleId())
                            || binding.rules().version() != ticket.getRulesVersion()) {
                        return error(ErrorCode.ERROR_CODE_UNAVAILABLE);
                    }
                    initialize(c, ticket.getRoomId(), binding);
                }
                c.commit();
                return Envelope.newBuilder().setBody(ticket.build().toByteString()).build();
            } finally {
                c.rollback();
            }
        }
    }

    /** Cố định trạng thái đầu và khung số 0 trong chính giao dịch mở trận. */
    private static void initialize(Connection c, long room, Binding binding) throws SQLException {
        try (var q = query(c, """
                SELECT a.players,a.match_no,a.binding_id,a.module_id,a.rules_version,h.team_count FROM hosted_match a
                JOIN hosted_room h USING(room_id)
                WHERE h.room_id=? AND h.active AND h.last_match=a.match_no AND a.mode<>'WALLET'
                    AND a.stage='PLAYING' AND a.version=0 AND a.private_state IS NULL FOR UPDATE OF a
                """, room); var r = q.executeQuery()) {
            if (!r.next()) return;
            if (binding == null || !Objects.equals(binding.pin(), r.getObject(3))
                    || !binding.module().equals(r.getString(4)) || binding.rules().version()!=r.getInt(5)) {
                throw new SQLException("Không có bộ luật đúng phiên bản");
            }
            var participants = players(r);
            byte[] state = initial(binding.rules(), participants);
            MatchClock.open(c, room, r.getLong(2), binding.rules(), participants, state);
            int teams = r.getInt(6);
            if (teams > participants.size()) throw new IllegalArgumentException("Chưa đủ người cho số đội đã chọn");
            if (teams > 0 && binding.rules() instanceof StateRules.TeamRoster policy) {
                var assignment = policy.teams(state.clone(), participants, teams);
                TeamChat.assign(c, room, r.getLong(2), participants, assignment, teams);
            }
            byte[] visible = binding.rules().view(state.clone());
            if (state.length > 32768 || visible.length > 16384) throw new IllegalArgumentException();
            if (binding.rules() instanceof StateRules.Notices policy) {
                String text = "Bắt đầu ván " + r.getLong(2) + " · " + policy.openingNotice(visible.clone());
                try (var notice = query(c, "SELECT bzn_room_notice(?,?)", room, text)) {
                    notice.execute();
                }
            }
            try (var save = query(c, """
                    UPDATE hosted_match SET private_state=?,public_state=? WHERE room_id=? AND match_no=?
                    """, state, visible, room, r.getLong(2))) {
                save.executeUpdate();
            }
        }
    }

    private ErrorCode play(Connection c, long room, long user, RoomControl input, RoomView.Builder view)
            throws SQLException {
        var cmd = input.getPlay();
        UUID id = uuid(cmd.getActionId());
        if (id == null || cmd.getCommand() <= 0 || cmd.getPayload().size() > 16384) throw new IllegalArgumentException();
        var binding = rules.get(room);
        if (binding == null) return ErrorCode.ERROR_CODE_UNAVAILABLE;
        byte[] hash = digest(cmd.toByteArray());
        try (var q = query(c, """
                SELECT room_id,match_no,user_id,request_hash,version,reply FROM hosted_action WHERE action_id=?
                """, id); var r = q.executeQuery()) {
            if (r.next()) {
                if (r.getLong(1) != room || r.getLong(2) != input.getMatch() || r.getLong(3) != user
                        || !Arrays.equals(hash, r.getBytes(4))) return ErrorCode.ERROR_CODE_DUPLICATE_ACTION_MISMATCH;
                view.setReceipt(StateReceipt.newBuilder().setVersion(r.getLong(5)).setPayload(ByteString.copyFrom(r.getBytes(6))));
                return null;
            }
        }
        var game = binding.rules();
        byte[] state;
        String season;
        List<Long> roster;
        long version;
        Long singleAnswer = null;
        boolean shared = false;
        long epoch;
        try (var q = query(c, """
                SELECT a.players,a.private_state,a.version,a.module_id,a.rules_version,a.binding_id,a.season,
                       a.turn_no,a.turn_player,a.turn_version,
                       a.due_ms IS NULL OR a.due_ms<=floor(extract(epoch FROM clock_timestamp())*1000),
                       a.tick_hz,h.owner_epoch
                FROM hosted_match a JOIN room_module m USING(room_id) JOIN room_head h USING(room_id)
                WHERE a.room_id=? AND a.match_no=? AND a.stage='PLAYING' AND ?=ANY(a.players)
                  AND m.binding_id IS NOT DISTINCT FROM a.binding_id
                  AND m.module_id=a.module_id AND m.rules_version=a.rules_version
                  AND NOT EXISTS(SELECT FROM room_faulted WHERE room_id=a.room_id)
                  AND EXISTS(SELECT FROM node_lease l WHERE l.node_id=h.owner_node AND l.expires_at>clock_timestamp())
                FOR SHARE OF m,h
                """, room, input.getMatch(), user); var r = q.executeQuery()) {
            if (!r.next()) return ErrorCode.ERROR_CODE_PERMISSION_DENIED;
            version = r.getLong(3);
            epoch = r.getLong(13);
            if (game instanceof StateRules.Realtime || r.getInt(12) != 0) return ErrorCode.ERROR_CODE_PERMISSION_DENIED;
            if (!binding.module().equals(r.getString(4)) || game.version() != r.getInt(5)
                    || !Objects.equals(binding.pin(), r.getObject(6))) return ErrorCode.ERROR_CODE_UNAVAILABLE;
            state = r.getBytes(2);
            roster = players(r);
            season = r.getString(7);
            if (state == null) state = initial(game, roster);
            if (game instanceof StateRules.Timed timed) {
                shared = r.getLong(9) == 0;
                boolean revisable = shared && timed.revisable(state.clone());
                ErrorCode failure = MatchClock.check(c, room, input.getMatch(), user, cmd,
                        version, r.getLong(8), r.getLong(9), r.getLong(10), r.getBoolean(11), revisable);
                if (failure != null) return failure;
                if (shared && !revisable) singleAnswer = cmd.getTurn();
            } else if (version != cmd.getExpectedVersion() || cmd.getTurn() != 0 || r.getLong(8) != 0) {
                return ErrorCode.ERROR_CODE_STALE_STATE;
            }
        }
        var next = game.apply(state, user, cmd.getCommand(), cmd.getPayload().toByteArray());
        if (next.reply().length > 16384) throw new IllegalArgumentException();
        if (!transition(c, room, input.getMatch(), version, user, binding, roster, season, next.state(),
                cmd.getTurn(), !shared)) return ErrorCode.ERROR_CODE_STALE_STATE;
        try (var q = query(c, """
                INSERT INTO hosted_action(action_id,room_id,match_no,user_id,request_hash,version,reply,shared_turn)
                VALUES(?,?,?,?,?,?,?,?)
                """, id, room, input.getMatch(), user, hash, version + 1, next.reply(), singleAnswer)) {
            q.executeUpdate();
        }
        if (game instanceof StateRules.Timed) {
            try (var q = query(c, """
                    SELECT FROM room_head h JOIN node_lease l ON l.node_id=h.owner_node
                    WHERE h.room_id=? AND h.owner_epoch=? AND l.expires_at>clock_timestamp()
                    """, room, epoch); var r = q.executeQuery()) {
                if (!r.next()) return ErrorCode.ERROR_CODE_ROOM_MOVED;
            }
        }
        view.setReceipt(StateReceipt.newBuilder().setVersion(version + 1).setPayload(ByteString.copyFrom(next.reply())));
        return null;
    }

    /** Cả lệnh và hết giờ đều ở trong giao dịch đã khóa hosted_room. Máy chủ không gia hạn phiên người chơi. */
    static boolean transition(Connection c, long room, long match, long version, Long user, Binding binding,
                              List<Long> roster, String season, byte[] state, long turn, boolean mustAdvance)
            throws SQLException {
        var game = binding.rules();
        var visible = game.view(state.clone());
        boolean finished = game instanceof StateRules.Match policy && policy.finished(state.clone());
        if (state.length > 32768 || visible.length > 16384) throw new IllegalArgumentException();
        try (var q = query(c, "SELECT bzn_match_update(?,?,?,?,?,?,?)", room, match,
                version, user, visible, state, finished); var r = q.executeQuery()) {
            if (!r.next() || !r.getBoolean(1)) return false;
        }
        if (finished) finish(c, room, match, binding, season, roster, state);
        else if (game instanceof StateRules.Timed timed) {
            MatchClock.advance(c, room, match, timed, roster, state, turn, mustAdvance);
        }
        return true;
    }

    static void finish(Connection c, long room, long match, Binding binding, String season, List<Long> roster,
                       byte[] state) throws SQLException {
        if (binding.rules() instanceof StateRules.Scored scorer) {
            var scores = Map.copyOf(scorer.scores(state.clone(), roster));
            if (!scores.keySet().equals(java.util.Set.copyOf(roster))) throw new IllegalArgumentException();
            score(c, room, match, binding, season, scores);
            if (!season.isEmpty()) {
                try (var applied = query(c, "SELECT bzn_apply_rating(?,?)", room, match)) {
                    applied.execute();
                }
            }
        }
    }

    // Ghi điểm cùng lần chuyển trạng thái cuối. Thứ tự tăng dần tránh khóa chéo hai bảng cùng mùa.
    private static void score(Connection c, long room, long match, Binding game, String season,
                              Map<Long, Integer> scores) throws SQLException {
        try (var write = c.prepareStatement("""
                WITH score AS (
                    INSERT INTO hosted_score(room_id,match_no,user_id,points) VALUES(?,?,?,?) RETURNING user_id,points
                )
                INSERT INTO hosted_standing AS s(module_id,rules_version,season,user_id,points,played)
                SELECT ?,?,?,user_id,points,1 FROM score WHERE ?<>''
                ON CONFLICT(module_id,rules_version,season,user_id)
                DO UPDATE SET points=s.points+excluded.points,played=s.played+1
                """)) {
            for (var row : new java.util.TreeMap<>(scores).entrySet()) {
                write.setLong(1, room);
                write.setLong(2, match);
                write.setLong(3, row.getKey());
                write.setInt(4, row.getValue());
                write.setString(5, game.module());
                write.setInt(6, game.rules().version());
                write.setString(7, season);
                write.setString(8, season);
                write.addBatch();
            }
            write.executeBatch();
        }
    }

    private static void leaders(Connection c, RoomView.Builder view) throws SQLException {
        try (var q = query(c, """
                SELECT s.user_id,s.points,s.played FROM hosted_standing s JOIN room_module m
                    USING(module_id,rules_version)
                WHERE m.room_id=? AND s.season=? ORDER BY s.points DESC,s.user_id LIMIT 50
                """, view.getRoomId(), view.getSeason()); var rows = q.executeQuery()) {
            while (rows.next()) view.addStandings(MatchScore.newBuilder().setUserId(rows.getLong(1))
                    .setPoints(rows.getLong(2)).setPlayed(rows.getLong(3)));
        }
    }

    static List<Long> players(ResultSet r) throws SQLException {
        return List.of((Long[]) r.getArray("players").getArray());
    }

    private static byte[] initial(StateRules rules, List<Long> players) {
        return rules instanceof StateRules.Match match ? match.begin(players) : rules.initialState();
    }

    private void snapshot(Connection c, RoomView.Builder view, long user, RoomControl cmd) throws SQLException {
        long room = view.getRoomId();
        boolean history = cmd.getOperation() == RoomOperation.ROOM_OPERATION_HISTORY;
        var game = rules.get(room);
        boolean withVoice = !history && voiceEnabled && game != null && game.rules() instanceof StateRules.Voice;
        List<Long> speakers = List.of();
        boolean playing;
        try (var q = query(c, """
                SELECT h.host_id,h.idle_seconds,h.invite_only,s.capacity,h.last_match,
                       EXISTS(SELECT FROM duel_table WHERE room_id=h.room_id),h.season,
                       h.team_count,h.replay_days,h.active,h.last_notice_id,
                       floor(extract(epoch FROM h.start_deadline)*1000)::bigint,h.host_start_min
                FROM hosted_room h JOIN room_seating s USING(room_id) WHERE h.room_id=?
                """, room); var r = q.executeQuery()) {
            r.next();
            playing = r.getBoolean(10);
            if (!history) view.setLastNoticeId(r.getLong(11)).setStartDeadlineMs(r.getLong(12));
            if (!history && game != null) {
                int minimum = r.getInt(13);
                // Cùng chính sách với đồng hồ tại V29. Không gửi dữ liệu riêng hay danh mục từ.
                view.setProfile(RoomProfile.newBuilder().setModuleId(game.module())
                        .setRulesVersion(game.rules().version()).setMinimumPlayers(minimum)
                        .setHostStartSeconds(minimum > 0 ? 45 : 0));
            }
            view.setHost(r.getLong(1)).setIdleSeconds(r.getInt(2)).setInviteOnly(r.getBoolean(3))
                    .setCapacity(r.getInt(4)).setLastMatch(r.getLong(5)).setWallet(r.getBoolean(6))
                    .setSeason(r.getString(7)).setMode(mode(r.getBoolean(6), r.getString(7)))
                    .setTeamCount(r.getInt(8)).setReplayDays(r.getInt(9));
            if (!view.getSeason().isEmpty() && (cmd.getOperation() == RoomOperation.ROOM_OPERATION_CREATE
                    || cmd.getOperation() == RoomOperation.ROOM_OPERATION_START)) {
                var binding = rules.get(room);
                if (binding == null || !(binding.rules() instanceof StateRules.Scored)) {
                    throw new SQLException("Phòng xếp hạng thiếu luật tính điểm");
                }
            }
        }
        if (cmd.getOperation() == RoomOperation.ROOM_OPERATION_STANDINGS) {
            leaders(c, view);
            return;
        }
        if (!history) {
            try (var q = query(c, """
                    SELECT m.user_id,m.nickname,m.role,m.ready,m.remove_after,m.idle_until,m.membership_id,s.position
                    FROM hosted_member m LEFT JOIN lobby_seat s ON s.room_id=m.room_id AND s.user_id=m.user_id
                      AND s.confirmed AND s.released_ms IS NULL
                    WHERE m.room_id=? AND m.role IN ('PLAYER','OBSERVER') ORDER BY m.user_id
                    """, room); var r = q.executeQuery()) {
                while (r.next()) {
                    long member = r.getLong(1);
                    var item = RoomMember.newBuilder().setUserId(member).setNickname(r.getString(2))
                            .setRole(RoomRole.valueOf("ROOM_ROLE_" + r.getString(3))).setReady(r.getBoolean(4));
                    if (member == user) view.setMembershipId(r.getString(7));
                    if (member == user || view.getHost() == user) {
                        item.setRemoveAfter(r.getBoolean(5)).setIdleDeadlineMs(r.getTimestamp(6).getTime());
                    }
                    if (r.getObject(8) != null) item.setSeated(true).setSeat(r.getInt(8));
                    view.addMembers(item);
                }
            }
            try (var q = query(c, """
                    SELECT vote_id,proposal,approvals,deadline FROM hosted_vote WHERE room_id=? AND status='OPEN'
                    """, room); var r = q.executeQuery()) {
                if (r.next()) view.setVote(RoomBallot.newBuilder().setVoteId(r.getString(1))
                        .setProposal(RoomOperation.valueOf("ROOM_OPERATION_" + r.getString(2)))
                        .addAllApprovals(List.of((Long[]) r.getArray(3).getArray()))
                        .setDeadlineMs(r.getTimestamp(4).getTime()));
            }
        }
        // Lịch sử chỉ trả các trận chính người hỏi đã chơi. Con trỏ là mã trận nhỏ nhất trang trước.
        try (var q = query(c, """
                SELECT a.* FROM hosted_match a JOIN hosted_room h USING(room_id)
                WHERE a.room_id=? AND
                  CASE WHEN ? THEN a.ended_at IS NOT NULL AND ?=ANY(a.players) AND a.match_no<?
                       ELSE h.active AND a.group_id=h.group_id AND a.match_no=h.last_match END
                ORDER BY a.match_no DESC LIMIT 3
                """, room, history, user, cmd.getMatch() == 0 ? Long.MAX_VALUE : cmd.getMatch()); var r = q.executeQuery()) {
            while (r.next()) {
                var players = players(r);
                byte[] visible = r.getBytes("public_state");
                var binding = rules.get(room);
                if (!history && binding != null && "PLAYING".equals(r.getString("stage"))
                        && Objects.equals(binding.pin(), r.getObject("binding_id"))
                        && binding.module().equals(r.getString("module_id"))
                        && binding.rules().version() == r.getInt("rules_version")) {
                    byte[] state = r.getBytes("private_state");
                    if (state == null) {
                        state = initial(binding.rules(), players);
                        visible = binding.rules().view(state.clone());
                    }
                    if (withVoice) speakers = ((StateRules.Voice) binding.rules()).speakers(state.clone());
                    if (players.contains(user) && binding.rules() instanceof StateRules.PlayerView player) {
                        view.setPersonalState(ByteString.copyFrom(player.forPlayer(state, user)));
                    }
                }
                var match = RoomMatch.newBuilder().setMatch(r.getLong("match_no")).addAllPlayers(players)
                        .setVersion(r.getLong("version")).setStage(r.getString("stage"))
                        .setStartedMs(r.getTimestamp("started_at").getTime()).setModuleId(r.getString("module_id"))
                        .setRulesVersion(r.getInt("rules_version")).setPublicState(ByteString.copyFrom(visible));
                match.setTickHz(r.getInt("tick_hz")).setTick(r.getLong("tick_no"));
                if (r.getTimestamp("ended_at") != null) {
                    match.setEndedMs(r.getTimestamp("ended_at").getTime());
                } else if (r.getLong("turn_no") > 0) {
                    match.setTurn(r.getLong("turn_no")).setTurnPlayer(r.getLong("turn_player"))
                            .setTurnDeadlineMs(r.getLong("due_ms"));
                } else if (match.getTickHz() > 0 && players.contains(user)) {
                    var sequences = (Long[]) r.getArray("input_sequences").getArray();
                    match.setInputSequence(sequences[players.indexOf(user)]);
                }
                match.setMode(RoomMode.valueOf("ROOM_MODE_" + r.getString("mode"))).setSeason(r.getString("season"));
                if (history) {
                    try (var scores = query(c, """
                            SELECT user_id,points FROM hosted_score WHERE room_id=? AND match_no=? ORDER BY user_id
                            """, room, match.getMatch()); var rows = scores.executeQuery()) {
                        while (rows.next()) match.addScores(MatchScore.newBuilder()
                                .setUserId(rows.getLong(1)).setPoints(rows.getInt(2)).setPlayed(1));
                    }
                    view.addHistory(match);
                } else {
                    if (players.contains(user)) TeamChat.describe(c, room, match, user);
                    view.setCurrent(match);
                }
            }
        }
        if (withVoice && view.getCapacity() <= RoomVoice.MAX_PLAYERS) {
            // Cùng điều kiện với báo hiệu: ghế đã xác nhận, còn hạn ngồi, không bị đình chỉ hoặc cấm chat trong phòng.
            var voice = RoomVoice.eligible(c, room, playing ? speakers : null);
            if (voice.contains(user)) view.addAllVoicePlayers(voice);
        }
    }

    @Override public void close() {
        maintenance.close();
    }
}
