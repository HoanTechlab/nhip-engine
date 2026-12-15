package bzn.cluster.node;

import bzn.cluster.room.RoomHost;
import java.util.concurrent.Executor;
import java.util.function.Consumer;

/**
 * Tay cầm của một {@link RoomHost} cho node: mọi thao tác đi qua hộp thư của phòng (runtime: hàng đợi tuần tự trên
 * luồng ảo; DST: chạy thẳng). {@link #active()} đọc được từ luồng khác.
 */
public final class HostHandle {

    private final long roomId;
    private final Executor mailbox;
    private RoomHost host;
    private volatile boolean active = true;

    public HostHandle(long roomId, Executor mailbox) {
        this.roomId = roomId;
        this.mailbox = mailbox;
    }

    /** Gắn host sau khi tạo (host cần RoomIo, RoomIo cần tay cầm). */
    public void bind(RoomHost h) {
        if (this.host != null) {
            throw new IllegalStateException("already bound");
        }
        this.host = h;
    }

    public long roomId() {
        return roomId;
    }

    public boolean active() {
        return active;
    }

    /** Gọi từ RoomIo khi phòng dừng. */
    public void markStopped() {
        active = false;
    }

    public void submit(Consumer<RoomHost> action) {
        mailbox.execute(() -> action.accept(host));
    }

    void claim(long seenEpoch) {
        submit(h -> h.claim(seenEpoch));
    }

    /** A moved room may have stayed idle and never attempted an append with its old epoch. */
    void observeOwner(long epoch, boolean draining) {
        submit(h -> {
            if (h.epoch() > 0 && h.epoch() < epoch) {
                h.stop(RoomHost.Phase.STOPPED);
            } else {
                h.observeDrain(epoch, draining);
            }
        });
    }

    void tryHandOff() {
        submit(RoomHost::handOff);
    }

    void stop() {
        submit(h -> h.stop(RoomHost.Phase.STOPPED));
    }
}
