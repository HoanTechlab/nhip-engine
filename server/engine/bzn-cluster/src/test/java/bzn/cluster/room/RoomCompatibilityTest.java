package bzn.cluster.room;

import static org.assertj.core.api.Assertions.assertThat;

import bzn.journal.Snapshot;
import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Dấu vết nhị phân của bản E3, giữ cố định đồng hồ, nguồn mã và luật. */
class RoomCompatibilityTest {
    // Băm trực tiếp ảnh tạo bởi bản 795ff4a trước khi tách bộ xử lý.
    private static final List<String> LEGACY_SNAPSHOTS = List.of(
            "01a85ded3492b516d8dc47e98a6274f052b1d3a8da5cf8d25b1c6a460afa91f8",
            "cc7180f1dac13af93f0cc83aef1096f973f507a9acdb4aa74c30c94809274999",
            "6be1df9e124da2910bac0e88fd52d20567f34df496b84b75c75e2d2b3367325d",
            "2aa7c0d1868b032a6597149e1d5239d84dd37336577d8e489a3987a87cb90f49");

    private static String digest(RoomHarness io) throws Exception {
        var hash = MessageDigest.getInstance("SHA-256");
        for (var e : io.journal) {
            var id = e.recordId();
            hash.update(ByteBuffer.allocate(38).putLong(e.seq()).putLong(e.epoch()).putShort(e.kind())
                    .putLong(id.getMostSignificantBits()).putLong(id.getLeastSignificantBits())
                    .putInt(e.payload().length).array());
            hash.update(e.payload());
        }
        return HexFormat.of().formatHex(hash.digest());
    }

    @Test
    void roundJournalAndMoneyAreStableAcrossTwoSnapshots() throws Exception {
        var io = new RoomHarness(843);
        io.start(null);
        var cmd = new RoomHost.PlaceBet(io.ids.next(), 1, 8, 1, 100);
        io.host.placeBet(cmd, "A");
        io.commit();
        var bet = io.holds.remove();
        assertThat(bet).isEqualTo(new BetIntent(bet.transferId(), cmd.actionId(), 1, 8, 1, 100));
        io.host.onHoldResult(bet.transferId(), HoldOutcome.HELD);
        io.commit();
        io.host.advanceRound(null);
        io.commit();
        recover(io, null, 1);
        io.host.settleBet(bet.transferId(), 250, "B");
        io.commit();
        assertThat(io.settlements.remove()).isEqualTo(new SettlementDecision(bet, 250, false));
        io.host.onSettlementResult(bet.transferId(), SettlementOutcome.EXPIRED);
        io.commit();
        assertThat(io.settlements.remove()).isEqualTo(new SettlementDecision(bet, 250, true));
        io.host.onSettlementResult(bet.transferId(), SettlementOutcome.FINISHED);
        io.commit();
        recover(io, null, 2);
        io.host.settleBet(bet.transferId(), 250, "B");
        assertThat(io.replies.remove()).isEqualTo(new RoomHost.SettlementReply(bet.transferId(),
                RoomHost.SettlementStatus.FINISHED));
        assertThat(io.holds).isEmpty();
        assertThat(io.settlements).isEmpty();
        assertThat(io.journal).hasSize(6);
        assertThat(digest(io)).isEqualTo("ca060c5f156e6a6ae678e1a18adc8acc8f850659b51a0425e0b9ec0ce2451a07");
    }

    private static void recover(RoomHarness io, GameRules rules, int version) throws Exception {
        byte[] bytes = io.host.ledger().encode();
        assertThat(bytes[0]).isEqualTo((byte) version);
        var hash = MessageDigest.getInstance("SHA-256").digest(bytes);
        assertThat(HexFormat.of().formatHex(hash)).isEqualTo(LEGACY_SNAPSHOTS.get(version - 1));
        io.snapshot = new Snapshot(io.host.lastSeq(), io.epoch, bytes);
        io.start(rules);
        assertThat(io.host.ledger().encode()).containsExactly(bytes);
    }

    @Test
    void instantJournalAndMoneyAreStableAcrossTwoSnapshots() throws Exception {
        var io = new RoomHarness(211);
        var rules = new InstantRules() {
            int draws;
            public boolean accepts(long amount) { return true; }
            public Draw draw(int currency, long amount) {
                return new Draw(++draws == 1 ? List.of(0, 1, 127, 128, 255) : List.of(-4, 871, 2), 30, 1, false);
            }
        };
        io.start(rules);
        for (int version : List.of(3, 4)) {
            var cmd = new RoomHost.PlaySpin(io.ids.next(), 8, 1, 100);
            io.host.playSpin(cmd, "A");
            io.commit();
            var spin = io.spins.remove();
            assertThat(spin.actionId()).isEqualTo(cmd.actionId());
            assertThat(spin.amount()).isEqualTo(100);
            io.host.onSpinResult(spin.transferId(), new SpinOutcome(SpinOutcome.Status.PAID, 27));
            io.commit();
            var reply = io.replies.remove();
            recover(io, rules, version);
            io.host.playSpin(cmd, "B");
            assertThat(io.replies.remove()).isEqualTo(reply);
            assertThat(io.spins).isEmpty();
        }
        assertThat(rules.draws).isEqualTo(2);
        assertThat(io.journal).hasSize(4);
        assertThat(digest(io)).isEqualTo("3bc23813435ac57c141648dea7045b92ce4133fe0bbcfdfb5a09804f574f36a1");
    }

    @Test
    void stateJournalAndPrivateReplyAreStableAcrossHandoff() throws Exception {
        var io = new RoomHarness(775);
        var rules = new StateRules() {
            public byte[] initialState() { return new byte[1]; }
            public byte[] view(byte[] state) { return state; }
            public Transition apply(byte[] state, long user, int command, byte[] payload) {
                return new Transition(new byte[]{1}, payload);
            }
        };
        io.start(rules);
        var id = io.ids.next();
        io.host.command(id, 8, 0, 1, new byte[]{5}, "A");
        io.commit();
        assertThat(io.host.handOff()).isTrue();
        io.commit();
        io.start(rules);
        io.host.command(id, 8, 0, 1, new byte[]{5}, "B");
        var reply = (RoomHost.CommandReply) io.replies.remove();
        assertThat(reply.version()).isOne();
        assertThat(reply.payload()).containsExactly(5);
        assertThat(io.journal).hasSize(2);
        assertThat(digest(io)).isEqualTo("efd0fbea1d66ffc70511c1c7fb6ca69e477ecd46e4e89cc9558c54dde5665ba4");
    }
}
