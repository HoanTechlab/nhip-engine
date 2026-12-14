package bzn.cell;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import bzn.protocol.client.v1alpha1.RoundAction;
import bzn.protocol.client.v1alpha1.SpinRequest;
import bzn.protocol.client.v1alpha1.StateCommand;
import com.google.protobuf.ByteString;
import org.junit.jupiter.api.Test;

class ActionIdTest {
    @Test
    void requireOneActionIdEvenWhenTheProtobufDecoderAcceptsTheLast() {
        String id = "0197846e-e400-7000-b900-123456789abc";
        var bet = RoundAction.newBuilder().setActionId(id).setAmount(50).build().toByteString();
        var spin = SpinRequest.newBuilder().setActionId(id).setAmount(42).build().toByteString();
        var state = StateCommand.newBuilder().setActionId(id).setPayload(bet).build().toByteString();
        var different = RoundAction.newBuilder().setActionId(id.replace('c', 'd')).build().toByteString();
        for (var body : new ByteString[] {bet, spin, state}) {
            RoundRoomRoutes.requireSingleActionId(body);
            assertThatThrownBy(() -> RoundRoomRoutes.requireSingleActionId(body.concat(different)))
                    .isInstanceOf(IllegalArgumentException.class);
        }
        assertThatThrownBy(() -> RoundRoomRoutes.requireSingleActionId(ByteString.EMPTY))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
