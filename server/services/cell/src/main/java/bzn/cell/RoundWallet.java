package bzn.cell;

import bzn.cluster.room.BetIntent;
import bzn.cluster.room.ExcludeDecision;
import bzn.cluster.room.HoldOutcome;
import bzn.cluster.room.Journaled;
import bzn.cluster.room.SettlementDecision;
import bzn.cluster.room.SettlementOutcome;
import bzn.cluster.room.SpinIntent;
import bzn.cluster.room.SpinOutcome;
import bzn.core.id.Uuid7;
import bzn.runtime.WalletPort;
import bzn.wallet.api.AccountIds;
import bzn.wallet.api.TxState;
import bzn.wallet.api.WalletRequest;
import bzn.wallet.api.WalletResult;
import bzn.wallet.api.WalletCommands;
import bzn.wallet.api.WalletStatus;
import java.util.concurrent.TimeUnit;
import java.util.function.LongUnaryOperator;
import java.util.function.ToLongFunction;

/** Nối quyết định đã ghi của phòng với ví trong một ô. Hạn giữ phải ổn định theo cùng ý định khi đổi chủ phòng. */
public record RoundWallet(WalletCommands wallet, long gameId, ToLongFunction<BetIntent> holdExpiresAt)
        implements WalletPort {

    /** Hạn chốt của mỗi ván lấy từ trạng thái bền. Khoản giữ hết hạn sau mốc đó 24 giờ. */
    public static RoundWallet withSettlementDeadlines(WalletCommands wallet, long gameId, LongUnaryOperator deadline) {
        return new RoundWallet(wallet, gameId,
                bet -> Math.addExact(deadline.applyAsLong(bet.round()), TimeUnit.HOURS.toMillis(24)));
    }

    @Override
    public HoldOutcome hold(Journaled<BetIntent> record) {
        BetIntent bet = record.value();
        var request = new WalletRequest.Hold(bet.transferId(), bet.userId(), bet.currency(), gameId,
                bet.amount(), holdExpiresAt.applyAsLong(bet));
        var result = submit(request);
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
        var result = submit(request);
        if (result.status() != WalletStatus.OK && result.status() != WalletStatus.DUPLICATE) {
            return false;
        }
        return switch (result.state()) {
            case VOIDED, REJECTED, EXPIRED, CANCELLED -> true;
            case null, default -> false;
        };
    }

    @Override
    public SettlementOutcome settle(Journaled<SettlementDecision> record) {
        SettlementDecision decision = record.value();
        BetIntent bet = decision.bet();
        if (decision.expired()) {
            long netWin = decision.payout() - bet.amount();
            if (netWin <= 0) {
                return SettlementOutcome.FINISHED;
            }
            var credit = new WalletRequest.Credit(Uuid7.derive(bet.transferId(), "expiry-comp"), bet.userId(),
                    bet.currency(), AccountIds.house(gameId, bet.currency()), netWin);
            return settlementOutcome(submit(credit), TxState.COMMITTED);
        }
        var result = submit(new WalletRequest.Settle(bet.transferId(), bet.userId(), decision.payout()));
        if (result.status() == WalletStatus.NOT_PENDING && result.state() == TxState.EXPIRED) {
            return SettlementOutcome.EXPIRED;
        }
        return settlementOutcome(result, TxState.POSTED);
    }

    @Override
    public SpinOutcome spin(Journaled<SpinIntent> record) {
        SpinIntent spin = record.value();
        var draw = spin.draw();
        var result = submit(new WalletRequest.Spin(spin.actionId(), spin.transferId(), spin.userId(), spin.currency(),
                gameId, gameId, spin.amount(), draw.payout(), draw.contribution(), draw.jackpot()));
        return switch (result.status()) {
            case OK, DUPLICATE -> switch (result.state()) {
                case COMMITTED -> new SpinOutcome(SpinOutcome.Status.PAID, result.jackpot());
                case REJECTED -> SpinOutcome.of(SpinOutcome.Status.REJECTED);
                case null, default -> SpinOutcome.of(SpinOutcome.Status.UNKNOWN);
            };
            case INSUFFICIENT_FUNDS -> SpinOutcome.of(SpinOutcome.Status.REJECTED);
            case MISMATCH -> SpinOutcome.of(SpinOutcome.Status.MISMATCH);
            case ACTION_EXPIRED, TX_EXPIRED -> SpinOutcome.of(SpinOutcome.Status.EXPIRED);
            default -> SpinOutcome.of(SpinOutcome.Status.UNKNOWN);
        };
    }

    private WalletResult submit(WalletRequest request) {
        return wallet.submit(request).orTimeout(5, TimeUnit.SECONDS).join();
    }

    /** OK hoặc DUPLICATE không kèm trạng thái là kết quả chưa đầy đủ: gửi lại cùng mã, không kết luận bị từ chối. */
    static SettlementOutcome settlementOutcome(WalletResult result, TxState expectedState) {
        return switch (result.status()) {
            case OK, DUPLICATE -> {
                if (result.state() == null) {
                    yield SettlementOutcome.UNKNOWN;
                }
                yield result.state() == expectedState ? SettlementOutcome.FINISHED : SettlementOutcome.REJECTED;
            }
            case OUTCOME_UNKNOWN, NOT_OWNER, OVERLOADED -> SettlementOutcome.UNKNOWN;
            default -> SettlementOutcome.REJECTED;
        };
    }
}
