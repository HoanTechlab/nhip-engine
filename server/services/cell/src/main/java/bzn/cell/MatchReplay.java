package bzn.cell;

import static bzn.cell.HostedRooms.query;
import static bzn.cell.LobbyRoutes.error;

import bzn.protocol.client.v1alpha1.Envelope;
import bzn.protocol.client.v1alpha1.MatchScore;
import bzn.protocol.client.v1alpha1.ReplayFrame;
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

/** Chỉ đọc dữ liệu công khai đã ghi. Không chạy lại bộ luật, không gọi ví. */
final class MatchReplay {
    private MatchReplay() { }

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
