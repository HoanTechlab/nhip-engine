package bzn.cluster.room;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import bzn.journal.ReceiptStore.Key;
import bzn.journal.StoredReceipt;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;

class ReceiptArchiveTest {
    private static class Store implements ReceiptIo {
        final Map<Key, StoredReceipt> rows = new HashMap<>();
        boolean loseAck;
        boolean unavailable;
        boolean delay;
        Runnable delayed;

        @Override
        public void archive(long room, long epoch, long seq, List<StoredReceipt> values, Consumer<Boolean> done) {
            for (var row : values) {
                var previous = rows.putIfAbsent(new Key(row.actionId(), false), row);
                if (previous != null) {
                    assertThat(row).isEqualTo(previous);
                }
                if (row.transferId() != null) {
                    rows.put(new Key(row.transferId(), true), row);
                }
            }
            done.accept(!loseAck);
        }

        @Override
        public void find(long room, List<Key> keys, Consumer<Map<Key, StoredReceipt>> done) {
            if (unavailable) {
                done.accept(null);
            } else if (delay) {
                var copy = Map.copyOf(rows);
                delayed = () -> done.accept(copy);
            } else {
                done.accept(rows);
            }
        }
    }

    static UUID round(RoomHarness io, RoomHost.PlaceBet command, boolean settle) {
        io.host.placeBet(command, "player");
        io.commit();
        UUID transfer = io.holds.remove().transferId();
        io.host.onHoldResult(transfer, HoldOutcome.HELD);
        io.commit();
        io.host.advanceRound(null);
        io.commit();
        if (settle) {
            io.host.settleBet(transfer, 25, "table");
            io.commit();
            assertThat(io.settlements.remove().bet().transferId()).isEqualTo(transfer);
            io.host.onSettlementResult(transfer, SettlementOutcome.FINISHED);
            io.commit();
        }
        io.host.advanceRound(null);
        io.commit();
        io.replies.clear();
        return transfer;
    }

    @Test
    void oldBetSurvivesBoundedSnapshotAlongsideOpenHold() {
        var io = new RoomHarness(5);
        io.receipts = new Store();
        io.start(null);
        var first = new RoomHost.PlaceBet(io.ids.next(), 1, 21, 1, 10);
        var transfer = round(io, first, true);
        var live = round(io, new RoomHost.PlaceBet(io.ids.next(), 2, 21, 1, 10), false);
        for (int i = 3; i <= 200; i++) {
            round(io, new RoomHost.PlaceBet(io.ids.next(), i, 21, 1, 10), true);
        }
        assertThat(io.host.ledger().bets().size()).isLessThanOrEqualTo(65);
        io.start(null);
        assertThat(io.host.ledger().byTransfer(live)).isPresent();
        io.host.placeBet(first, "player");
        assertThat(io.replies.remove()).isEqualTo(new RoomHost.BetReply(first.actionId(), RoomHost.BetStatus.HELD, transfer, 1));
        assertThat(io.holds).isEmpty();
    }

    @Test
    void receiptSizeDoesNotTrackRoundCountAndOriginalSettlementIsReplayed() {
        var io = new RoomHarness(17);
        var store = new Store();
        io.receipts = store;
        io.start(null);
        var first = new RoomHost.PlaceBet(io.ids.next(), 1, 21, 1, 10);
        var transfer = round(io, first, true);
        var live = round(io, new RoomHost.PlaceBet(io.ids.next(), 2, 21, 1, 10), false);
        int largest = 0;
        for (int i = 3; i <= 10_000; i++) {
            round(io, new RoomHost.PlaceBet(io.ids.next(), i, 21, 1, 10), true);
            largest = Math.max(largest, io.host.ledger().finishedCount());
            if (i == 1_000 || i == 10_000) {
                int entries = io.journal.size();
                int length = io.snapshot.state().length;
                assertThat(length).isLessThan(12_000);
                io.start(null);
                assertThat(io.host.ledger().byTransfer(live)).isPresent();
                assertThat(io.host.ledger().byTransfer(transfer)).isEmpty();
                io.host.placeBet(first, "A");
                assertThat(io.replies.remove()).isEqualTo(new RoomHost.BetReply(first.actionId(),
                        RoomHost.BetStatus.HELD, transfer, 1));
                io.host.settleBet(transfer, 25, "table");
                assertThat(io.replies.remove()).isEqualTo(new RoomHost.SettlementReply(transfer,
                        RoomHost.SettlementStatus.FINISHED));
                io.host.settleBet(transfer, 26, "table");
                assertThat(io.replies.remove()).isEqualTo(new RoomHost.SettlementReply(transfer,
                        RoomHost.SettlementStatus.MISMATCH));
                io.host.placeBet(new RoomHost.PlaceBet(first.actionId(), i + 1, 21, 1, 11), "B");
                io.host.placeBet(new RoomHost.PlaceBet(first.actionId(), 1, 22, 1, 10), "C");
                for (int j = 0; j < 2; j++) {
                    var mismatch = (RoomHost.BetReply) io.replies.remove();
                    assertThat(mismatch.status()).isEqualTo(RoomHost.BetStatus.MISMATCH);
                    assertThat(mismatch.transferId()).isNull();
                }
                assertThat(io.holds).isEmpty();
                assertThat(io.settlements).isEmpty();
                assertThat(io.pending).isNull();
                assertThat(io.journal).hasSize(entries);
                assertThat(store.rows.size() / 2 + io.host.ledger().bets().size()).isEqualTo(i);
                System.out.printf("E3 rounds=%d live=1 peakFinished=%d inRam=%d snapshotBytes=%d receipts=%d%n",
                        i, largest, io.host.ledger().bets().size(), length, store.rows.size() / 2);
            }
        }
        assertThat(largest).isLessThan(ReceiptArchive.BATCH);
        io.host.settleBet(live, 7, "table");
        io.commit();
        assertThat(io.settlements.remove().payout()).isEqualTo(7);
    }

    @Test
    void writeWithLostReplyRetainsHotReceiptAndReadFailureNeverCreatesANewBet() {
        var io = new RoomHarness(19);
        var store = new Store();
        store.loseAck = true;
        io.receipts = store;
        io.start(null);
        var first = new RoomHost.PlaceBet(io.ids.next(), 1, 21, 1, 10);
        var id = round(io, first, true);
        for (int i = 2; i <= ReceiptArchive.BATCH; i++) {
            round(io, new RoomHost.PlaceBet(io.ids.next(), i, 21, 1, 10), true);
        }
        assertThat(io.host.ledger().byTransfer(id)).isPresent();
        assertThat(io.timers).hasSize(1);
        store.loseAck = false;
        io.timers.remove().run();
        assertThat(io.host.ledger().byTransfer(id)).isEmpty();
        store.unavailable = true;
        io.host.placeBet(new RoomHost.PlaceBet(first.actionId(), 65, 21, 1, 10), "A");
        assertThat(((RoomHost.BetReply) io.replies.remove()).status()).isEqualTo(RoomHost.BetStatus.UNAVAILABLE);
        assertThat(io.pending).isNull();
        store.unavailable = false;
        io.host.placeBet(first, "A");
        assertThat(((RoomHost.BetReply) io.replies.remove()).transferId()).isEqualTo(id);
    }

    @Test
    void staleMissCannotPassAConcurrentCompactionAndStopCancelsAllRequests() {
        var io = new RoomHarness(98);
        var store = new Store();
        io.receipts = store;
        var archive = new ReceiptArchive(1, io);
        var key = new Key(io.ids.next(), false);
        var row = new StoredReceipt(key.id(), 21, io.ids.next(), BetRoomCodec.BET_INTENT, 1,
                new byte[32], new byte[]{1});
        var replies = new java.util.ArrayList<StoredReceipt>();
        store.delay = true;
        archive.lookup(key, replies::add, () -> replies.add(null));
        archive.store(1, 5, List.of(row), () -> { });
        assertThat(replies).isEmpty();
        store.delay = false;
        store.delayed.run();
        assertThat(replies).containsExactly(row);
        store.delay = true;
        for (int i = 0; i <= RoomHost.MAX_PENDING; i++) {
            archive.lookup(key, replies::add, () -> replies.add(null));
        }
        assertThat(replies).hasSize(2);
        archive.stop();
        store.delayed.run();
        assertThat(replies).hasSize(RoomHost.MAX_PENDING + 2);
        assertThat(replies.subList(1, replies.size())).containsOnlyNulls();
    }

    @Test
    void lockCannotOvertakeAnEarlierBetAwaitingItsReceipt() {
        var io = new RoomHarness(65);
        var store = new Store();
        io.receipts = store;
        io.start(null);
        for (int i = 1; i <= ReceiptArchive.BATCH; i++) {
            round(io, new RoomHost.PlaceBet(io.ids.next(), i, 21, 1, 10), true);
        }
        store.delay = true;
        var first = new RoomHost.PlaceBet(io.ids.next(), 65, 21, 1, 10);
        io.host.placeBet(first, "early");
        io.host.advanceRound(null);
        io.host.placeBet(new RoomHost.PlaceBet(io.ids.next(), 65, 22, 1, 10), "late");
        assertThat(io.pending).isNull();
        store.delay = false;
        store.delayed.run();
        assertThat(BetRoomCodec.readIntent(io.pending.payload()).actionId()).isEqualTo(first.actionId());
        io.commit();
        assertThat(io.pending.kind()).isEqualTo(BetRoomCodec.BETS_LOCKED);
        io.commit();
        assertThat(io.holds).hasSize(1);
        assertThat(((RoomHost.BetReply) io.replies.remove()).status()).isEqualTo(RoomHost.BetStatus.CLOSED);
    }

    @Test
    void compactedStateRequiresReceiptsAndMissingJournalTailCannotBecomeReady() {
        var io = new RoomHarness(622);
        var archive = new ReceiptArchive(1, io);
        assertThatThrownBy(() -> archive.restore(new byte[]{5, 1}))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("kho biên nhận");
        var host = new RoomHost(1, io, io.ids);
        host.claim(0);
        host.onFenced(java.util.OptionalLong.of(1));
        var truncated = new Recovery(new bzn.journal.RoomHead(1, "A", 1, 10), null, List.of(), false);
        assertThatThrownBy(() -> host.onRecovered(truncated))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("Nhật ký");
        assertThat(host.phase()).isEqualTo(RoomHost.Phase.RECOVERING);
    }

    @Test
    void latePeriodicSnapshotDoesNotReleaseOwnerDuringHandoff() {
        var io = new RoomHarness(863);
        io.start(null);
        io.host.advanceRound(null);
        io.commit();
        long previous = io.host.lastSeq();
        assertThat(io.host.handOff()).isTrue();
        io.host.onSnapshotSaved(previous, true);
        assertThat(io.releases).isZero();
        io.commit();
        io.host.onSnapshotSaved(previous, true);
        assertThat(io.releases).isZero();
        io.host.onSnapshotSaved(io.snapshot.seq(), true);
        assertThat(io.releases).isOne();
    }

    @Test
    void cachedSpinAfterRestartDoesNotDrawOrPayTwice() {
        var io = new RoomHarness(37);
        var store = new Store();
        io.receipts = store;
        var rules = new InstantRules() {
            int draws;
            public boolean accepts(long amount) { return true; }
            public Draw draw(int currency, long amount) {
                return new Draw(List.of(++draws, -100, 810), 13, 0, false);
            }
        };
        io.start(rules);
        var first = new RoomHost.PlaySpin(io.ids.next(), 21, 1, 10);
        RoomHost.SpinReply original = null;
        for (int i = 0; i < 128; i++) {
            io.host.playSpin(i == 0 ? first : new RoomHost.PlaySpin(io.ids.next(), 21, 1, 10), "A");
            io.commit();
            var intent = io.spins.remove();
            io.host.onSpinResult(intent.transferId(), new SpinOutcome(SpinOutcome.Status.PAID, 42));
            io.commit();
            var reply = (RoomHost.SpinReply) io.replies.remove();
            if (i == 0) {
                original = reply;
            }
        }
        io.start(rules);
        assertThat(io.host.ledger().spinByAction(first.actionId())).isNull();
        io.host.playSpin(first, "B");
        assertThat(io.replies.remove()).isEqualTo(original);
        io.host.playSpin(new RoomHost.PlaySpin(first.actionId(), 22, 1, 10), "C");
        assertThat(((RoomHost.SpinReply) io.replies.remove()).status()).isEqualTo(RoomHost.SpinStatus.MISMATCH);
        assertThat(rules.draws).isEqualTo(128);
        assertThat(io.spins).isEmpty();
        assertThat(io.pending).isNull();
    }

    @Test
    void stateReceiptsOutliveWindowAndSurviveCrashBeforeNewSnapshot() {
        var io = new RoomHarness(51);
        io.receipts = new Store();
        var rules = new StateRules() {
            int calls;
            public byte[] initialState() { return new byte[1]; }
            public byte[] view(byte[] bytes) { return bytes; }
            public Transition apply(byte[] bytes, long user, int command, byte[] data) {
                calls++;
                bytes[0]++;
                return new Transition(bytes, data);
            }
        };
        var action = io.ids.next();
        io.start(rules);
        for (int i = 0; i < 100; i++) {
            io.host.command(i == 0 ? action : io.ids.next(), 21, i, 1, new byte[]{7}, "player");
            io.commit();
            io.replies.remove();
        }
        io.snapshot = null;
        io.start(rules);
        io.host.command(action, 21, 0, 1, new byte[]{7}, "player");
        var original = (RoomHost.CommandReply) io.replies.remove();
        assertThat(original.version()).isEqualTo(1);
        assertThat(original.payload()).containsExactly(7);
        io.host.command(action, 21, 100, 1, new byte[]{8}, "player");
        assertThat(((RoomHost.CommandReply) io.replies.remove()).status()).isEqualTo(RoomHost.CommandStatus.MISMATCH);
        assertThat(rules.calls).isEqualTo(100);
        assertThat(io.pending).isNull();
    }
}
