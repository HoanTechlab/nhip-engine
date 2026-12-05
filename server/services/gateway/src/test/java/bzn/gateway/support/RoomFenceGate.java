package bzn.gateway.support;

import bzn.journal.JournalEntry;
import bzn.journal.JournalStore;
import bzn.journal.RoomHead;
import bzn.journal.RoomLoad;
import bzn.journal.Snapshot;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/** Giữ đúng một lần nhận phòng ở trước thao tác rào thật; mọi I/O khác vẫn tới PostgreSQL. */
public final class RoomFenceGate implements JournalStore {

    private final JournalStore delegate;
    private final String nextOwner;
    private final CompletableFuture<Void> entered = new CompletableFuture<>();
    private final CompletableFuture<Void> permit = new CompletableFuture<>();

    public RoomFenceGate(JournalStore delegate, String nextOwner) {
        this.delegate = delegate;
        this.nextOwner = nextOwner;
    }

    public void awaitFence() throws Exception {
        entered.get(12, TimeUnit.SECONDS);
    }

    public void allowFence() {
        permit.complete(null);
    }

    @Override
    public OptionalLong fence(long roomId, String node, long seenEpoch) {
        if (nextOwner.equals(node) && entered.complete(null)) {
            permit.orTimeout(20, TimeUnit.SECONDS).join();
        }
        return delegate.fence(roomId, node, seenEpoch);
    }

    @Override
    public void createRoom(long roomId) {
        delegate.createRoom(roomId);
    }

    @Override
    public Optional<RoomHead> head(long roomId) {
        return delegate.head(roomId);
    }

    @Override
    public OptionalLong append(long roomId, long epoch, long expectedSeq, UUID recordId, short kind, byte[] payload) {
        return delegate.append(roomId, epoch, expectedSeq, recordId, kind, payload);
    }

    @Override
    public Optional<RoomLoad> load(long roomId, long afterSeq) {
        return delegate.load(roomId, afterSeq);
    }

    @Override
    public boolean release(long roomId, String node, long epoch) {
        return delegate.release(roomId, node, epoch);
    }

    @Override
    public List<JournalEntry> readAfter(long roomId, long afterSeq) {
        return delegate.readAfter(roomId, afterSeq);
    }

    @Override
    public void saveSnapshot(long roomId, Snapshot snapshot) {
        delegate.saveSnapshot(roomId, snapshot);
    }

    @Override
    public Optional<Snapshot> latestSnapshot(long roomId, long maxSeq) {
        return delegate.latestSnapshot(roomId, maxSeq);
    }

    @Override
    public void renewNode(String node, String cell, int ttlMillis) {
        delegate.renewNode(node, cell, ttlMillis);
    }

    @Override
    public List<String> liveNodes(String cell) {
        return delegate.liveNodes(cell);
    }

    @Override
    public List<RoomHead> roomsToClaim(String node) {
        return delegate.roomsToClaim(node);
    }
}
