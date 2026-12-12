package bzn.runtime;

import bzn.cluster.room.BetIntent;
import bzn.cluster.room.ExcludeDecision;
import bzn.cluster.room.HoldOutcome;
import bzn.cluster.room.Journaled;
import bzn.cluster.room.SettlementDecision;
import bzn.cluster.room.SettlementOutcome;
import bzn.cluster.room.SpinIntent;
import bzn.cluster.room.SpinOutcome;

/**
 * Cổng ví (lời gọi chặn, chạy trên luồng ảo). Chỉ nhận giá trị đã ghi journal. Ném ngoại lệ hoặc trả
 * {@link HoldOutcome#UNKNOWN} nghĩa là không rõ; phòng sẽ thử lại với cùng transferId.
 */
public interface WalletPort {

    HoldOutcome hold(Journaled<BetIntent> intent);

    /** True khi ví xác nhận mã đã huỷ, hoặc đã có bia mộ, hoặc đã kết thúc không giữ tiền. */
    boolean cancel(Journaled<ExcludeDecision> decision);

    default SpinOutcome spin(Journaled<SpinIntent> intent) {
        return SpinOutcome.of(SpinOutcome.Status.UNKNOWN);
    }

    /** Các cổng ví dành riêng cho diễn tập đặt cược có thể không hỗ trợ chốt. */
    default SettlementOutcome settle(Journaled<SettlementDecision> decision) {
        return SettlementOutcome.REJECTED;
    }
}
