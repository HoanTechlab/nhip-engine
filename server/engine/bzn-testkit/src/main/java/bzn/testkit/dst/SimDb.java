package bzn.testkit.dst;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;

/**
 * Mô hình CSDL trong bộ nhớ: mỗi yêu cầu là một transaction nguyên tử, chạy tại thời điểm nó tới DB
 * (sau độ trễ mạng và độ trễ xử lý). Phản hồi có thể mất, nên bên gọi có thể không biết transaction đã commit chưa.
 * Giá trị lưu phải là record bất biến.
 */
public final class SimDb extends SimNode {

    @FunctionalInterface
    public interface Work<R> {
        R apply(Tx tx);
    }

    public record Request(String id, String label, Work<?> work) {
        @Override
        public String toString() {
            return "Request[" + id + " " + label + "]";
        }
    }

    public record Response(String id, Object value, String abortReason) {
    }

    /** Transaction: đọc thấy dữ liệu đã commit và chính các ghi của nó; ném {@link TxAbort} để huỷ. */
    public final class Tx {
        private final Map<String, Object> writes = new HashMap<>();
        private final Map<String, Boolean> deletes = new HashMap<>();

        public long now() {
            return sim.now();
        }

        public <T> Optional<T> get(String key, Class<T> type) {
            if (deletes.containsKey(key)) {
                return Optional.empty();
            }
            Object v = writes.containsKey(key) ? writes.get(key) : store.get(key);
            return Optional.ofNullable(v).map(type::cast);
        }

        public void put(String key, Object value) {
            deletes.remove(key);
            writes.put(key, value);
        }

        /** Thêm nếu chưa có (mô phỏng khoá duy nhất). */
        public boolean insertIfAbsent(String key, Object value) {
            if (get(key, Object.class).isPresent()) {
                return false;
            }
            put(key, value);
            return true;
        }

        public void delete(String key) {
            writes.remove(key);
            deletes.put(key, Boolean.TRUE);
        }
    }

    private final TreeMap<String, Object> store = new TreeMap<>();
    private long minProcessMs;
    private long maxProcessMs;
    private long commits;

    public SimDb(Simulation sim, SimNetwork net, String id) {
        super(sim, net, id);
    }

    /** Độ trễ xử lý mỗi transaction (mô phỏng DB chậm). */
    public void setProcessingDelay(long minMs, long maxMs) {
        this.minProcessMs = minMs;
        this.maxProcessMs = maxMs;
    }

    /** Đọc trực tiếp (chỉ cho bộ kiểm bất biến, không phải cho node). */
    public <T> Optional<T> peek(String key, Class<T> type) {
        return Optional.ofNullable(store.get(key)).map(type::cast);
    }

    /** Chạy ngay một transaction, không qua mạng (chỉ để dựng dữ liệu ban đầu của kịch bản). */
    public <R> R execNow(Work<R> work) {
        Tx tx = new Tx();
        R value = work.apply(tx);
        store.putAll(tx.writes);
        tx.deletes.keySet().forEach(store::remove);
        return value;
    }

    public long commits() {
        return commits;
    }

    @Override
    protected void onMessage(Message m) {
        if (!(m.payload() instanceof Request r)) {
            return;
        }
        after(sim.between(minProcessMs, maxProcessMs), "exec " + r.id(), () -> {
            Tx tx = new Tx();
            Object value;
            try {
                value = r.work().apply(tx);
            } catch (TxAbort abort) {
                send(m.from(), new Response(r.id(), null, abort.getMessage()));
                return;
            }
            store.putAll(tx.writes);
            tx.deletes.keySet().forEach(store::remove);
            commits++;
            send(m.from(), new Response(r.id(), value, null));
        });
    }
}
