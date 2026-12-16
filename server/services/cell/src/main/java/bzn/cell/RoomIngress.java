package bzn.cell;

import bzn.core.time.Clock;
import bzn.gateway.bus.Subjects;
import bzn.journal.JournalStore;
import bzn.journal.JournalStore.Access;
import bzn.journal.JournalStore.AccessKey;
import bzn.protocol.common.v1alpha1.ErrorCode;
import bzn.runtime.RuntimeNode;
import io.nats.client.Connection;
import io.nats.client.Dispatcher;
import io.nats.client.Message;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.BooleanSupplier;

/** Một bộ nhận cho cả nút. Giữ đăng ký chính xác từng phòng, không nhận phòng ngoài danh mục. */
public final class RoomIngress implements AutoCloseable {
    private static final System.Logger LOG = System.getLogger(RoomIngress.class.getName());
    private static final int BATCH = 64;
    private static final long WAIT = TimeUnit.SECONDS.toNanos(1);
    private final Clock clock;
    private final Connection nats;
    private final JournalStore journal;
    private final String node;
    private final BooleanSupplier region;
    private final Dispatcher dispatcher;
    private final LongAdder requests = new LongAdder();
    private final LongAdder queries = new LongAdder();
    private final LongAdder forwarded = new LongAdder();
    private final LongAdder rejected = new LongAdder();
    private final List<Lane> lanes = List.of(new Lane(), new Lane());

    private record Target(long id, RoundRoomRoutes routes, Semaphore slots) {}
    private record Pending(Target target, Message message, boolean forwarded, AccessKey key, long received) {}

    public RoomIngress(Connection nats, JournalStore journal, Collection<Long> rooms, RuntimeNode runtime,
                       BooleanSupplier region) {
        this(nats, journal, rooms, runtime, region, Clock.system());
    }

    RoomIngress(Connection nats, JournalStore journal, Collection<Long> rooms, RuntimeNode runtime,
                BooleanSupplier region, Clock clock) {
        this.clock = clock;
        this.nats = nats;
        this.journal = journal;
        this.node = runtime.node();
        this.region = region;
        dispatcher = nats.createDispatcher();
        try {
            int index = 0;
            for (long id : rooms) {
                var lane = lanes.get(index++ % lanes.size());
                var target = new Target(id, RoundRoomRoutes.local(nats, journal, id, runtime), new Semaphore(128));
                dispatcher.subscribe(Subjects.roomIn(id), RoundRoomRouter.QUEUE, msg -> accept(lane, target, msg, false));
                dispatcher.subscribe(RoundRoomRouter.nodeSubject(id, node), msg -> accept(lane, target, msg, true));
            }
        } catch (RuntimeException failure) {
            close();
            throw failure;
        }
    }

    public long requests() { return requests.sum(); }
    public long queries() { return queries.sum(); }
    public long forwarded() { return forwarded.sum(); }
    public long rejected() { return rejected.sum(); }

    private void accept(Lane lane, Target target, Message msg, boolean forwarded) {
        if (msg.getReplyTo() == null) return;
        if (!region.getAsBoolean()) {
            refuse(msg, ErrorCode.ERROR_CODE_UNAVAILABLE);
            return;
        }
        try {
            if (msg.getData() == null || msg.getData().length > 64 * 1024) throw new IllegalArgumentException();
            var key = new AccessKey(target.id(), RequestUser.parse(msg), RequestUser.issued(msg));
            if (!lane.offer(new Pending(target, msg, forwarded, key, clock.nanos()))) {
                refuse(msg, ErrorCode.ERROR_CODE_RATE_LIMITED);
            }
        } catch (IllegalArgumentException e) {
            refuse(msg, ErrorCode.ERROR_CODE_INVALID_ARGUMENT);
        }
    }

    // Một phòng luôn vào cùng hàng đợi. Không chờ lấp lô, không giữ khóa khi truy vấn hoặc trả lời.
    private final class Lane {
        final ExecutorService worker = Executors.newSingleThreadExecutor(Thread.ofVirtual().name("room-access").factory());
        final ArrayDeque<Pending> queue = new ArrayDeque<>();
        boolean running;

        synchronized boolean offer(Pending p) {
            if (worker.isShutdown() || queue.size() >= 512 || !p.target.slots.tryAcquire()) return false;
            queue.addLast(p);
            requests.increment();
            if (!running) {
                running = true;
                worker.execute(this::drain);
            }
            return true;
        }

        void drain() {
            var batch = new ArrayList<Pending>(BATCH);
            while (true) {
                synchronized (this) {
                    if (queue.isEmpty()) {
                        running = false;
                        return;
                    }
                    while (batch.size() < BATCH && !queue.isEmpty()) batch.add(queue.removeFirst());
                }
                long now = clock.nanos();
                batch.removeIf(p -> {
                    if (now - p.received < WAIT && !Thread.currentThread().isInterrupted()) return false;
                    p.target.slots.release();
                    refuse(p.message, ErrorCode.ERROR_CODE_UNAVAILABLE);
                    return true;
                });
                if (!batch.isEmpty()) {
                    try {
                        process(batch);
                    } finally {
                        for (var p : batch) p.target.slots.release();
                        batch.clear();
                    }
                }
            }
        }

        synchronized void stop() {
            worker.shutdown();
        }
    }

    private void process(List<Pending> batch) {
        List<Access> checks;
        try {
            queries.increment();
            checks = journal.accesses(batch.stream().map(Pending::key).toList());
            if (checks.size() != batch.size()) throw new IllegalStateException("Thiếu kết quả kiểm quyền");
        } catch (RuntimeException failure) {
            LOG.log(System.Logger.Level.WARNING, "Không tra được chủ phòng", failure);
            for (var p : batch) refuse(p.message, ErrorCode.ERROR_CODE_UNAVAILABLE);
            return;
        }
        for (int i = 0; i < batch.size(); i++) {
            var p = batch.get(i);
            try {
                dispatch(p, checks.get(i));
            } catch (RuntimeException failure) {
                LOG.log(System.Logger.Level.WARNING, "Không chuyển được yêu cầu phòng", failure);
                refuse(p.message, ErrorCode.ERROR_CODE_UNAVAILABLE);
            }
        }
    }

    private void dispatch(Pending p, Access access) {
        var msg = p.message;
        var head = access.owner().orElse(null);
        if (!region.getAsBoolean()) {
            refuse(msg, ErrorCode.ERROR_CODE_UNAVAILABLE);
        } else if (head == null) {
            refuse(msg, ErrorCode.ERROR_CODE_NOT_FOUND);
        } else if (head.roomId() != p.target.id) {
            refuse(msg, ErrorCode.ERROR_CODE_UNAVAILABLE);
        } else if (node.equals(head.ownerNode())) {
            p.target.routes.onRequest(msg, access);
        } else if (head.ownerNode() == null || p.forwarded) {
            refuse(msg, ErrorCode.ERROR_CODE_ROOM_MOVED);
        } else {
            // Nút đích tự tra lại chủ và quyền. Không chuyển lần hai nếu chủ vừa đổi.
            forwarded.increment();
            nats.publish(RoundRoomRouter.nodeSubject(p.target.id, head.ownerNode()),
                    msg.getReplyTo(), msg.getHeaders(), msg.getData());
        }
    }

    private void refuse(Message msg, ErrorCode code) {
        rejected.increment();
        try {
            nats.publish(msg.getReplyTo(), LobbyRoutes.error(code).toByteArray());
        } catch (RuntimeException failure) {
            LOG.log(System.Logger.Level.WARNING, "Không gửi được trả lời phòng", failure);
        }
    }

    @Override public void close() {
        try {
            nats.closeDispatcher(dispatcher);
        } finally {
            lanes.forEach(Lane::stop);
            for (var lane : lanes) {
                try {
                    if (!lane.worker.awaitTermination(3, TimeUnit.SECONDS)) lane.worker.shutdownNow();
                } catch (InterruptedException e) {
                    lane.worker.shutdownNow();
                    Thread.currentThread().interrupt();
                }
            }
        }
    }
}
