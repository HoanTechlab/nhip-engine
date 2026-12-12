package bzn.cluster.room;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import bzn.journal.JournalEntry;
import java.nio.ByteBuffer;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class GameCodecTest {
    @Test
    void selectionZeroKeepsItsDeadline() {
        var intent = new BetIntent(UUID.randomUUID(), UUID.randomUUID(), 3, 42, 1, 100, 0, 5000);
        var entry = BetRoomCodec.intent(UUID.randomUUID(), intent);
        assertThat(BetRoomCodec.readIntent(entry.payload())).isEqualTo(intent);
    }

    @Test
    void replaysV1AndVariableResultsInTheSameSnapshot() {
        var ledger = new BetLedger();
        var original = spin(List.of(0, 1, 127, 128, 255));
        var legacy = BetRoomCodec.spin(UUID.randomUUID(), original);
        var bytes = ByteBuffer.allocate(75).put((byte) 1);
        for (var id : List.of(original.transferId(), original.actionId())) {
            bytes.putLong(id.getMostSignificantBits()).putLong(id.getLeastSignificantBits());
        }
        bytes.putLong(42).putInt(1).putLong(100).put(new byte[] {0, 1, 127, -128, -1})
                .putLong(39).putLong(1).put((byte) 0);
        assertThat(legacy.payload()).containsExactly(bytes.array());
        ledger.apply(new JournalEntry(1, 1, legacy.recordId(), legacy.kind(), bytes.array()));
        byte[] snapshot = ledger.encode();
        assertThat(snapshot[0]).isEqualTo((byte) 3);
        ledger = BetLedger.decode(snapshot);
        var custom = spin(List.of(-5, 987654, 1024));
        var entry = BetRoomCodec.spin(UUID.randomUUID(), custom);
        assertThat(entry.payload()[0]).isEqualTo((byte) 2);
        ledger.apply(new JournalEntry(2, 1, entry.recordId(), entry.kind(), entry.payload()));
        snapshot = ledger.encode();
        assertThat(snapshot[0]).isEqualTo((byte) 4);
        var recovered = BetLedger.decode(snapshot);
        assertThat(recovered.spinByAction(original.actionId()).intent()).isEqualTo(original);
        assertThat(recovered.spinByAction(custom.actionId()).intent()).isEqualTo(custom);
        assertThatThrownBy(() -> spin(Collections.nCopies(1025, 1))).isInstanceOf(IllegalArgumentException.class);
    }

    private static SpinIntent spin(List<Integer> values) {
        return new SpinIntent(UUID.randomUUID(), UUID.randomUUID(), 42, 1, 100,
                new InstantRules.Draw(values, 39, 1, false));
    }
}
