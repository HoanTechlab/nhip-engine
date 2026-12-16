package bzn.cell;

import static bzn.cell.HostedRooms.query;

import bzn.cluster.room.StateRules;
import bzn.core.time.Clock;
import bzn.gateway.bus.NatsHeaders;
import bzn.gateway.bus.Subjects;
import bzn.protocol.client.v1alpha1.Envelope;
import bzn.protocol.client.v1alpha1.LiveAck;
import bzn.protocol.client.v1alpha1.LiveFrame;
import bzn.protocol.client.v1alpha1.LiveInput;
import bzn.protocol.client.v1alpha1.SystemOp;
import bzn.protocol.common.v1alpha1.ErrorCode;
import com.google.protobuf.ByteString;
import io.nats.client.impl.Headers;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Một lần kiểm thành viên cho toàn bộ mẫu điều khiển. Chỉ công bố sau khi ghi thành công. */
final class LiveBatch {
    record Sample(long user, long issued, UUID membership, long epoch, LiveInput input, String inbox, long received) {}

    private final long room;
    private final Clock clock;
    private final List<Sample> batch;
    private final Map<String, Envelope> replies = new HashMap<>();
    private String audience;
    private LiveFrame frame;
    private long wakeNanos;

    boolean finished() { return frame.getFinished(); }

    long delayMillis() {
        return Math.max(1, Math.ceilDiv(wakeNanos - clock.nanos(), 1_000_000L));
    }

    LiveBatch(long room, List<Sample> batch, Clock clock) {
        this.clock = clock;
        this.room = room;
        this.batch = batch;
    }

    private void reject(Sample sample, ErrorCode code) {
        replies.put(sample.inbox(), LobbyRoutes.error(code));
    }

    private List<Sample> eligible(Connection c, long match, long epoch) throws SQLException {
        var valid = new ArrayList<Sample>();
        if (batch.isEmpty()) return valid;
        try (var q = query(c, """
                SELECT i.ord FROM unnest(?::uuid[],?::bigint[],?::bigint[])
                    WITH ORDINALITY AS i(member,player,issued,ord)
                JOIN hosted_member m ON i.member=m.membership_id AND i.player=m.user_id
                WHERE m.room_id=? AND m.role='PLAYER' AND m.idle_until>clock_timestamp()
                  AND bzn_lock_player(m.user_id,i.issued)
                ORDER BY i.ord
                """, c.createArrayOf("uuid", batch.stream().map(Sample::membership).toArray()),
                c.createArrayOf("bigint", batch.stream().map(Sample::user).toArray()),
                c.createArrayOf("bigint", batch.stream().map(Sample::issued).toArray()), room);
                var r = q.executeQuery()) {
            while (r.next()) {
                var s = batch.get(r.getInt(1) - 1);
                if (s.epoch() != epoch) reject(s, ErrorCode.ERROR_CODE_ROOM_MOVED);
                else if (s.input().getMatch() != match) reject(s, ErrorCode.ERROR_CODE_STALE_STATE);
                else if (clock.nanos() - s.received() > 250_000_000L) reject(s, ErrorCode.ERROR_CODE_UNAVAILABLE);
                else valid.add(s);
            }
        }
        return valid;
    }

    void run(Connection c, ResultSet r, HostedRooms.Binding binding, long epoch) throws SQLException {
        var game = (StateRules.Realtime) binding.rules();
        audience = r.getString("audience");
        long match = r.getLong("match_no");
        long tick = r.getLong("tick_no");
        int hz = r.getInt("tick_hz");
        if (game.ticksPerSecond() != hz) throw new IllegalStateException("Sai tần số mô phỏng");
        var slice = MatchClock.slice(r.getLong("now_ms"), r.getLong("due_ms"), tick, hz);
        wakeNanos = clock.nanos() + (slice.nextDue() - r.getLong("now_ms")) * 1_000_000L;
        var players = HostedRooms.players(r);
        var sequences = (Long[]) r.getArray("input_sequences").getArray();
        var selected = new HashMap<Long, Sample>();
        var accepted = new ArrayList<Sample>();
        // Đường qua nút khác có thể đảo thứ tự mẫu. Chỉ mẫu lớn nhất của mỗi người được áp dụng.
        var candidates = eligible(c, match, epoch);
        candidates.sort(java.util.Comparator.comparingLong(s -> s.input().getSequence()));
        for (var sample : candidates) {
            int i = players.indexOf(sample.user());
            if (i < 0) continue;
            long seq = sample.input().getSequence();
            if (seq <= sequences[i] || seq - sequences[i] > 4096) {
                reject(sample, ErrorCode.ERROR_CODE_STALE_STATE);
            } else if (!game.acceptsInput(sample.input().getPayload().toByteArray())) {
                reject(sample, ErrorCode.ERROR_CODE_INVALID_ARGUMENT);
            } else {
                sequences[i] = seq;
                selected.put(sample.user(), sample);
                accepted.add(sample);
            }
        }
        var inputs = new ArrayList<StateRules.Input>();
        for (long player : players) {
            var sample = selected.get(player);
            if (sample != null) inputs.add(new StateRules.Input(player,
                    sample.input().getSequence(), sample.input().getPayload().toByteArray()));
        }
        // Không áp một mẫu mới vào các bước đã trôi qua khi chạy bù.
        byte[] state = r.getBytes("private_state");
        boolean finished = false;
        boolean sampled = false;
        for (int i = 1; i <= slice.steps(); i++) {
            sampled = i == slice.steps();
            state = game.step(state, ++tick, sampled ? List.copyOf(inputs) : List.of());
            if (state.length > 32768) throw new IllegalArgumentException("Trạng thái quá lớn");
            finished = game.finished(state.clone());
            if (finished) break;
        }
        var visible = game.view(state.clone());
        if (visible.length > 16384) throw new IllegalArgumentException("Ảnh công khai quá lớn");
        long version = r.getLong("version");
        var active = sampled ? selected.keySet().toArray() : new Object[0];
        // Gộp gia hạn, kiểm quyền ghi và chốt ảnh. Đã giữ khóa chia sẻ trên room_head từ đầu lượt.
        try (var save = query(c, """
                WITH renewed AS (
                    UPDATE hosted_member m SET idle_until=clock_timestamp()+make_interval(secs=>h.idle_seconds)
                    FROM hosted_room h WHERE h.room_id=? AND m.room_id=h.room_id AND m.user_id=ANY(?)
                      AND m.role='PLAYER' AND m.idle_until>clock_timestamp() RETURNING m.user_id
                )
                UPDATE hosted_match a SET tick_no=?,due_ms=?,input_sequences=?,private_state=?,public_state=?,
                        version=version+1
                WHERE a.room_id=? AND match_no=? AND stage='PLAYING' AND version=?
                  AND (SELECT count(*) FROM renewed)=?
                  AND EXISTS(SELECT FROM room_head h JOIN node_lease l ON l.node_id=h.owner_node
                      WHERE h.room_id=a.room_id AND h.owner_epoch=? AND l.expires_at>clock_timestamp())
                """, room, c.createArrayOf("bigint", active), tick, slice.nextDue(),
                sampled ? c.createArrayOf("bigint", sequences) : r.getArray("input_sequences"),
                state, visible, room, match, version, active.length, epoch)) {
            if (save.executeUpdate() != 1) throw new SQLException("Quyền ghi hoặc trận đã thay đổi");
        }
        if (finished) {
            try (var q = query(c, "SELECT bzn_hosted_end(?,?,'FINISHED')", room, match)) {
                q.execute();
            }
            HostedRooms.finish(c, room, match, binding, r.getString("season"), players, state);
        }
        frame = LiveFrame.newBuilder().setMatch(match).setTick(tick).setVersion(version + 1)
                .setPublicState(ByteString.copyFrom(visible)).setFinished(finished).build();
        for (var s : accepted) {
            if (!sampled) {
                reject(s, ErrorCode.ERROR_CODE_STALE_STATE);
                continue;
            }
            var ack = LiveAck.newBuilder().setSequence(s.input().getSequence()).setTick(tick)
                    .setApplied(s == selected.get(s.user())).build();
            replies.put(s.inbox(), Envelope.newBuilder().setBody(ack.toByteString()).build());
        }
    }

    void publish(io.nats.client.Connection bus, boolean committed) {
        for (var s : batch) {
            var reply = committed ? replies.get(s.inbox()) : null;
            if (reply == null) reply = LobbyRoutes.error(committed
                    ? ErrorCode.ERROR_CODE_PERMISSION_DENIED : ErrorCode.ERROR_CODE_UNAVAILABLE);
            bus.publish(s.inbox(), reply.toByteArray());
        }
        if (committed && frame != null && audience != null) {
            var headers = new Headers();
            headers.add(NatsHeaders.AUDIENCE, audience);
            bus.publish(Subjects.roomOut(room), headers, Envelope.newBuilder().setRoom(room)
                    .setOp(SystemOp.SYSTEM_OP_LIVE_FRAME_VALUE).setBody(frame.toByteString()).build().toByteArray());
        }
    }
}
