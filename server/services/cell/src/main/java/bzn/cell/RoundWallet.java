package bzn.cell;

import bzn.cluster.room.BetIntent;
import bzn.cluster.room.ExcludeDecision;
import bzn.cluster.room.HoldOutcome;
import bzn.cluster.room.Journaled;
import bzn.runtime.WalletPort;
import bzn.wallet.api.WalletRequest;
import bzn.wallet.api.WalletService;
import bzn.wallet.api.WalletStatus;
import java.util.concurrent.TimeUnit;
import java.util.function.ToLongFunction;

/** Nối quyết định đã ghi của phòng với ví trong một ô. Hạn giữ phải ổn định theo cùng ý định khi đổi chủ phòng. */
public record RoundWallet(WalletService wallet, long gameId, ToLongFunction<BetIntent> holdExpiresAt)
        implements WalletPort {

    @Override
    public HoldOutcome hold(Journaled<BetIntent> record) {
        BetIntent bet = record.value();
        var request = new WalletRequest.Hold(bet.transferId(), bet.userId(), bet.currency(), gameId,
                bet.amount(), holdExpiresAt.applyAsLong(bet));
        var result = wallet.submit(request).orTimeout(5, TimeUnit.SECONDS).join();
        if (result.status() == WalletStatus.OK || result.status() == WalletStatus.DUPLICATE) {
            return switch (result.state()) {
                case PENDING -> HoldOutcome.HELD;
                case REJECTED -> HoldOutcome.REJECTED;
                case null, default -> HoldOutcome.UNKNOWN;
            };
        }
        return result.status() == WalletStatus.INSUFFICIENT_FUNDS || result.status() == WalletStatus.NO_ACCOUNT
                ? HoldOutcome.REJECTED : HoldOutcome.UNKNOWN;
    }

    @Override
    public boolean cancel(Journaled<ExcludeDecision> record) {
        ExcludeDecision decision = record.value();
        var request = new WalletRequest.Cancel(decision.transferId(), decision.userId());
        var result = wallet.submit(request).orTimeout(5, TimeUnit.SECONDS).join();
        if (result.status() != WalletStatus.OK && result.status() != WalletStatus.DUPLICATE) {
            return false;
        }
        return switch (result.state()) {
            case VOIDED, REJECTED, EXPIRED, CANCELLED -> true;
            case null, default -> false;
        };
    }
}
