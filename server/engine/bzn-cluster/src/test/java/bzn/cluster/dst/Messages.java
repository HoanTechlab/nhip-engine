package bzn.cluster.dst;

import bzn.cluster.room.BetIntent;
import bzn.cluster.room.HoldOutcome;
import bzn.cluster.room.RoomHost.BetReply;
import bzn.cluster.room.RoomHost.PlaceBet;
import bzn.cluster.room.RoomHost.RoundReply;
import java.util.UUID;

/** Thông điệp trên mạng giả của kịch bản S1. */
final class Messages {

    private Messages() {
    }

    record PlaceBetMsg(long roomId, PlaceBet cmd, long reqId) {
    }

    record BetReplyMsg(long roomId, long reqId, BetReply reply) {
    }

    record AdvanceMsg(long roomId) {
    }

    record RoundReplyMsg(long roomId, RoundReply reply) {
    }

    /** {@code senderEpoch}: thế hệ của chủ phòng lúc gửi (để đếm lệnh ví từ chủ cũ). */
    record HoldReq(String reqId, long roomId, BetIntent intent, long senderEpoch) {
    }

    record HoldResp(String reqId, HoldOutcome outcome) {
    }

    record CancelReq(String reqId, long roomId, UUID transferId, long senderEpoch) {
    }

    record CancelResp(String reqId) {
    }

    record ReplyTo(String to, long roomId, long reqId) {
    }
}
