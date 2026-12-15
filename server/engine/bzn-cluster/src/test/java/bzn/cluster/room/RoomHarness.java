package bzn.cluster.room;

import bzn.core.id.Uuid7Generator;
import bzn.core.time.Clock;
import bzn.journal.JournalEntry;
import bzn.journal.RoomHead;
import bzn.journal.Snapshot;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.OptionalLong;
import java.util.Random;

/** I/O tất định. Test quyết định thứ tự giao phản hồi và điểm đổi chủ. */
final class RoomHarness implements RoomIo {
    final List<JournalEntry> journal = new ArrayList<>();
    final ArrayDeque<RoomHost.Reply> replies = new ArrayDeque<>();
    final ArrayDeque<BetIntent> holds = new ArrayDeque<>();
    final ArrayDeque<ExcludeDecision> cancels = new ArrayDeque<>();
    final ArrayDeque<SpinIntent> spins = new ArrayDeque<>();
    final ArrayDeque<SettlementDecision> settlements = new ArrayDeque<>();
    final ArrayDeque<Runnable> timers = new ArrayDeque<>();
    long now = 1_800_000_000_000L;
    final Clock clock = () -> now;
    final Uuid7Generator ids;
    RoomHost host;
    long epoch;
    JournalRecord pending;
    int limit = 1;
    List<JournalRecord> rest = List.of();
    @Override public int appendLimit() { return limit; }
    @Override public void appendBatch(long room, long owner, long seq, List<JournalRecord> batch) {
        append(room, owner, seq, batch.getFirst());
        rest = batch.subList(1, batch.size());
    }
    Snapshot snapshot;
    ReceiptIo receipts;
    int releases;
    final List<RoomHost.Phase> announcements = new ArrayList<>();

    @Override public ReceiptIo receipts() { return receipts; }

    RoomHarness(long seed) {
        ids = new Uuid7Generator(clock, new Random(seed));
    }

    void start(GameRules rules) {
        pending = null;
        timers.clear();
        replies.clear();
        host = new RoomHost(1, this, ids, clock, rules);
        host.claim(epoch);
        host.onFenced(OptionalLong.of(++epoch));
        host.onRecovered(new Recovery(new RoomHead(1, "node" + epoch, epoch, journal.size()), snapshot,
                journal.subList(snapshot == null ? 0 : (int) snapshot.seq(), journal.size()), false));
    }

    void commit() {
        persist();
        host.onAppended(new AppendOutcome.Committed(journal.size()));
    }

    void persist() {
        journal.add(new JournalEntry(journal.size() + 1, epoch, pending.recordId(), pending.kind(), pending.payload()));
        for (var rec : rest) {
            journal.add(new JournalEntry(journal.size() + 1, epoch, rec.recordId(), rec.kind(), rec.payload()));
        }
        rest = List.of();
        pending = null;
    }

    @Override public void append(long room, long owner, long seq, JournalRecord record) {
        if (pending != null || owner != epoch || journal.size() != seq) {
            throw new AssertionError("Ghi sai thứ tự");
        }
        pending = record;
    }
    @Override public void fence(long room, long seen) { }
    @Override public void recover(long room, long after) { }
    @Override public void release(long room, long owner) { releases++; }
    @Override public void stopped(long room, RoomHost.Phase reason) { }
    @Override public void hold(Journaled<BetIntent> intent) { holds.add(intent.value()); }
    @Override public void cancel(Journaled<ExcludeDecision> decision) { cancels.add(decision.value()); }
    @Override public void settle(Journaled<SettlementDecision> decision) { settlements.add(decision.value()); }
    @Override public void spin(Journaled<SpinIntent> intent) { spins.add(intent.value()); }
    @Override public void stateChanged(RoomHost h) { announcements.add(h.phase()); }
    @Override public void saveSnapshot(long room, Snapshot value) { snapshot = value; }
    @Override public void reply(Object target, RoomHost.Reply value) { replies.add(value); }
    @Override public void later(long delay, Runnable action) { timers.add(action); }
}
