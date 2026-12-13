package bzn.cell;

import static org.assertj.core.api.Assertions.assertThat;

import bzn.cluster.room.SettlementOutcome;
import bzn.wallet.api.TxState;
import bzn.wallet.api.WalletResult;
import bzn.wallet.api.WalletStatus;
import org.junit.jupiter.api.Test;

/** T-W0-ERR: phòng chỉ kết luận chốt thất bại khi ví trả trạng thái cuối rõ ràng. */
class RoundWalletTest {

    private static WalletResult result(WalletStatus status, TxState state) {
        return new WalletResult(status, state, 0, 0, 0);
    }

    @Test
    void settlementWithoutStateIsRetriedNotRejected() {
        assertThat(RoundWallet.settlementOutcome(WalletResult.of(WalletStatus.OVERLOADED), TxState.POSTED))
                .isEqualTo(SettlementOutcome.UNKNOWN);
        assertThat(RoundWallet.settlementOutcome(WalletResult.of(WalletStatus.DUPLICATE), TxState.POSTED))
                .isEqualTo(SettlementOutcome.UNKNOWN);
        assertThat(RoundWallet.settlementOutcome(WalletResult.of(WalletStatus.OK), TxState.COMMITTED))
                .isEqualTo(SettlementOutcome.UNKNOWN);
        assertThat(RoundWallet.settlementOutcome(WalletResult.of(WalletStatus.OUTCOME_UNKNOWN), TxState.POSTED))
                .isEqualTo(SettlementOutcome.UNKNOWN);
    }

    @Test
    void finalStatesKeepTheirMeaning() {
        assertThat(RoundWallet.settlementOutcome(result(WalletStatus.OK, TxState.POSTED), TxState.POSTED))
                .isEqualTo(SettlementOutcome.FINISHED);
        assertThat(RoundWallet.settlementOutcome(result(WalletStatus.DUPLICATE, TxState.POSTED), TxState.POSTED))
                .isEqualTo(SettlementOutcome.FINISHED);
        assertThat(RoundWallet.settlementOutcome(result(WalletStatus.DUPLICATE, TxState.VOIDED), TxState.POSTED))
                .isEqualTo(SettlementOutcome.REJECTED);
        assertThat(RoundWallet.settlementOutcome(WalletResult.of(WalletStatus.MISMATCH), TxState.COMMITTED))
                .isEqualTo(SettlementOutcome.REJECTED);
    }
}
