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
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.StringJoiner;
import java.util.concurrent.ConcurrentHashMap;
import javax.sql.DataSource;

/**
 * Báo hiệu cuộc gọi, không lưu SDP hay luồng âm thanh. Mỗi lệnh kiểm lại quyền trên dữ liệu đã commit mới nhất.
 * Báo hiệu không ghi dữ liệu nên không giữ khóa phòng, tránh tranh khóa với nước đi và biểu quyết (ADR-0066).
 */
final class RoomVoice implements AutoCloseable {
    static final int MAX_PLAYERS = 12;
    /** Số tín hiệu một người được gửi liên tiếp và tốc độ hồi lại mỗi giây. Đủ cho một lần vào phòng mười hai ghế. */
    static final int BURST = 24;
    static final double REFILL_PER_SECOND = 4;
    private static final int CACHE_LIMIT = 8192;
    private static final String ROSTER = """
            SELECT m.user_id,m.membership_id,p.revoked_ms
              FROM hosted_member m JOIN lobby_seat s USING(room_id,user_id)
              LEFT JOIN player_access p USING(user_id)
             WHERE m.room_id=? AND m.role='PLAYER' AND m.idle_until>clock_timestamp()
               AND s.released_ms IS NULL AND s.confirmed AND p.suspended IS NOT TRUE
               AND NOT EXISTS (SELECT FROM chat_mute t WHERE t.room_id=m.room_id
                       AND t.user_id=m.user_id AND t.until_at>clock_timestamp())
             ORDER BY m.user_id LIMIT ?
            """;

    private final Map<Long, HostedRooms.Binding> matches;
    private final Clock clock;
    private final boolean local;
    private final TurnCredentials relay;
    private final boolean socketAudio;
    private final Map<Long, SocketAudio> calls = new ConcurrentHashMap<>();
    private final Map<Long, Bucket> audioBuckets = new ConcurrentHashMap<>();
    private final Map<Long, Speakers> speakers = new ConcurrentHashMap<>();
    private final Map<Long, Bucket> buckets = new ConcurrentHashMap<>();

    private record Speakers(long match, long version, List<Long> ids) {}

    record Member(long id, String membership, String audience) {}

    private static final class Bucket {
        double tokens = BURST;
        long at;
    }

    RoomVoice(Map<Long, HostedRooms.Binding> matches, Clock clock, boolean local) {
        this.matches = Map.copyOf(matches);
        this.clock = clock;
        this.local = local;
        relay = local ? null : VoiceRelay.configured();
        socketAudio = !local && relay == null && "1".equals(System.getenv("BZN_VOICE_SOCKET"));
    }

    boolean remoteCredentials() {
        return relay instanceof CloudflareTurn;
    }

    @Override public void close() {
        if (relay != null) relay.close();
    }

    boolean enabled() {
        return local || relay != null || socketAudio;
    }

    static boolean directed(VoiceSignal in, long user, boolean local) {
        if (HostedRooms.uuid(in.getCallId()) == null) throw new IllegalArgumentException();
        boolean audio = in.getKind() == VoiceKind.VOICE_KIND_AUDIO;
        if (audio ? in.getAudio().size() != SocketAudio.FRAME_BYTES || (in.getAudio().byteAt(2) & 255) > 88
                || in.getMuted() : !in.getAudio().isEmpty()) throw new IllegalArgumentException();
        return switch (in.getKind()) {
            case VOICE_KIND_OFFER, VOICE_KIND_ANSWER -> {
                String sdp = in.getSdp();
                if (in.getPeer() <= 0 || in.getPeer() == user || HostedRooms.uuid(in.getPeerCallId()) == null
                        || HostedRooms.uuid(in.getExchangeId()) == null || !sdp.startsWith("v=0")
                        || in.getRestart() && in.getKind() != VoiceKind.VOICE_KIND_OFFER
                        || sdp.lines().filter(line -> line.startsWith("m=")).count() != 1
                        || sdp.lines().noneMatch(line -> line.startsWith("m=audio "))
                        || !local && sdp.lines().anyMatch(line -> line.startsWith("a=candidate:")
                                && !line.contains(" typ relay "))) throw new IllegalArgumentException();
                yield true;
            }
            case VOICE_KIND_JOIN, VOICE_KIND_PRESENCE, VOICE_KIND_LEAVE, VOICE_KIND_AUDIO -> {
                if (in.getPeer() != 0 || !in.getPeerCallId().isEmpty() || !in.getExchangeId().isEmpty()
                        || !in.getSdp().isEmpty() || in.getRestart()) throw new IllegalArgumentException();
                yield false;
            }
            default -> throw new IllegalArgumentException();
        };
    }

    /** Ngân sách riêng để âm thanh không lấy lượt của tín hiệu rời thoại và tắt mic. */
    boolean admit(long user, long now) {
        return admit(buckets, user, now, BURST, REFILL_PER_SECOND);
    }

    private static boolean admit(Map<Long, Bucket> buckets, long user, long now, int burst, double refill) {
        if (buckets.size() > 65_536) buckets.values().removeIf(b -> now - b.at > 60_000);
        var bucket = buckets.computeIfAbsent(user, ignored -> {
            var b = new Bucket();
            b.tokens = burst;
            b.at = now;
            return b;
        });
        synchronized (bucket) {
            bucket.tokens = Math.min(burst, bucket.tokens + Math.max(0, now - bucket.at) * refill / 1000);
            bucket.at = now;
            if (bucket.tokens < 1) return false;
            bucket.tokens -= 1;
            return true;
        }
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
        boolean audio = input.getKind() == VoiceKind.VOICE_KIND_AUDIO;
        if (audio && !socketAudio || direct && socketAudio) return error(ErrorCode.ERROR_CODE_INVALID_ARGUMENT);
        if (!(audio ? admit(audioBuckets, user, clock.millis(), 5, 15) : admit(user, clock.millis()))) {
            return error(ErrorCode.ERROR_CODE_RATE_LIMITED);
        }
        var membership = HostedRooms.membership(message);
        if (membership == null) return error(ErrorCode.ERROR_CODE_PERMISSION_DENIED);
        var access = VoiceAccess.newBuilder();
        var recipients = new StringJoiner(",");
        var eligible = new ArrayList<Member>();
        // Tự động commit từng câu lệnh, không khóa dòng. Ba truy vấn đọc theo khóa chính và chỉ mục của phòng.
        try (var c = db.getConnection()) {
            if (!playerAllowed(c, user, RequestUser.issued(message))) {
                return error(ErrorCode.ERROR_CODE_PERMISSION_DENIED);
            }
            List<Long> active = speakers(c, room, binding);
            boolean self = false;
            for (var m : roster(c, room)) {
                if (active != null && !active.contains(m.id())) continue;
                if (m.id() == user) {
                    // Mã tham gia cũ sau khi rời và vào lại không còn quyền gửi tín hiệu.
                    if (!membership.toString().equals(m.membership())) return error(ErrorCode.ERROR_CODE_PERMISSION_DENIED);
                    self = true;
                } else if (!socketAudio && (!direct || input.getPeer() == m.id())) recipients.add(m.audience());
                if (socketAudio) eligible.add(m);
                access.addPlayers(m.id());
            }
            if (access.getPlayersCount() > MAX_PLAYERS || !self || direct && recipients.length() == 0) {
                return error(ErrorCode.ERROR_CODE_PERMISSION_DENIED);
            }
        }
        if (socketAudio) {
            if (!calls.computeIfAbsent(room, ignored -> new SocketAudio())
                    .route(user, input, eligible, clock.millis(), access, recipients)) {
                return error(ErrorCode.ERROR_CODE_PERMISSION_DENIED);
            }
        } else if (input.getKind() == VoiceKind.VOICE_KIND_JOIN) {
            if (local) access.setLocalOnly(true);
            else if (!relay.grant(access, clock.millis(), user)) return error(ErrorCode.ERROR_CODE_UNAVAILABLE);
        }
        if (recipients.length() > 0) {
            var headers = new Headers();
            headers.add(NatsHeaders.AUDIENCE, recipients.toString());
            var event = VoiceSignal.newBuilder().setKind(input.getKind()).setPeer(user).setCallId(input.getCallId())
                    .setMuted(input.getMuted()).setPeerCallId(input.getPeerCallId())
                    .setExchangeId(input.getExchangeId()).setSdp(input.getSdp()).setRestart(input.getRestart())
                    .setAudio(input.getAudio()).build();
            bus.publish(Subjects.roomOut(room), headers, Envelope.newBuilder().setRoom(room)
                    .setOp(SystemOp.SYSTEM_OP_VOICE_EVENT_VALUE).setBody(event.toByteString()).build().toByteArray());
        }
        return audio ? Envelope.getDefaultInstance() : Envelope.newBuilder().setBody(access.build().toByteString()).build();
    }

    /**
     * Danh sách ghế được nghe và nói. Dùng chung cho ảnh chụp phòng và báo hiệu để giao diện không hiện quyền
     * mà máy chủ sẽ từ chối. speakers=null khi phòng chưa vào ván.
     */
    static List<Long> eligible(Connection c, long room, List<Long> speakers) throws SQLException {
        var ids = new ArrayList<Long>();
        for (var m : roster(c, room)) if (speakers == null || speakers.contains(m.id())) ids.add(m.id());
        return ids;
    }

    private static List<Member> roster(Connection c, long room) throws SQLException {
        var members = new ArrayList<Member>();
        try (var q = query(c, ROSTER, room, MAX_PLAYERS + 1); var r = q.executeQuery()) {
            while (r.next()) {
                String id = r.getString(2);
                Object revoked = r.getObject(3);
                members.add(new Member(r.getLong(1), id, revoked == null ? id : id + "=" + revoked));
            }
        }
        return members;
    }

    private static boolean playerAllowed(Connection c, long user, long issued) throws SQLException {
        try (var q = query(c, "SELECT bzn_player_allowed(?,?)", user, issued); var r = q.executeQuery()) {
            return r.next() && r.getBoolean(1);
        }
    }

    // null biểu thị phòng đang chờ. Trong ván luôn lọc theo danh sách do luật trả về.
    // Trạng thái riêng chỉ được đọc và giải mã khi số ván hoặc phiên bản trận đổi so với lần trước.
    private List<Long> speakers(Connection c, long room, HostedRooms.Binding binding) throws SQLException {
        var cached = speakers.get(room);
        try (var q = query(c, """
                SELECT h.active,a.module_id,a.binding_id,a.rules_version,a.stage,a.match_no,a.version,
                       CASE WHEN a.match_no IS DISTINCT FROM ? OR a.version IS DISTINCT FROM ? THEN a.private_state END
                  FROM hosted_room h JOIN room_seating s USING(room_id)
                  LEFT JOIN hosted_match a ON h.active AND a.room_id=h.room_id
                   AND a.group_id=h.group_id AND a.match_no=h.last_match WHERE h.room_id=? AND s.capacity<=?
                """, cached == null ? -1L : cached.match(), cached == null ? -1L : cached.version(), room, MAX_PLAYERS);
             var r = q.executeQuery()) {
            if (!r.next()) return List.of();
            if (!r.getBoolean(1)) {
                if (cached != null) speakers.remove(room);
                return null;
            }
            if (!binding.module().equals(r.getString(2)) || !Objects.equals(binding.pin(), r.getObject(3))
                    || binding.rules().version() != r.getInt(4) || !"PLAYING".equals(r.getString(5))) return List.of();
            long match = r.getLong(6), version = r.getLong(7);
            byte[] state = r.getBytes(8);
            if (state == null) {
                return cached != null && cached.match() == match && cached.version() == version ? cached.ids() : List.of();
            }
            List<Long> ids = List.copyOf(((StateRules.Voice) binding.rules()).speakers(state));
            if (speakers.size() >= CACHE_LIMIT) speakers.clear();
            speakers.put(room, new Speakers(match, version, ids));
            return ids;
        }
    }
}
