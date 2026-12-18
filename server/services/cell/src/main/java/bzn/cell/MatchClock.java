package bzn.cell;

import static bzn.cell.HostedRooms.query;

import bzn.cluster.room.StateRules;
import bzn.protocol.client.v1alpha1.StateCommand;
import bzn.protocol.common.v1alpha1.ErrorCode;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;

/** Thời gian tuyệt đối lấy từ cùng cơ sở dữ liệu đang khóa phòng. */
final class MatchClock {
    private MatchClock() {}

    static void open(Connection c, long room, long match, StateRules rules, List<Long> roster, byte[] state)
            throws SQLException {
        if (rules instanceof StateRules.Timed timed) {
            if (rules instanceof StateRules.Realtime) throw new IllegalArgumentException("Hai loại đồng hồ");
            advance(c, room, match, timed, roster, state, 0, true);
        } else if (rules instanceof StateRules.Realtime live) {
            int hz = live.ticksPerSecond();
            if (hz != 20 && hz != 30 && hz != 60) throw new IllegalArgumentException("Nhịp không hỗ trợ");
            try (var q = query(c, """
                    UPDATE hosted_match SET tick_hz=?,input_sequences=array_fill(0::bigint,ARRAY[cardinality(players)]),
                        due_ms=floor(extract(epoch FROM clock_timestamp())*1000)::bigint+?
                    WHERE room_id=? AND match_no=?
                    """, hz, offset(1, hz), room, match)) {
                q.executeUpdate();
            }
        }
    }

    /** Phiếu đồng ý không được hủy kết quả đã đến hạn nhưng chưa được xử lý. */
    static boolean overdue(Connection c, long room, long user, java.util.UUID membership) throws SQLException {
        try (var q = query(c, "SELECT bzn_hosted_lock(?)", room)) {
            q.execute();
        }
        try (var q = query(c, """
                SELECT FROM hosted_match a JOIN hosted_member m USING(room_id)
                WHERE a.room_id=? AND m.user_id=? AND m.membership_id=? AND m.role='PLAYER'
                  AND m.user_id=ANY(a.players) AND m.idle_until>clock_timestamp()
                  AND a.stage='PLAYING' AND a.turn_no>0
                  AND a.due_ms<=floor(extract(epoch FROM clock_timestamp())*1000)
                """, room, user, membership); var r = q.executeQuery()) {
            return r.next();
        }
    }

    static ErrorCode check(Connection c, long room, long match, long user, StateCommand cmd,
                           long version, long number, long player, long startVersion, boolean expired, boolean revisable)
            throws SQLException {
        if (number <= 0 || expired || cmd.getTurn() != number || cmd.getExpectedVersion() > version
                || cmd.getExpectedVersion() < startVersion) return ErrorCode.ERROR_CODE_STALE_STATE;
        if (player > 0) {
            if (user != player) return ErrorCode.ERROR_CODE_PERMISSION_DENIED;
            return cmd.getExpectedVersion() == version ? null : ErrorCode.ERROR_CODE_STALE_STATE;
        }
        if (revisable) {
            if (cmd.getExpectedVersion() == version) return null;
            // Cùng lượt có thể nhận đồng thời phiếu từ nhiều người. Chỉ chặn lệnh cũ của chính người gửi.
            try (var q = query(c, """
                    SELECT FROM hosted_action WHERE room_id=? AND match_no=? AND user_id=? AND version>? LIMIT 1
                    """, room, match, user, cmd.getExpectedVersion()); var r = q.executeQuery()) {
                return r.next() ? ErrorCode.ERROR_CODE_STALE_STATE : null;
            }
        }
        try (var q = query(c, """
                SELECT FROM hosted_action WHERE room_id=? AND match_no=? AND shared_turn=? AND user_id=?
                """, room, match, number, user); var r = q.executeQuery()) {
            return r.next() ? ErrorCode.ERROR_CODE_STALE_STATE : null;
        }
    }

    static void advance(Connection c, long room, long match, StateRules.Timed policy, List<Long> players,
                        byte[] state, long prior, boolean mustAdvance) throws SQLException {
        var turn = policy.turn(state.clone());
        if (turn.number() == prior && !mustAdvance && turn.player() == 0) return;
        if (turn.number() != prior + 1 || turn.player() > 0 && !players.contains(turn.player())) {
            throw new IllegalArgumentException("Luật trả về sai lượt hoặc sai người chơi");
        }
        try (var q = query(c, """
                UPDATE hosted_match SET turn_no=?,turn_player=?,turn_version=version,
                    due_ms=floor(extract(epoch FROM clock_timestamp())*1000)::bigint+?
                WHERE room_id=? AND match_no=? AND stage='PLAYING'
                """, turn.number(), turn.player(), turn.millis(), room, match)) {
            if (q.executeUpdate() != 1) throw new SQLException("Lượt đã đóng");
        }
    }

    // Tính từ mốc gốc, không cộng dồn sai số làm tròn 16,67 ms thành 17 ms mỗi bước.
    static long offset(long tick, int hz) {
        return (tick * 1000L + hz - 1) / hz;
    }

    record Slice(int steps, long nextDue) {}

    /** Sau gián đoạn dài, tạm dừng phần thời gian mất. Không chạy bù vô hạn trong một giao dịch. */
    static Slice slice(long now, long due, long tick, int hz) {
        long origin = due - offset(tick + 1, hz);
        int steps = 1;
        while (steps < 4 && origin + offset(tick + steps + 1, hz) <= now) steps++;
        long next = origin + offset(tick + steps + 1, hz);
        return new Slice(steps, next > now ? next : now + offset(1, hz));
    }
}
