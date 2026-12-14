package bzn.cluster.room;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import bzn.cluster.room.RoomHost.PlaySpin;
import bzn.cluster.room.RoomHost.SpinReply;
import bzn.cluster.room.RoomHost.SpinStatus;
import java.util.List;
import org.junit.jupiter.api.Test;

class InstantParametersTest {
    private static final class Example implements InstantRules {
        int draws;
        public boolean accepts(long amount) { return amount == 10; }
        public Draw draw(int currency, long amount) { throw new AssertionError("Thiếu tham số"); }
        public boolean accepts(int currency, long amount, byte[] parameters) {
            return currency == 1 && accepts(amount) && parameters.length == 1 && parameters[0] >= 0 && parameters[0] < 4;
        }
        public Draw draw(int currency, long amount, byte[] parameters) {
            return new Draw(List.of((int) parameters[0], ++draws), 20, 1, false);
        }
    }

    @Test
    void commitThenLoseReplyReplayOriginalAndRejectChangedParametersEverywhere() {
        var rules = new Example();
        var io = new RoomHarness(722);
        io.start(rules);
        var id = io.ids.next();
        byte[] data = {2};
        var cmd = new PlaySpin(id, 55, 1, 10, data);
        data[0] = 3;
        var changed = new PlaySpin(id, 55, 1, 10, data);
        var invalid = new PlaySpin(id, 55, 1, 10, new byte[] {4});
        io.host.playSpin(invalid, "A");
        assertThat(((SpinReply) io.replies.remove()).status()).isEqualTo(SpinStatus.INVALID);
        assertThat(io.pending).isNull();
        io.host.playSpin(cmd, "A");
        io.host.playSpin(changed, "B");
        assertThat(((SpinReply) io.replies.remove()).status()).isEqualTo(SpinStatus.MISMATCH);
        assertThat(io.spins).isEmpty();
        io.commit();
        var first = io.spins.remove();
        assertThat(first.draw().values()).containsExactly(2, 1);
        io.start(rules);
        assertThat(io.spins.remove()).isEqualTo(first);
        io.host.onSpinResult(first.transferId(), SpinOutcome.of(SpinOutcome.Status.PAID));
        io.commit();
        io.host.playSpin(changed, "B");
        assertThat(((SpinReply) io.replies.remove()).status()).isEqualTo(SpinStatus.MISMATCH);
        io.host.playSpin(cmd, "B");
        assertThat(((SpinReply) io.replies.remove()).intent()).isEqualTo(first);
        var snapshot = io.host.ledger().encode();
        var spin = BetLedger.decode(snapshot).spinByAction(id);
        assertThat(spin.intent()).isEqualTo(first);
        var row = ReceiptCodec.spin(spin);
        assertThat(ReceiptCodec.replaySpin(row, changed).status()).isEqualTo(SpinStatus.MISMATCH);
        assertThat(ReceiptCodec.replaySpin(row, cmd).intent()).isEqualTo(first);
        assertThat(rules.draws).isOne();
        assertThat(io.spins).isEmpty();
        assertThatThrownBy(() -> new PlaySpin(id, 55, 1, 10, new byte[1025]))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
