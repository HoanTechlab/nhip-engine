package bzn.testkit.wallet;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Ví giả cho S1 (kế hoạch 5.2): mỗi {@code transferId} có một trạng thái, trạng thái kết thúc không đổi lại.
 * <ul>
 *   <li>{@code hold}: chưa có → HELD nếu đủ tiền, không thì REJECTED; gửi lại cùng mã trả cùng kết quả; sau
 *       VOIDED hoặc bia mộ → REJECTED.</li>
 *   <li>{@code cancel}: khoản giữ → VOIDED (trả tiền); mã chưa từng tới → bia mộ CANCELLED để hold đến muộn bị
 *       từ chối; đã kết thúc → không làm gì.</li>
 * </ul>
 * Không an toàn đa luồng; bản runtime bọc bằng khoá.
 */
public final class FakeWalletBook {

    public enum State { HELD, REJECTED, VOIDED, CANCELLED }

    public enum HoldResult { HELD, REJECTED }

    public record Transfer(long userId, long amount, State state) {
    }

    /** Theo dõi mọi lần đổi trạng thái (bộ kiểm DST). {@code from} null nghĩa là mã mới. */
    @FunctionalInterface
    public interface Listener {
        void onTransition(UUID transferId, State from, Transfer to);
    }

    private final long initialBalance;
    private final boolean tombstones;
    private final Map<UUID, Transfer> transfers = new LinkedHashMap<>();
    private final Map<Long, Long> balances = new LinkedHashMap<>();
    private Listener listener = (t, f, to) -> { };
    private long holdEffects;
    private long lateHoldsBlocked;

    /** @param tombstones false chỉ dùng để cài lỗi cố ý trong DST (cancel tới trước không để lại bia mộ) */
    public FakeWalletBook(long initialBalance, boolean tombstones) {
        this.initialBalance = initialBalance;
        this.tombstones = tombstones;
    }

    public FakeWalletBook(long initialBalance) {
        this(initialBalance, true);
    }

    public void setListener(Listener l) {
        this.listener = l;
    }

    public HoldResult hold(UUID transferId, long userId, long amount) {
        Transfer t = transfers.get(transferId);
        if (t == null) {
            long bal = balance(userId);
            boolean ok = bal >= amount;
            if (ok) {
                balances.put(userId, bal - amount);
                holdEffects++;
            }
            set(transferId, null, new Transfer(userId, amount, ok ? State.HELD : State.REJECTED));
            return ok ? HoldResult.HELD : HoldResult.REJECTED;
        }
        if (t.state() == State.CANCELLED) {
            lateHoldsBlocked++;
            return HoldResult.REJECTED;
        }
        if (t.userId() != userId || t.amount() != amount) {
            throw new IllegalStateException("hold " + transferId + " with different content: " + t + " vs user "
                    + userId + " amount " + amount);
        }
        return t.state() == State.HELD ? HoldResult.HELD : HoldResult.REJECTED;
    }

    public void cancel(UUID transferId) {
        Transfer t = transfers.get(transferId);
        if (t == null) {
            if (tombstones) {
                set(transferId, null, new Transfer(-1, 0, State.CANCELLED));
            }
            return;
        }
        if (t.state() == State.HELD) {
            balances.put(t.userId(), balance(t.userId()) + t.amount());
            set(transferId, State.HELD, new Transfer(t.userId(), t.amount(), State.VOIDED));
        }
    }

    private void set(UUID id, State from, Transfer to) {
        transfers.put(id, to);
        listener.onTransition(id, from, to);
    }

    public Optional<Transfer> transfer(UUID transferId) {
        return Optional.ofNullable(transfers.get(transferId));
    }

    /** Ví đang giữ tiền cho mã này. */
    public boolean holds(UUID transferId) {
        Transfer t = transfers.get(transferId);
        return t != null && t.state() == State.HELD;
    }

    public long balance(long userId) {
        return balances.getOrDefault(userId, initialBalance);
    }

    public Map<UUID, Transfer> transfers() {
        return java.util.Collections.unmodifiableMap(transfers);
    }

    /** Số lần trừ tiền thật (mỗi mã tối đa một lần). */
    public long holdEffects() {
        return holdEffects;
    }

    /** Số lệnh hold đến sau bia mộ bị chặn. */
    public long lateHoldsBlocked() {
        return lateHoldsBlocked;
    }
}
