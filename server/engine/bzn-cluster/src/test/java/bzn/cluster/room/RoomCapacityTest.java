package bzn.cluster.room;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class RoomCapacityTest {
    @Test
    void fullRoundSurvivesReplayWithoutDoubleHold() {
        var sim = new RoomHarness(20261215);
        var rules = new RoundRules() {
            public int version() { return 1; }
            public long bettingMillis() { return 60_000; }
            public boolean accepts(int selection, long stake) { return selection == 0 && stake > 0; }
            public int draw() { return 0; }
            public long payout(BetIntent bet, int result) { return 0; }
        };
        sim.start(rules);
        sim.timers.remove().run();
        sim.commit();
        int accepted = 0, limited = 0, first = 0;
        var sample = new RoomHost.PlaceBet(sim.ids.next(), 1, 1, 1, 100, 0);
        for (int index = 0; index <= 100_000; index++) {
            if (index % 10 == 0) sim.now++;
            var bet = index == 0 ? sample : new RoomHost.PlaceBet(
                    sim.ids.next(), 1, 1 + index % 50_000, 1, 100, 0);
            sim.host.placeBet(bet, index);
            if (sim.pending != null) {
                sim.commit();
                sim.host.onHoldResult(sim.holds.remove().transferId(), HoldOutcome.HELD);
                sim.commit();
            }
            var response = (RoomHost.BetReply) sim.replies.remove();
            if (response.status() == RoomHost.BetStatus.HELD) {
                accepted++;
            } else if (response.status() == RoomHost.BetStatus.RATE_LIMITED) {
                limited++;
                if (first == 0) first = index + 1;
            } else {
                throw new IllegalStateException(response.toString());
            }
            if (sim.pending != null || !sim.holds.isEmpty() || !sim.replies.isEmpty()
                    || sim.host.ledger().pendingMoney() != 0) {
                throw new AssertionError("Còn lệnh chờ trước vé tiếp theo");
            }
        }
        int before = sim.journal.size();
        sim.host.placeBet(sample, 100_001);
        var replay = (RoomHost.BetReply) sim.replies.remove();
        assertThat(accepted).isEqualTo(100_000);
        assertThat(limited).isOne();
        assertThat(first).isEqualTo(100_001);
        assertThat(replay.status()).isEqualTo(RoomHost.BetStatus.HELD);
        assertThat(sim.journal).hasSize(before);
        sim.start(rules);
        assertThat(sim.host.ledger().roundSize()).isEqualTo(100_000);
        var image = sim.host.ledger().encode();
        assertThat(BetLedger.decode(image).roundSize()).isEqualTo(100_000);
        sim.host.placeBet(sample, 100_002);
        assertThat(((RoomHost.BetReply) sim.replies.remove()).status()).isEqualTo(RoomHost.BetStatus.HELD);
        assertThat(sim.holds).isEmpty();
        assertThat(sim.pending).isNull();
    }

    private static RoomHarness queued() {
        var sim = new RoomHarness(17);
        sim.limit = 64;
        sim.start(null);
        for (int i = 0; i < 65; i++) sim.host.placeBet(new RoomHost.PlaceBet(sim.ids.next(), 1, 77 + i, 1, 100), i);
        assertThat(sim.holds).isEmpty();
        sim.commit();
        assertThat(sim.holds).hasSize(1);
        assertThat(sim.rest).hasSize(63);
        return sim;
    }

    @Test
    void missingAckResolvesEntireBatchOrRetriesInOrder() {
        for (boolean written : new boolean[]{true, false}) {
            var sim = queued();
            var first = sim.pending;
            if (written) sim.persist();
            else {
                sim.pending = null;
                sim.rest = java.util.List.of();
            }
            sim.host.onAppended(new AppendOutcome.Unknown());
            sim.host.onRecovered(new Recovery(new bzn.journal.RoomHead(1, "node1", 1, sim.journal.size()),
                    null, sim.journal.subList(1, sim.journal.size()), false));
            if (!written) {
                assertThat(sim.holds).hasSize(1);
                assertThat(sim.pending).isEqualTo(first);
                assertThat(sim.rest).hasSize(63);
                sim.commit();
            }
            assertThat(sim.holds).hasSize(65);
            assertThat(sim.journal).hasSize(65);
            assertThat(sim.holds.stream().map(BetIntent::userId).toList())
                    .isEqualTo(java.util.stream.LongStream.range(77,142).boxed().toList());
        }
    }

    @Test
    void deniedBatchReturnsEveryWaiterAndDoesNotCrossLock() {
        var sim = queued();
        sim.host.advanceRound(null);
        sim.pending = null;
        sim.rest = java.util.List.of();
        sim.host.onAppended(new AppendOutcome.Denied(true));
        assertThat(sim.holds).hasSize(1);
        assertThat(sim.replies).hasSize(64).allMatch(r -> ((RoomHost.BetReply) r).status()==RoomHost.BetStatus.RATE_LIMITED);
        assertThat(sim.pending.kind()).isEqualTo(BetRoomCodec.BETS_LOCKED);
        sim.commit();
        assertThat(sim.host.betsOpen()).isFalse();
    }

    @Test
    void fullRoomStillLocksCancelsAndDrains() {
        var io = new RoomHarness(1);
        io.start(null);
        var first = new RoomHost.PlaceBet(io.ids.next(), 1, 77, 1, 100);
        for (int i = 0; i <= RoomHost.MAX_WAITERS; i++) {
            io.host.placeBet(first, i);
        }
        for (int i = 1; i <= RoomHost.MAX_PENDING; i++) {
            io.host.placeBet(new RoomHost.PlaceBet(io.ids.next(), 1, 77, 1, 100), i);
        }
        assertThat(io.replies).hasSize(2).allMatch(r -> ((RoomHost.BetReply) r).status()
                == RoomHost.BetStatus.RATE_LIMITED);
        io.replies.clear();
        io.host.advanceRound(null);
        while (io.pending != null) {
            io.commit();
        }
        assertThat(io.holds).hasSize(RoomHost.MAX_PENDING);
        for (var bet : io.holds) {
            io.host.onHoldResult(bet.transferId(), HoldOutcome.UNKNOWN);
        }
        assertThat(io.cancels).hasSize(RoomHost.MAX_PENDING);
        for (var cancel : io.cancels) {
            io.host.onCancelResult(cancel.transferId(), true);
            io.commit();
        }
        assertThat(io.host.ledger().hasUnresolved()).isFalse();
        assertThat(io.replies).hasSize(RoomHost.MAX_PENDING + RoomHost.MAX_WAITERS - 1)
                .allMatch(r -> ((RoomHost.BetReply) r).status() == RoomHost.BetStatus.EXCLUDED);
        io.host.advanceRound(null);
        io.commit();
        assertThat(io.host.betsOpen()).isTrue();
    }
}
