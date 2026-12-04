package bzn.runtime;

import bzn.cluster.node.HostHandle;
import bzn.cluster.room.RoomHost;
import bzn.cluster.room.RoomHost.Phase;
import bzn.cluster.room.RoomHost.PlaceBet;
import bzn.core.id.Uuid7Generator;
import bzn.journal.JournalStore;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

/** Một RoomHost thật (JdbcRoomIo + hộp thư trên luồng ảo) đứng tên một node, để dựng kịch bản chủ cũ/chủ mới. */
final class HostRig {

    /** Chỗ nhận trả lời của một lệnh. */
    record Slot(CompletableFuture<RoomHost.Reply> future) {
        Slot() {
            this(new CompletableFuture<>());
        }
    }

    static final ExecutorService BLOCKING = Executors.newVirtualThreadPerTaskExecutor();
    static final ScheduledExecutorService TIMER = Executors.newSingleThreadScheduledExecutor(
            Thread.ofVirtual().factory());

    final String node;
    final List<Phase> stops = new CopyOnWriteArrayList<>();
    final List<Throwable> errors;
    private final Mailbox box;
    private final RoomHost host;

    HostRig(String node, long room, JournalStore store, WalletPort wallet, List<Throwable> errors) {
        this.node = node;
        this.errors = errors;
        this.box = new Mailbox(BLOCKING, errors::add);
        HostHandle handle = new HostHandle(room, box);
        JdbcRoomIo io = new JdbcRoomIo(node, store, wallet, BLOCKING, box, TIMER, HostRig::deliver, handle, stops::add);
        this.host = new RoomHost(room, io, Uuid7Generator.system());
        io.bind(host);
        handle.bind(host);
    }

    static void deliver(Object replyTo, RoomHost.Reply reply) {
        ((Slot) replyTo).future().complete(reply);
    }

    <T> T call(Function<RoomHost, T> f) {
        CompletableFuture<T> out = new CompletableFuture<>();
        box.execute(() -> out.complete(f.apply(host)));
        return out.orTimeout(10, TimeUnit.SECONDS).join();
    }

    void claim(long seenEpoch) {
        box.execute(() -> host.claim(seenEpoch));
    }

    RoomHost.Reply place(PlaceBet cmd) {
        Slot s = new Slot();
        box.execute(() -> host.placeBet(cmd, s));
        return s.future().orTimeout(15, TimeUnit.SECONDS).join();
    }

    CompletableFuture<RoomHost.Reply> placeAsync(PlaceBet cmd) {
        Slot s = new Slot();
        box.execute(() -> host.placeBet(cmd, s));
        return s.future();
    }

    RoomHost.RoundReply advance() {
        Slot s = new Slot();
        box.execute(() -> host.advanceRound(s));
        return (RoomHost.RoundReply) s.future().orTimeout(10, TimeUnit.SECONDS).join();
    }

    Phase phase() {
        return call(RoomHost::phase);
    }

    void awaitPhase(Phase p) {
        Await.until(Duration.ofSeconds(15), () -> phase() == p, node + " reaches " + p);
    }

    static PlaceBet bet(long round, long user, long amount) {
        return new PlaceBet(UUID.randomUUID(), round, user, 1, amount);
    }
}
