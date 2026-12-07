package bzn.cell;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import bzn.core.id.Uuid7Generator;
import bzn.protocol.internal.wallet.v1alpha1.WalletCommandRequest;
import bzn.protocol.internal.wallet.v1alpha1.WalletCommandResponse;
import bzn.wallet.api.AccountIds;
import bzn.wallet.api.TxState;
import bzn.wallet.api.WalletRequest;
import bzn.wallet.api.WalletResult;
import bzn.wallet.api.WalletStatus;
import java.util.List;
import org.junit.jupiter.api.Test;

class WalletCommandWireTest {

    @Test
    void validatesStableIdentifiersAndCarriesEachMoneyCommand() throws Exception {
        var ids = Uuid7Generator.system();
        var tx = ids.next();
        var action = ids.next();
        long user = 4_000_000_000L;
        long amount = 9_007_199_254_740_993L;
        List<WalletRequest> commands = List.of(
                new WalletRequest.Hold(tx, user, 1, 41, amount, 1_900_000_000_000L),
                new WalletRequest.Settle(tx, user, amount),
                new WalletRequest.Cancel(tx, user),
                new WalletRequest.Credit(tx, user, 2, AccountIds.house(41, 2), amount),
                new WalletRequest.Spin(action, tx, user, 1, 41, 32, amount, amount, 123),
                new WalletRequest.Spin(null, tx, user, 1, 41, 32, amount, amount, 123));
        for (WalletRequest command : commands) {
            byte[] payload = WalletCommandWire.encode(command).toByteArray();
            assertThat(WalletCommandWire.decode(WalletCommandRequest.parseFrom(payload))).isEqualTo(command);
        }
        var incomplete = WalletCommandRequest.newBuilder().setTxId(tx.toString()).setUserId(user).build();
        assertThatThrownBy(() -> WalletCommandWire.decode(incomplete)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> WalletCommandWire.decode(
                WalletCommandWire.encode(commands.getFirst()).toBuilder().setTxId("1-2-3-4-5").build()))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void carriesAllStatusesAndTransactionStatesWithoutChangingMeaning() throws Exception {
        for (WalletStatus status : WalletStatus.values()) {
            var result = WalletResult.of(status);
            assertThat(WalletCommandWire.decode(WalletCommandResponse.parseFrom(
                    WalletCommandWire.encode(result).toByteArray()))).isEqualTo(result);
        }
        for (TxState state : TxState.values()) {
            var result = new WalletResult(WalletStatus.DUPLICATE, state, 100, 11, 12345678901L);
            assertThat(WalletCommandWire.decode(WalletCommandResponse.parseFrom(
                    WalletCommandWire.encode(result).toByteArray()))).isEqualTo(result);
        }
    }

    @Test
    void parsesPartitionAssignmentAndRejectsOverlapWithinOneConfig() {
        assertThat(WalletMain.partitions(" 0-2, 23, 1023 ")).containsExactly(0, 1, 2, 23, 1023);
        assertThatThrownBy(() -> WalletMain.partitions("0-3,3-4")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> WalletMain.partitions("1024")).isInstanceOf(IllegalArgumentException.class);
    }
}
