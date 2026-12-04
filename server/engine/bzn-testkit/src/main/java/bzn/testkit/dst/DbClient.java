package bzn.testkit.dst;

import java.util.Map;
import java.util.TreeMap;
import java.util.function.Consumer;

/** Gọi {@link SimDb} từ một node, có hết thời gian chờ. Phản hồi đến sau khi hết giờ bị bỏ qua. */
public final class DbClient {

    private final SimNode owner;
    private final String dbNode;
    private final Map<String, Consumer<DbResult<Object>>> pending = new TreeMap<>();
    private long next;

    DbClient(SimNode owner, String dbNode) {
        this.owner = owner;
        this.dbNode = dbNode;
    }

    @SuppressWarnings("unchecked")
    public <R> void call(String label, SimDb.Work<R> work, long timeoutMs, Consumer<DbResult<R>> callback) {
        String reqId = owner.id() + "#" + (next++);
        pending.put(reqId, r -> callback.accept((DbResult<R>) r));
        owner.send(dbNode, new SimDb.Request(reqId, label, work));
        owner.after(timeoutMs, "timeout " + reqId, () -> {
            Consumer<DbResult<Object>> cb = pending.remove(reqId);
            if (cb != null) {
                cb.accept(new DbResult.Timeout<>());
            }
        });
    }

    void onResponse(SimDb.Response r) {
        Consumer<DbResult<Object>> cb = pending.remove(r.id());
        if (cb == null) {
            return;
        }
        cb.accept(r.abortReason() == null ? new DbResult.Ok<>(r.value()) : new DbResult.Aborted<>(r.abortReason()));
    }

    void reset() {
        pending.clear();
    }
}
