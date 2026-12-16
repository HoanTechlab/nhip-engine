package bzn.cell;

import static bzn.cell.HostedRooms.query;
import static bzn.cell.LobbyRoutes.error;

import bzn.cluster.room.StateRules;
import bzn.core.time.Clock;
import bzn.gateway.bus.NatsHeaders;
import bzn.gateway.bus.Subjects;
import bzn.protocol.client.v1alpha1.Envelope;
import bzn.protocol.client.v1alpha1.SystemOp;
import bzn.protocol.client.v1alpha1.VoiceAccess;
import bzn.protocol.client.v1alpha1.VoiceKind;
import bzn.protocol.client.v1alpha1.VoiceSignal;
import bzn.protocol.common.v1alpha1.ErrorCode;
import com.google.protobuf.InvalidProtocolBufferException;
import io.nats.client.Message;
import io.nats.client.impl.Headers;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.StringJoiner;
import javax.sql.DataSource;

/** Báo hiệu cuộc gọi, không lưu SDP hay luồng âm thanh. Mỗi lệnh đều kiểm lại ghế dưới khóa phòng. */
final class RoomVoice {
    private final Map<Long, HostedRooms.Binding> matches;
    private final Clock clock;
    private final boolean local;
    private final VoiceRelay relay;

    RoomVoice(Map<Long, HostedRooms.Binding> matches, Clock clock, boolean local) {
        this.matches = Map.copyOf(matches);
        this.clock = clock;
        this.local = local;
        relay = local ? null : VoiceRelay.configured();
    }

    boolean enabled() {
        return local || relay != null;
    }

    static boolean directed(VoiceSignal in, long user, boolean local) {
        if (HostedRooms.uuid(in.getCallId()) == null) throw new IllegalArgumentException();
        return switch (in.getKind()) {
            case VOICE_KIND_OFFER, VOICE_KIND_ANSWER -> {
                String sdp = in.getSdp();
                if (in.getPeer() <= 0 || in.getPeer() == user || HostedRooms.uuid(in.getPeerCallId()) == null
                        || HostedRooms.uuid(in.getExchangeId()) == null || !sdp.startsWith("v=0")
                        || sdp.lines().filter(line -> line.startsWith("m=")).count() != 1
                        || sdp.lines().noneMatch(line -> line.startsWith("m=audio "))
                        || !local && sdp.lines().anyMatch(line -> line.startsWith("a=candidate:")
                                && !line.contains(" typ relay "))) throw new IllegalArgumentException();
                yield true;
            }
            case VOICE_KIND_JOIN, VOICE_KIND_PRESENCE, VOICE_KIND_LEAVE -> {
                if (in.getPeer() != 0 || !in.getPeerCallId().isEmpty() || !in.getExchangeId().isEmpty()
                        || !in.getSdp().isEmpty()) throw new IllegalArgumentException();
                yield false;
            }
            default -> throw new IllegalArgumentException();
        };
    }

    Envelope handle(DataSource db, io.nats.client.Connection bus, Message message, Envelope frame, long user)
            throws SQLException, InvalidProtocolBufferException {
        long room = frame.getRoom();
        var binding = matches.get(room);
        if (room <= 0 || frame.getBody().size() > 16_384) throw new IllegalArgumentException();
        var input = VoiceSignal.parseFrom(frame.getBody());
        boolean direct = directed(input, user, local);
        if (binding == null || !(binding.rules() instanceof StateRules.Voice) || !enabled()) {
            return error(ErrorCode.ERROR_CODE_UNAVAILABLE);
        }
        var access = VoiceAccess.newBuilder();
        var recipients = new StringJoiner(",");
        try (var c = db.getConnection()) {
            c.setAutoCommit(false);
            try {
                if (HostedRooms.membership(message) == null || !RequestUser.allowed(c, user, message)
                        || !HostedRooms.allowed(c, message, room, user, true, false)) {
                    return error(ErrorCode.ERROR_CODE_PERMISSION_DENIED);
                }
                List<Long> active = speakers(c, room, binding);
                try (var q = query(c, """
                        SELECT m.user_id,concat_ws('=',m.membership_id,p.revoked_ms)
                          FROM hosted_member m JOIN lobby_seat s USING(room_id,user_id)
                          LEFT JOIN player_access p USING(user_id)
                         WHERE m.room_id=? AND m.role='PLAYER' AND m.idle_until>clock_timestamp()
                           AND s.released_ms IS NULL AND s.confirmed AND p.suspended IS NOT TRUE
                           AND NOT EXISTS (SELECT FROM chat_mute t WHERE t.room_id IN (0,m.room_id)
                                   AND t.user_id=m.user_id AND t.until_at>clock_timestamp())
                         LIMIT 9
                        """, room); var r = q.executeQuery()) {
                    while (r.next()) {
                        long id = r.getLong(1);
                        if (active != null && !active.contains(id)) continue;
                        access.addPlayers(id);
                        if (id != user && (!direct || input.getPeer() == id)) recipients.add(r.getString(2));
                    }
                }
                if (access.getPlayersCount() > 8 || !access.getPlayersList().contains(user)
                        || direct && recipients.length() == 0) return error(ErrorCode.ERROR_CODE_PERMISSION_DENIED);
                c.commit();
            } finally {
                c.rollback();
            }
        }
        if (input.getKind() == VoiceKind.VOICE_KIND_JOIN) {
            if (local) access.setLocalOnly(true);
            else relay.grant(access, clock.millis(), user);
        }
        if (recipients.length() > 0) {
            var headers = new Headers();
            headers.add(NatsHeaders.AUDIENCE, recipients.toString());
            var event = VoiceSignal.newBuilder().setKind(input.getKind()).setPeer(user).setCallId(input.getCallId())
                    .setMuted(input.getMuted()).setPeerCallId(input.getPeerCallId())
                    .setExchangeId(input.getExchangeId()).setSdp(input.getSdp()).build();
            bus.publish(Subjects.roomOut(room), headers, Envelope.newBuilder().setRoom(room)
                    .setOp(SystemOp.SYSTEM_OP_VOICE_EVENT_VALUE).setBody(event.toByteString()).build().toByteArray());
        }
        return Envelope.newBuilder().setBody(access.build().toByteString()).build();
    }

    // null biểu thị phòng đang chờ. Trong ván luôn lọc theo danh sách do luật trả về.
    private static List<Long> speakers(Connection c, long room, HostedRooms.Binding binding) throws SQLException {
        try (var q = query(c, """
                SELECT h.active,a.module_id,a.binding_id,a.rules_version,a.private_state,a.stage
                  FROM hosted_room h JOIN room_seating s USING(room_id)
                  LEFT JOIN hosted_match a ON h.active AND a.room_id=h.room_id
                   AND a.group_id=h.group_id AND a.match_no=h.last_match WHERE h.room_id=? AND s.capacity<=8
                """, room); var r = q.executeQuery()) {
            if (!r.next()) return List.of();
            if (!r.getBoolean(1)) return null;
            byte[] state = r.getBytes(5);
            if (!binding.module().equals(r.getString(2)) || !Objects.equals(binding.pin(), r.getObject(3))
                    || binding.rules().version() != r.getInt(4) || state == null || !"PLAYING".equals(r.getString(6))) return List.of();
            return ((StateRules.Voice) binding.rules()).speakers(state);
        }
    }
}
