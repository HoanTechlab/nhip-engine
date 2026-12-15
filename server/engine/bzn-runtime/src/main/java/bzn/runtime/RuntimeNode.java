package bzn.runtime;

import bzn.cluster.node.HostHandle;
import bzn.cluster.node.NodeAgent;
import bzn.cluster.room.GameRules;
import bzn.cluster.room.InstantRules;
import bzn.cluster.room.RoomHost;
import bzn.cluster.room.RoundRules;
import bzn.core.id.Uuid7Generator;
import bzn.core.time.Clock;
import bzn.journal.JournalStore;
import bzn.journal.JournalUnavailableException;
import bzn.journal.RoomHead;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.LongFunction;

/**
 * Một node game chạy thật: {@link NodeAgent} trên hộp thư riêng, mỗi phòng một hộp thư, mọi I/O chặn trên luồng ảo.
 * Nguyên mẫu S1: chưa có NATS/gateway; lệnh vào phòng qua {@link #route}.
 */
public final class RuntimeNode implements AutoCloseable {

    /** Phòng dừng vì lý do nào (để quan sát/báo cáo). */
    @FunctionalInterface
    public interface StopListener {
        void onStopped(String node, long roomId, RoomHost.Phase reason);
    }

    private final String node;
    private final String cell;
    private final NodeAgent.Config config;
    private final JournalStore store;

    public record RoomConfig(GameRules rules, WalletPort wallet, Consumer<RoomHost> events) {
        public RoomConfig(WalletPort wallet, RoundRules round, InstantRules instant) {
            this(wallet, round, instant, ignored -> { });
        }

        public RoomConfig(WalletPort wallet, RoundRules round, InstantRules instant, Consumer<RoomHost> events) {
            this(GameRules.of(round, instant), wallet, events);
        }

        public RoundRules round() {
            return rules instanceof RoundRules round ? round : null;
        }

        public InstantRules instant() {
            return rules instanceof InstantRules instant ? instant : null;
        }
    }

    private final LongFunction<RoomConfig> roomConfig;
    private final Set<Long> acceptedRooms;
    private final Clock clock = Clock.system();
    private final BiConsumer<Object, RoomHost.Reply> replies;
    private final StopListener stops;
    private final Consumer<Throwable> errors;
    private final BooleanSupplier canRenew;
    private final ExecutorService blocking = Executors.newVirtualThreadPerTaskExecutor();
    private final ScheduledExecutorService timer =
            Executors.newSingleThreadScheduledExecutor(Thread.ofVirtual().name("bzn-timer").factory());
    private final Mailbox agentBox;
    private final Uuid7Generator ids = Uuid7Generator.system();
    private final NodeAgent agent;

    public RuntimeNode(NodeAgent.Config config, String cell, JournalStore store, WalletPort wallet,
                       BiConsumer<Object, RoomHost.Reply> replies, StopListener stops, Consumer<Throwable> errors) {
        this(config, cell, store, wallet, replies, stops, errors, () -> true);
    }

    public RuntimeNode(NodeAgent.Config config, String cell, JournalStore store, WalletPort wallet,
                       BiConsumer<Object, RoomHost.Reply> replies, StopListener stops, Consumer<Throwable> errors,
                       BooleanSupplier canRenew) {
        this(config, cell, store, room -> new RoomConfig(wallet, null, null), replies, stops, errors, canRenew);
    }

    public RuntimeNode(NodeAgent.Config config, String cell, JournalStore store, LongFunction<RoomConfig> roomConfig,
                       BiConsumer<Object, RoomHost.Reply> replies, StopListener stops, Consumer<Throwable> errors,
                       BooleanSupplier canRenew) {
        this(config, cell, store, roomConfig, replies, stops, errors, canRenew, null);
    }

    public RuntimeNode(NodeAgent.Config config, String cell, JournalStore store, LongFunction<RoomConfig> roomConfig,
                       BiConsumer<Object, RoomHost.Reply> replies, StopListener stops, Consumer<Throwable> errors,
                       BooleanSupplier canRenew, Set<Long> acceptedRooms) {
        this.node = config.node();
        this.cell = cell;
        this.config = config;
        this.store = store;
        this.roomConfig = roomConfig;
        this.acceptedRooms = acceptedRooms == null ? null : Set.copyOf(acceptedRooms);
        this.replies = replies;
        this.stops = stops;
        this.errors = errors;
        this.canRenew = canRenew;
        this.agentBox = new Mailbox(blocking, errors);
        this.agent = new NodeAgent(config, clock, new Io());
    }

    public String node() {
        return node;
    }

    public void start() {
        agentBox.execute(agent::start);
    }

    /** Phòng đang được node này phục vụ (đọc trên hộp thư của agent). */
    public CompletableFuture<Optional<HostHandle>> route(long roomId) {
        CompletableFuture<Optional<HostHandle>> f = new CompletableFuture<>();
        agentBox.execute(() -> f.complete(agent.hosted(roomId)));
        return f;
    }

    public CompletableFuture<List<Long>> hostedRooms() {
        CompletableFuture<List<Long>> f = new CompletableFuture<>();
        agentBox.execute(() -> f.complete(agent.hostedRooms()));
        return f;
    }

    /** Tắt node: dừng mọi phòng (chủ mới sẽ rào khi lease hết hạn). */
    @Override
    public void close() {
        CompletableFuture<Void> done = new CompletableFuture<>();
        agentBox.execute(() -> {
            agent.shutdown();
            done.complete(null);
        });
        done.orTimeout(5, TimeUnit.SECONDS).join();
        timer.shutdownNow();
        blocking.shutdown();
    }

    /** Gửi kết quả việc nền về agent; việc nền xong sau khi node đã tắt thì bỏ qua, không thành lỗi không ai bắt. */
    private void toAgent(Runnable task) {
        try {
            agentBox.execute(task);
        } catch (RejectedExecutionException e) {
            // node đang tắt
        }
    }

    private final class Io implements NodeAgent.NodeIo {
        @Override
        public void renew(long sentAtMillis) {
            blocking.execute(() -> {
                boolean ok = canRenew.getAsBoolean();
                try {
                    if (ok) {
                        store.renewNode(node, cell, (int) config.leaseTtlMillis());
                    }
                } catch (JournalUnavailableException e) {
                    ok = false;
                }
                boolean result = ok;
                toAgent(() -> agent.onRenewed(result, sentAtMillis));
            });
        }

        @Override
        public void scan() {
            blocking.execute(() -> {
                try {
                    List<String> live = store.liveNodes(cell);
                    var plan = store.claimPlan(node);
                    List<RoomHead> candidates = plan.candidates();
                    List<RoomHead> toClaim = acceptedRooms == null ? candidates
                            : candidates.stream().filter(head -> acceptedRooms.contains(head.roomId())).toList();
                    toAgent(() -> agent.onScanned(live, toClaim, plan.draining()));
                } catch (JournalUnavailableException e) {
                    // lần quét sau
                }
            });
        }

        @Override
        public HostHandle open(long roomId) {
            var room = new AtomicReference<RoomHost>();
            // Lỗi không ai bắt trong hộp thư của phòng (luật, bất biến, lỗi lập trình): cô lập đúng phòng đó (E1),
            // không để phòng tiếp tục với trạng thái nửa vời. Hộp thư chạy onError trên luồng của chính phòng.
            Mailbox box = new Mailbox(blocking, failure -> {
                RoomHost h = room.get();
                if (h != null) {
                    try {
                        h.fault("room.unhandled", failure);
                    } catch (RuntimeException | Error isolation) {
                        failure.addSuppressed(isolation);
                    }
                }
                errors.accept(failure);
            });
            HostHandle h = new HostHandle(roomId, box);
            RoomConfig game = roomConfig.apply(roomId);
            JdbcRoomIo io = new JdbcRoomIo(node, store, game.wallet(), blocking, box, timer, replies, h,
                    reason -> stops.onStopped(node, roomId, reason), game.events(), clock);
            RoomHost host = new RoomHost(roomId, io, ids, clock, game.rules());
            io.bind(host);
            h.bind(host);
            room.set(host);
            return h;
        }

        @Override
        public void release(long roomId, long epoch) {
            blocking.execute(() -> {
                try {
                    store.release(roomId, node, epoch);
                } catch (JournalUnavailableException e) {
                    // lần quét sau
                }
            });
        }

        @Override
        public void later(long delayMillis, Runnable action) {
            try {
                timer.schedule(() -> toAgent(action), delayMillis, TimeUnit.MILLISECONDS);
            } catch (RejectedExecutionException e) {
                // node đang tắt
            }
        }
    }
}
