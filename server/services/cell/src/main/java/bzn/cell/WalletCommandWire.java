package bzn.cell;

import bzn.protocol.internal.wallet.v1alpha1.CancelCommand;
import bzn.protocol.internal.wallet.v1alpha1.CreditCommand;
import bzn.protocol.internal.wallet.v1alpha1.HoldCommand;
import bzn.protocol.internal.wallet.v1alpha1.SettleCommand;
import bzn.protocol.internal.wallet.v1alpha1.SpinCommand;
import bzn.protocol.internal.wallet.v1alpha1.WalletCommandRequest;
import bzn.protocol.internal.wallet.v1alpha1.WalletCommandResponse;
import bzn.protocol.internal.wallet.v1alpha1.WalletCommandStatus;
import bzn.protocol.internal.wallet.v1alpha1.WalletTransactionState;
import bzn.wallet.api.TxState;
import bzn.wallet.api.WalletRequest;
import bzn.wallet.api.WalletResult;
import bzn.wallet.api.WalletStatus;
import java.util.UUID;

final class WalletCommandWire {

    private static final String STATUS_PREFIX = "WALLET_COMMAND_STATUS_";
    private static final String STATE_PREFIX = "WALLET_TRANSACTION_STATE_";

    private WalletCommandWire() {
    }

    static WalletCommandRequest encode(WalletRequest command) {
        var request = WalletCommandRequest.newBuilder().setUserId(command.userId()).setTxId(command.txId().toString());
        switch (command) {
            case WalletRequest.Hold hold -> request.setHold(HoldCommand.newBuilder()
                    .setCurrency(hold.currency()).setGameId(hold.game()).setAmount(hold.amount())
                    .setExpiresAtMs(hold.expiresAtMillis()));
            case WalletRequest.Settle settle -> request.setSettle(SettleCommand.newBuilder().setPayout(settle.payout()));
            case WalletRequest.Cancel ignored -> request.setCancel(CancelCommand.getDefaultInstance());
            case WalletRequest.Credit credit -> request.setCredit(CreditCommand.newBuilder()
                    .setCurrency(credit.currency()).setFromAccount(credit.fromAccount().toString())
                    .setAmount(credit.amount()));
            case WalletRequest.Spin spin -> {
                var operation = SpinCommand.newBuilder().setCurrency(spin.currency()).setGameId(spin.game())
                        .setPotId(spin.pot()).setBet(spin.bet()).setWin(spin.win())
                        .setContribution(spin.contribution());
                if (spin.actionId() != null) {
                    operation.setActionId(spin.actionId().toString());
                }
                if (spin.jackpot()) {
                    request.setJackpotSpin(operation);
                } else {
                    request.setSpin(operation);
                }
            }
        }
        return request.build();
    }

    static WalletRequest decode(WalletCommandRequest request) {
        long userId = request.getUserId();
        if (userId <= 0) {
            throw new IllegalArgumentException("Thiếu mã người chơi");
        }
        var txId = canonicalId(request.getTxId());
        return switch (request.getCommandCase()) {
            case HOLD -> {
                var hold = request.getHold();
                yield new WalletRequest.Hold(txId, userId, hold.getCurrency(), hold.getGameId(),
                        hold.getAmount(), hold.getExpiresAtMs());
            }
            case SETTLE -> new WalletRequest.Settle(txId, userId, request.getSettle().getPayout());
            case CANCEL -> new WalletRequest.Cancel(txId, userId);
            case CREDIT -> {
                var credit = request.getCredit();
                yield new WalletRequest.Credit(txId, userId, credit.getCurrency(), canonicalId(credit.getFromAccount()),
                        credit.getAmount());
            }
            case SPIN, JACKPOT_SPIN -> {
                boolean jackpot = request.getCommandCase() == WalletCommandRequest.CommandCase.JACKPOT_SPIN;
                var spin = jackpot ? request.getJackpotSpin() : request.getSpin();
                yield new WalletRequest.Spin(spin.hasActionId() ? canonicalId(spin.getActionId()) : null, txId, userId,
                        spin.getCurrency(), spin.getGameId(), spin.getPotId(), spin.getBet(), spin.getWin(),
                        spin.getContribution(), jackpot);
            }
            case COMMAND_NOT_SET -> throw new IllegalArgumentException("Thiếu lệnh ví");
        };
    }

    static WalletCommandResponse encode(WalletResult result) {
        var response = WalletCommandResponse.newBuilder()
                .setStatus(WalletCommandStatus.valueOf(STATUS_PREFIX + result.status().name()))
                .setAvailable(result.available()).setHeld(result.held()).setVersion(result.version())
                .setJackpot(result.jackpot());
        if (result.state() != null) {
            response.setState(WalletTransactionState.valueOf(STATE_PREFIX + result.state().name()));
        }
        return response.build();
    }

    static WalletResult decode(WalletCommandResponse response) {
        var statusName = response.getStatus().name();
        var stateName = response.getState().name();
        if (!statusName.startsWith(STATUS_PREFIX) || !stateName.startsWith(STATE_PREFIX)) {
            throw new IllegalArgumentException("Mã phản hồi ví chưa được hỗ trợ");
        }
        WalletStatus status = WalletStatus.valueOf(statusName.substring(STATUS_PREFIX.length()));
        TxState state = response.getState() == WalletTransactionState.WALLET_TRANSACTION_STATE_UNSPECIFIED
                ? null : TxState.valueOf(stateName.substring(STATE_PREFIX.length()));
        return new WalletResult(status, state, response.getAvailable(), response.getHeld(), response.getVersion(),
                response.getJackpot());
    }

    private static UUID canonicalId(String text) {
        UUID id = UUID.fromString(text);
        if (!id.toString().equalsIgnoreCase(text)) {
            throw new IllegalArgumentException("Mã UUID sai định dạng");
        }
        return id;
    }
}
