package bzn.cell;

import static bzn.cell.HostedRooms.query;
import static bzn.cell.LobbyRoutes.error;

import bzn.protocol.client.v1alpha1.Envelope;
import bzn.protocol.client.v1alpha1.MatchScore;
import bzn.protocol.client.v1alpha1.ReplayFrame;
import bzn.protocol.client.v1alpha1.ReplayInfo;
import bzn.protocol.client.v1alpha1.ReplayList;
import bzn.protocol.client.v1alpha1.ReplayListRequest;
import bzn.protocol.client.v1alpha1.ReplayPage;
import bzn.protocol.client.v1alpha1.ReplayRequest;
import bzn.protocol.client.v1alpha1.RoomMode;
import bzn.protocol.common.v1alpha1.ErrorCode;
import com.google.protobuf.ByteString;
import com.google.protobuf.InvalidProtocolBufferException;
import io.nats.client.Message;
import java.sql.SQLException;
import java.util.List;
import javax.sql.DataSource;

/** Đọc ảnh công khai và kết quả riêng của chính người xem. Không chạy lại bộ luật hoặc gọi ví. */
final class MatchReplay {
    private MatchReplay() { }

    static Envelope list(DataSource db, Message message, Envelope frame, long user)
            throws SQLException, InvalidProtocolBufferException {
        if (frame.getRoom() != 0 || frame.getBody().size() > 128) throw new IllegalArgumentException();
        var before = HostedRooms.uuid(ReplayListRequest.parseFrom(frame.getBody()).getBeforeId());
        var list = ReplayList.newBuilder();
        try (var c = db.getConnection()) {
            c.setAutoCommit(false);
            try {
                if (!RequestUser.allowed(c, user, message)) return error(ErrorCode.ERROR_CODE_PERMISSION_DENIED);
                try (var q = query(c, """
                        SELECT replay_id,room_id,match_no,module_id,rules_version,mode,season,
                               started_at,ended_at,replay_until,
                               CASE WHEN tick_hz>0 THEN tick_no*4/tick_hz ELSE version END
                          FROM hosted_match
                         WHERE stage='FINISHED' AND replay_id IS NOT NULL AND replay_until>statement_timestamp()
                           AND players @> ARRAY[?]::bigint[] AND (?::uuid IS NULL OR replay_id<?)
                         ORDER BY replay_id DESC LIMIT 21
                        """, user, before, before); var r = q.executeQuery()) {
                    while (r.next()) {
                        if (list.getItemsCount() == 20) {
                            list.setNextBeforeId(list.getItems(19).getReplayId());
                            break;
                        }
                        long start = r.getTimestamp(8).getTime();
                        list.addItems(ReplayInfo.newBuilder().setReplayId(r.getString(1)).setRoomId(r.getLong(2))
                                .setMatch(r.getLong(3)).setModuleId(r.getString(4)).setRulesVersion(r.getInt(5))
                                .setMode(RoomMode.valueOf("ROOM_MODE_" + r.getString(6))).setSeason(r.getString(7))
                                .setStartedMs(start).setDurationMs(Math.max(0, r.getTimestamp(9).getTime() - start))
                                .setExpiresMs(r.getTimestamp(10).getTime())
                                .setFrameCount("WALLET".equals(r.getString(6)) ? 3 : r.getLong(11) + 2));
                    }
                }
                return Envelope.newBuilder().setBody(list.build().toByteString()).build();
            } finally {
                c.rollback();
            }
        }
    }

    static Envelope page(DataSource db, Message message, Envelope frame, long user)
            throws SQLException, InvalidProtocolBufferException {
        long room = frame.getRoom();
        if (room <= 0 || frame.getBody().size() > 128) throw new IllegalArgumentException();
        var request = ReplayRequest.parseFrom(frame.getBody());
        long match = request.getMatch();
        if (match <= 0 || request.getFromFrame() < 0) throw new IllegalArgumentException();
        var page = ReplayPage.newBuilder().setRoomId(room).setMatch(match);
        try (var c = db.getConnection()) {
            c.setAutoCommit(false);
            try {
                if (!RequestUser.allowed(c, user, message)) return error(ErrorCode.ERROR_CODE_PERMISSION_DENIED);
                try (var q = query(c, """
                        SELECT module_id,rules_version,mode,season,players,started_at,ended_at,replay_until
                          FROM hosted_match WHERE room_id=? AND match_no=? AND stage='FINISHED'
                            AND ?=ANY(players) AND replay_until>clock_timestamp() FOR SHARE
                        """, room, match, user); var r = q.executeQuery()) {
                    if (!r.next()) return error(ErrorCode.ERROR_CODE_PERMISSION_DENIED);
                    long start = r.getTimestamp(6).getTime();
                    page.setModuleId(r.getString(1)).setRulesVersion(r.getInt(2))
                            .setMode(RoomMode.valueOf("ROOM_MODE_" + r.getString(3))).setSeason(r.getString(4))
                            .addAllPlayers(List.of((Long[]) r.getArray(5).getArray())).setStartedMs(start)
                            .setDurationMs(Math.max(0, r.getTimestamp(7).getTime() - start))
                            .setExpiresMs(r.getTimestamp(8).getTime());
                }
                try (var q = query(c, """
                        SELECT frame_no,version,elapsed_ms,stage,public_state FROM hosted_frame
                        WHERE room_id=? AND match_no=? AND frame_no>=? ORDER BY frame_no LIMIT 4
                        """, room, match, request.getFromFrame()); var r = q.executeQuery()) {
                    while (r.next()) {
                        if (page.getFramesCount() == 3) {
                            page.setNextFrame(r.getLong(1));
                            break;
                        }
                        page.addFrames(ReplayFrame.newBuilder().setIndex(r.getLong(1)).setVersion(r.getLong(2))
                                .setElapsedMs(r.getLong(3)).setStage(r.getString(4))
                                .setPublicState(ByteString.copyFrom(r.getBytes(5))));
                    }
                }
                if (page.getFramesCount() == 0) return error(ErrorCode.ERROR_CODE_NOT_FOUND);
                if (page.getMode() == RoomMode.ROOM_MODE_WALLET) {
                    // Truy vấn theo người chơi, không ghi vào hosted_frame hoặc trả lựa chọn đối thủ.
                    try (var q = query(c, """
                            SELECT CASE e.entry_id WHEN h.seat_a THEN h.choice_a ELSE h.choice_b END,
                                   CASE e.entry_id WHEN h.seat_a THEN h.change_a ELSE h.change_b END
                              FROM duel_hand h JOIN duel_entry e ON e.room_id=h.room_id
                                AND e.entry_id IN (h.seat_a,h.seat_b)
                             WHERE h.room_id=? AND h.hand_no=? AND h.settled AND h.void_reason IS NULL AND e.player=?
                            """, room, match, user); var r = q.executeQuery()) {
                        if (!r.next()) return error(ErrorCode.ERROR_CODE_PERMISSION_DENIED);
                        for (var item : page.getFramesBuilderList()) {
                            if (!"PLAYING".equals(item.getStage())) item.setMyChoice(r.getInt(1));
                            if ("FINISHED".equals(item.getStage())) item.setMyChange(r.getLong(2));
                        }
                    }
                }
                if (page.getNextFrame() == 0) {
                    try (var q = query(c, """
                            SELECT user_id,points FROM hosted_score WHERE room_id=? AND match_no=? ORDER BY user_id
                            """, room, match); var r = q.executeQuery()) {
                        while (r.next()) page.addScores(MatchScore.newBuilder().setUserId(r.getLong(1))
                                .setPoints(r.getInt(2)).setPlayed(1));
                    }
                }
                if (page.build().getSerializedSize() > 63 * 1024) return error(ErrorCode.ERROR_CODE_UNAVAILABLE);
                return Envelope.newBuilder().setBody(page.build().toByteString()).build();
            } finally {
                c.rollback();
            }
        }
    }
}
