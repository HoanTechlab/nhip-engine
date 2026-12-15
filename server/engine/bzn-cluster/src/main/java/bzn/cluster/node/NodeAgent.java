package bzn.cluster.node;

import bzn.core.time.Clock;
import bzn.journal.RoomHead;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Điều phối phòng trên một node (kế hoạch 4.3). Đơn luồng, I/O qua {@link NodeIo}.
 * <ul>
 *   <li>Gia hạn {@code node_lease} đều đặn (hết hạn tính bằng đồng hồ DB).</li>
 *   <li>Sau mỗi lần gia hạn thành công: quét phòng cần nhận; phòng nào băm rendezvous chọn mình thì giành (rào →
 *       phục hồi); phòng mình là chủ trong DB mà không giữ, và không được chọn, thì trả lại.</li>
 *   <li>Phòng đang giữ mà không còn được chọn (có node mới): trao có kế hoạch ở ranh giới ván.</li>
 *   <li>Tự rào phòng ngừa: không gia hạn được trong nửa thời hạn lease thì dừng mọi phòng. An toàn thật vẫn đến từ
 *       kiểm thế hệ tại nơi commit.</li>
 * </ul>
 */
public final class NodeAgent {

    /** I/O của node. Kết quả gọi lại {@code onRenewed/onScanned} trên luồng của agent. */
    public interface NodeIo {
        void renew(long sentAtMillis);

        void scan();

        /** Tạo phòng (chưa giành) với hộp thư riêng. */
        HostHandle open(long roomId);

        /** Trả một phòng mình là chủ trong DB nhưng không giữ; không cần kết quả. */
        void release(long roomId, long epoch);

        void later(long delayMillis, Runnable action);
    }

    public record Config(String node, long leaseTtlMillis, long renewEveryMillis) {
    }

    private final Config config;
    private final Clock clock;
    private final NodeIo io;
    private final Map<Long, HostHandle> hosted = new TreeMap<>();
    private long lastRenewOkSentAt = Long.MIN_VALUE;
    private boolean running;

    public NodeAgent(Config config, Clock clock, NodeIo io) {
        this.config = config;
        this.clock = clock;
        this.io = io;
    }

    public String node() {
        return config.node();
    }

    public void start() {
        running = true;
        tick();
    }

    /** Dừng hẳn (tắt node): dừng mọi phòng, không gia hạn nữa. */
    public void shutdown() {
        running = false;
        stopAll();
    }

    /** Phòng đang phục vụ ở node này (có thể đang giành/phục hồi). */
    public Optional<HostHandle> hosted(long roomId) {
        HostHandle h = hosted.get(roomId);
        return h != null && h.active() ? Optional.of(h) : Optional.empty();
    }

    public List<Long> hostedRooms() {
        List<Long> out = new ArrayList<>();
        hosted.forEach((r, h) -> {
            if (h.active()) {
                out.add(r);
            }
        });
        return out;
    }

    private void tick() {
        if (!running) {
            return;
        }
        if (!leaseFresh()) {
            stopAll();
        }
        io.renew(clock.millis());
        io.later(config.renewEveryMillis(), this::tick);
    }

    /** Lease còn "tươi" theo đồng hồ của node: lần gia hạn thành công gần nhất gửi đi chưa quá nửa thời hạn. */
    private boolean leaseFresh() {
        return lastRenewOkSentAt != Long.MIN_VALUE
                && clock.millis() - lastRenewOkSentAt < config.leaseTtlMillis() / 2;
    }

    public void onRenewed(boolean ok, long sentAtMillis) {
        if (!running || !ok) {
            return;
        }
        lastRenewOkSentAt = Math.max(lastRenewOkSentAt, sentAtMillis);
        if (leaseFresh()) {
            io.scan();
        }
    }

    public void onScanned(List<String> liveNodes, List<RoomHead> toClaim) {
        onScanned(liveNodes, toClaim, Set.of());
    }

    public void onScanned(List<String> liveNodes, List<RoomHead> toClaim, Set<Long> draining) {
        if (!running || !leaseFresh()) {
            return;
        }
        hosted.values().removeIf(h -> !h.active());
        TreeSet<String> members = new TreeSet<>(liveNodes);
        members.add(config.node());
        for (RoomHead head : toClaim) {
            long room = head.roomId();
            HostHandle local = hosted.get(room);
            if (local != null) {
                local.observeOwner(head.ownerEpoch(), draining.contains(room));
                continue;
            }
            String winner = Rendezvous.winner(room, members);
            if (winner.equals(config.node())) {
                HostHandle h = io.open(room);
                hosted.put(room, h);
                h.claim(head.ownerEpoch());
            } else if (config.node().equals(head.ownerNode())) {
                io.release(room, head.ownerEpoch());
            }
        }
        hosted.forEach((room, h) -> {
            if (!Rendezvous.winner(room, members).equals(config.node())) {
                h.tryHandOff();
            }
        });
    }

    private void stopAll() {
        hosted.values().forEach(HostHandle::stop);
        hosted.clear();
    }
}
