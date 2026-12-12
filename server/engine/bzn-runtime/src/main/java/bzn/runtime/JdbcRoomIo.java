package bzn.runtime;

import bzn.cluster.node.HostHandle;
import bzn.cluster.room.AppendOutcome;
import bzn.cluster.room.BetIntent;
import bzn.cluster.room.ExcludeDecision;
import bzn.cluster.room.HoldOutcome;
import bzn.cluster.room.JournalRecord;
import bzn.cluster.room.Journaled;
import bzn.cluster.room.Recovery;
import bzn.cluster.room.RoomHost;
import bzn.cluster.room.RoomIo;
import bzn.cluster.room.SettlementDecision;
import bzn.cluster.room.SettlementOutcome;
import bzn.cluster.room.SpinIntent;
import bzn.cluster.room.SpinOutcome;
import bzn.journal.JournalAdmissionException;
import bzn.journal.JournalStore;
import bzn.journal.JournalUnavailableException;
import bzn.journal.Snapshot;
import java.util.OptionalLong;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/**
 * {@link RoomIo} thật: lời gọi chặn tới PostgreSQL và ví chạy trên luồng ảo; kết quả đưa lại hộp thư của phòng.
 * Lỗi CSDL/ví ({@link JournalUnavailableException}, ngoại lệ của cổng ví) được hiểu là KHÔNG RÕ kết quả.
 */
public final class JdbcRoomIo implements RoomIo {

    private final String node;
    private final JournalStore store;
    private final WalletPort wallet;
    private final Executor blocking;
    private final Mailbox mailbox;
    private final ScheduledExecutorService timer;
    private final BiConsumer<Object, RoomHost.Reply> replies;
    private final HostHandle handle;
    private final Consumer<RoomHost.Phase> onStopped;
    private final Consumer<RoomHost> onRoundChanged;
    private RoomHost host;

    public JdbcRoomIo(String node, JournalStore store, WalletPort wallet, Executor blocking, Mailbox mailbox,
                      ScheduledExecutorService timer, BiConsumer<Object, RoomHost.Reply> replies, HostHandle handle,
                      Consumer<RoomHost.Phase> onStopped) {
        this(node, store, wallet, blocking, mailbox, timer, replies, handle, onStopped, ignored -> { });
    }

    public JdbcRoomIo(String node, JournalStore store, WalletPort wallet, Executor blocking, Mailbox mailbox,
                      ScheduledExecutorService timer, BiConsumer<Object, RoomHost.Reply> replies, HostHandle handle,
                      Consumer<RoomHost.Phase> onStopped, Consumer<RoomHost> onRoundChanged) {
        this.node = node;
        this.store = store;
        this.wallet = wallet;
        this.blocking = blocking;
        this.mailbox = mailbox;
        this.timer = timer;
        this.replies = replies;
        this.handle = handle;
        this.onStopped = onStopped;
        this.onRoundChanged = onRoundChanged;
    }

    public void bind(RoomHost h) {
        this.host = h;
    }

    private void post(Consumer<RoomHost> action) {
        mailbox.execute(() -> action.accept(host));
    }

    @Override
    public void fence(long roomId, long seenEpoch) {
        blocking.execute(() -> {
            OptionalLong r;
            try {
                r = store.fence(roomId, node, seenEpoch);
            } catch (JournalUnavailableException e) {
                r = OptionalLong.empty(); // không rõ: node thấy mình là chủ mà không giữ phòng thì giành lại
            }
            OptionalLong result = r;
            post(h -> h.onFenced(result));
        });
    }

    @Override
    public void recover(long roomId, long afterSeq) {
        blocking.execute(() -> {
            Recovery r;
            try {
                r = store.load(roomId, afterSeq)
                        .map(l -> new Recovery(l.head(), l.snapshot(), l.entries(), false))
                        .orElse(Recovery.failure());
            } catch (JournalUnavailableException e) {
                r = Recovery.failure();
            }
            Recovery result = r;
            post(h -> h.onRecovered(result));
        });
    }

    @Override
    public void append(long roomId, long epoch, long expectedSeq, JournalRecord record) {
        blocking.execute(() -> {
            AppendOutcome o;
            try {
                OptionalLong seq = store.append(roomId, epoch, expectedSeq, record.recordId(), record.kind(),
                        record.payload());
                o = seq.isPresent() ? new AppendOutcome.Committed(seq.getAsLong()) : new AppendOutcome.Lost();
            } catch (JournalAdmissionException e) {
                o = new AppendOutcome.Denied(e.rateLimited());
            } catch (JournalUnavailableException e) {
                o = new AppendOutcome.Unknown();
            }
            AppendOutcome result = o;
            post(h -> h.onAppended(result));
        });
    }

    @Override
    public void hold(Journaled<BetIntent> intent) {
        UUID t = intent.value().transferId();
        blocking.execute(() -> {
            HoldOutcome o;
            try {
                o = wallet.hold(intent);
            } catch (RuntimeException e) {
                o = HoldOutcome.UNKNOWN;
            }
            HoldOutcome result = o;
            post(h -> h.onHoldResult(t, result));
        });
    }

    @Override
    public void cancel(Journaled<ExcludeDecision> decision) {
        UUID t = decision.value().transferId();
        blocking.execute(() -> {
            boolean ok;
            try {
                ok = wallet.cancel(decision);
            } catch (RuntimeException e) {
                ok = false;
            }
            boolean result = ok;
            post(h -> h.onCancelResult(t, result));
        });
    }

    @Override
    public void settle(Journaled<SettlementDecision> decision) {
        UUID transferId = decision.value().bet().transferId();
        blocking.execute(() -> {
            SettlementOutcome outcome;
            try {
                outcome = wallet.settle(decision);
            } catch (RuntimeException e) {
                outcome = SettlementOutcome.UNKNOWN;
            }
            SettlementOutcome result = outcome;
            post(h -> h.onSettlementResult(transferId, result));
        });
    }

    @Override
    public void spin(Journaled<SpinIntent> intent) {
        blocking.execute(() -> {
            SpinOutcome outcome;
            try {
                outcome = wallet.spin(intent);
            } catch (RuntimeException e) {
                outcome = SpinOutcome.of(SpinOutcome.Status.UNKNOWN);
            }
            SpinOutcome result = outcome;
            post(h -> h.onSpinResult(intent.value().transferId(), result));
        });
    }

    @Override
    public void roundChanged(RoomHost room) {
        onRoundChanged.accept(room);
    }

    @Override
    public void saveSnapshot(long roomId, Snapshot snapshot) {
        blocking.execute(() -> {
            boolean ok;
            try {
                store.saveSnapshot(roomId, snapshot);
                ok = true;
            } catch (JournalUnavailableException e) {
                ok = false;
            }
            boolean result = ok;
            post(h -> h.onSnapshotSaved(result));
        });
    }

    @Override
    public void release(long roomId, long epoch) {
        blocking.execute(() -> {
            boolean ok;
            try {
                ok = store.release(roomId, node, epoch);
            } catch (JournalUnavailableException e) {
                ok = false;
            }
            boolean result = ok;
            post(h -> h.onReleased(result));
        });
    }

    @Override
    public void reply(Object replyTo, RoomHost.Reply reply) {
        replies.accept(replyTo, reply);
    }

    @Override
    public void later(long delayMillis, Runnable action) {
        timer.schedule(() -> mailbox.execute(action), delayMillis, TimeUnit.MILLISECONDS);
    }

    @Override
    public void stopped(long roomId, RoomHost.Phase reason) {
        handle.markStopped();
        onStopped.accept(reason);
    }
}
