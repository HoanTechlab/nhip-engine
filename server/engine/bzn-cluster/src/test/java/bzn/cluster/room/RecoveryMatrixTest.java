package bzn.cluster.room;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import bzn.core.id.Uuid7;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** E2. Cùng RoomHost với runtime, đổi chủ sau bất kỳ lần ghi nào trước phản hồi. */
class RecoveryMatrixTest {
    private static final int SEEDS = Integer.getInteger("bzn.dst.seeds", 500);

    @Test
    void expiryCompensationInstantAndStateReplay() {
        for (int seed = 1; seed <= SEEDS; seed++) {
            try {
                var random = new Random(seed);
                settlement(seed, random, false);
                spin(seed, random);
                state(seed, random);
            } catch (RuntimeException | AssertionError error) {
                throw new AssertionError("E2 seed=" + seed, error);
            }
        }
    }

    @Test
    void replayDetectsUsingAnotherTransferAfterLostCompensation() {
        for (int replay = 0; replay < 2; replay++) {
            assertThatThrownBy(() -> settlement(42, new Random(42), true))
                    .isInstanceOf(AssertionError.class).hasMessageContaining("Bù hai lần");
        }
    }

    private static void commitOrLose(RoomHarness io, GameRules rules, Random random) {
        if (random.nextBoolean()) {
            io.commit();
        } else {
            io.persist();
            io.start(rules);
        }
    }

    private static void settlement(int seed, Random random, boolean broken) {
        var io = new RoomHarness(seed);
        io.start(null);
        var bet = new RoomHost.PlaceBet(io.ids.next(), 1, 42, 1, 100);
        io.host.placeBet(bet, "A");
        commitOrLose(io, null, random);
        var transfer = io.holds.remove().transferId();
        io.host.onHoldResult(transfer, HoldOutcome.HELD);
        commitOrLose(io, null, random);
        io.host.advanceRound(null);
        commitOrLose(io, null, random);
        io.host.settleBet(transfer, 250, "A");
        commitOrLose(io, null, random);
        var post = io.settlements.remove();
        assertThat(post.expired()).isFalse();
        boolean expires = broken || random.nextBoolean();
        if (expires) {
            io.host.onSettlementResult(transfer, SettlementOutcome.EXPIRED);
            commitOrLose(io, null, random);
            post = io.settlements.remove();
            assertThat(post.expired()).isTrue();
        }
        var book = new HashSet<UUID>();
        book.add(expires ? Uuid7.derive(transfer, "expiry-comp") : transfer);
        // Ví đã ghi, mất phản hồi. Hoặc thử lại tại chỗ hoặc chuyển sang chủ mới.
        if (random.nextBoolean()) {
            io.host.onSettlementResult(transfer, SettlementOutcome.UNKNOWN);
            io.timers.remove().run();
        } else {
            io.start(null);
        }
        var retry = io.settlements.remove();
        assertThat(retry).isEqualTo(post);
        var id = broken ? io.ids.next() : retry.bet().transferId();
        book.add(retry.expired() ? Uuid7.derive(id, "expiry-comp") : id);
        assertThat(book).as("Bù hai lần").hasSize(1);
        io.host.onSettlementResult(transfer, SettlementOutcome.FINISHED);
        commitOrLose(io, null, random);
        io.start(null);
        io.host.settleBet(transfer, 250, "B");
        assertThat(io.replies.remove()).isEqualTo(new RoomHost.SettlementReply(transfer,
                RoomHost.SettlementStatus.FINISHED));
        assertThat(io.settlements).isEmpty();
        assertThat(io.host.ledger().hasUnresolved()).isFalse();
    }

    private static void spin(int seed, Random random) {
        var io = new RoomHarness(seed);
        var rules = new InstantRules() {
            int draws;
            public boolean accepts(long amount) { return true; }
            public Draw draw(int currency, long amount) {
                return new Draw(List.of(seed, ++draws), 123, 0, false);
            }
        };
        io.start(rules);
        var cmd = new RoomHost.PlaySpin(io.ids.next(), 42, 1, 100);
        io.host.playSpin(cmd, "A");
        commitOrLose(io, rules, random);
        var first = io.spins.remove();
        io.start(rules);
        assertThat(io.spins.remove()).isEqualTo(first);
        io.host.onSpinResult(first.transferId(), SpinOutcome.of(SpinOutcome.Status.PAID));
        commitOrLose(io, rules, random);
        io.start(rules);
        io.host.playSpin(cmd, "B");
        assertThat(io.replies.remove()).isEqualTo(new RoomHost.SpinReply(RoomHost.SpinStatus.COMMITTED, first, 0));
        assertThat(rules.draws).isOne();
        assertThat(io.spins).isEmpty();
    }

    private static void state(int seed, Random random) {
        var io = new RoomHarness(seed);
        var rules = new StateRules() {
            int calls;
            public byte[] initialState() { return new byte[1]; }
            public byte[] view(byte[] value) { return value; }
            public Transition apply(byte[] value, long user, int command, byte[] data) {
                calls++;
                value[0]++;
                return new Transition(value, data);
            }
        };
        io.start(rules);
        var action = io.ids.next();
        byte[] body = {(byte) seed};
        io.host.command(action, 42, 0, 1, body, "A");
        commitOrLose(io, rules, random);
        io.start(rules);
        io.host.command(action, 42, 0, 1, body, "B");
        var reply = (RoomHost.CommandReply) io.replies.remove();
        assertThat(reply.status()).isEqualTo(RoomHost.CommandStatus.COMMITTED);
        assertThat(reply.payload()).containsExactly(body);
        io.host.command(action, 43, 0, 1, body, "B");
        assertThat(((RoomHost.CommandReply) io.replies.remove()).status()).isEqualTo(RoomHost.CommandStatus.MISMATCH);
        assertThat(io.host.publicState()).containsExactly(1);
        assertThat(rules.calls).isOne();
        assertThat(io.journal).hasSize(1);
    }
}
