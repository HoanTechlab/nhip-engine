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
import bzn.core.time.Clock;
import bzn.journal.JournalAdmissionException;
import bzn.journal.JournalStore;
import bzn.journal.JournalUnavailableException;
import bzn.journal.Snapshot;
import java.lang.System.Logger;
import java.lang.System.Logger.Level;
import java.util.OptionalLong;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/**
 * {@link RoomIo} thật: lời gọi chặn tới PostgreSQL và ví chạy trên luồng ảo; kết quả đưa lại hộp thư của phòng.
 * Lỗi CSDL/ví ({@link JournalUnavailableException}, ngoại lệ của cổng ví) được hiểu là KHÔNG RÕ kết quả. Lỗi bất ngờ
 * khác khi ghi hoặc đọc journal cô lập phòng (E1) thay vì để phòng chờ mãi một kết quả không bao giờ tới. Lỗi khi gửi
 * trả lời không bao giờ lọt vào máy trạng thái của phòng: trả lời mất thì client gửi lại cùng mã.
 */
public final class JdbcRoomIo implements RoomIo {

    private static final Logger LOG = System.getLogger(JdbcRoomIo.class.getName());
    private static final long RULE_LOG_EVERY_NANOS = TimeUnit.SECONDS.toNanos(10);
    private static final int DETAIL_LIMIT = 2_000;

    private final String node;
    private final JournalStore store;
    private final WalletPort wallet;
    private final Executor blocking;
    private final Mailbox mailbox;
    private final ScheduledExecutorService timer;
    private final BiConsumer<Object, RoomHost.Reply> replies;
    private final HostHandle handle;
    private final Consumer<RoomHost.Phase> onStopped;
    private final Consumer<RoomHost> onStateChanged;
    private final Clock clock;
    private RoomHost host;
    private long ruleLoggedAt;
    private boolean ruleLogged;
    private long rulesSuppressed;

    public JdbcRoomIo(String node, JournalStore store, WalletPort wallet, Executor blocking, Mailbox mailbox,
                      ScheduledExecutorService timer, BiConsumer<Object, RoomHost.Reply> replies, HostHandle handle,
                      Consumer<RoomHost.Phase> onStopped) {
        this(node, store, wallet, blocking, mailbox, timer, replies, handle, onStopped, ignored -> { });
    }

    public JdbcRoomIo(String node, JournalStore store, WalletPort wallet, Executor blocking, Mailbox mailbox,
                      ScheduledExecutorService timer, BiConsumer<Object, RoomHost.Reply> replies, HostHandle handle,
                      Consumer<RoomHost.Phase> onStopped, Consumer<RoomHost> onStateChanged) {
        this(node, store, wallet, blocking, mailbox, timer, replies, handle, onStopped, onStateChanged, Clock.system());
    }

    public JdbcRoomIo(String node, JournalStore store, WalletPort wallet, Executor blocking, Mailbox mailbox,
                      ScheduledExecutorService timer, BiConsumer<Object, RoomHost.Reply> replies, HostHandle handle,
                      Consumer<RoomHost.Phase> onStopped, Consumer<RoomHost> onStateChanged, Clock clock) {
        this.node = node;
        this.store = store;
        this.wallet = wallet;
        this.blocking = blocking;
        this.mailbox = mailbox;
        this.timer = timer;
        this.replies = replies;
        this.handle = handle;
        this.onStopped = onStopped;
        this.onStateChanged = onStateChanged;
        this.clock = clock;
    }

    public void bind(RoomHost h) {
        this.host = h;
    }

    private void post(Consumer<RoomHost> action) {
        try {
            mailbox.execute(() -> action.accept(host));
        } catch (RejectedExecutionException closing) {
            // Node đang tắt: phòng sẽ dừng, kết quả này không còn ai cần.
        }
    }

    /** Chạy việc chặn; node đang tắt thì bỏ qua (phòng sẽ dừng, chủ sau phục hồi từ journal). */
    private void submit(Runnable task) {
        try {
            blocking.execute(task);
        } catch (RejectedExecutionException closing) {
            LOG.log(Level.DEBUG, "Node đang tắt, bỏ việc I/O của phòng");
        }
    }

    /** Lỗi bất ngờ ở tầng journal: cô lập phòng thay vì để phòng chờ mãi. */
    private void unexpected(String stage, RuntimeException failure) {
        post(h -> h.fault(stage, failure));
    }

    @Override
    public void fence(long roomId, long seenEpoch) {
        submit(() -> {
            OptionalLong r;
            try {
                r = store.fence(roomId, node, seenEpoch);
            } catch (JournalUnavailableException e) {
                r = OptionalLong.empty(); // không rõ: node thấy mình là chủ mà không giữ phòng thì giành lại
            } catch (RuntimeException e) {
                LOG.log(Level.ERROR, "Rào phòng " + roomId + " lỗi bất ngờ; coi như không rõ", e);
                r = OptionalLong.empty();
            }
            OptionalLong result = r;
            post(h -> h.onFenced(result));
        });
    }

    @Override
    public void recover(long roomId, long afterSeq) {
        submit(() -> {
            Recovery r;
            try {
                r = store.load(roomId, afterSeq)
                        .map(l -> new Recovery(l.head(), l.snapshot(), l.entries(), false))
                        .orElse(Recovery.failure());
            } catch (JournalUnavailableException e) {
                r = Recovery.failure();
            } catch (RuntimeException e) {
                unexpected("journal.recover", e);
                return;
            }
            Recovery result = r;
            post(h -> h.onRecovered(result));
        });
    }

    @Override
    public void append(long roomId, long epoch, long expectedSeq, JournalRecord record) {
        submit(() -> {
            AppendOutcome o;
            try {
                OptionalLong seq = store.append(roomId, epoch, expectedSeq, record.recordId(), record.kind(),
                        record.payload());
                o = seq.isPresent() ? new AppendOutcome.Committed(seq.getAsLong()) : new AppendOutcome.Lost();
            } catch (JournalAdmissionException e) {
                o = new AppendOutcome.Denied(e.rateLimited());
            } catch (JournalUnavailableException e) {
                o = new AppendOutcome.Unknown();
            } catch (RuntimeException e) {
                unexpected("journal.append", e); // có thể đã ghi: chủ sau đọc lại journal
                return;
            }
            AppendOutcome result = o;
            post(h -> h.onAppended(result));
        });
    }

    @Override
    public void hold(Journaled<BetIntent> intent) {
        UUID t = intent.value().transferId();
        submit(() -> {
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
        submit(() -> {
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
        submit(() -> {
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
        submit(() -> {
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
        onStateChanged.accept(room);
    }

    @Override
    public void saveSnapshot(long roomId, Snapshot snapshot) {
        submit(() -> {
            boolean ok;
            try {
                store.saveSnapshot(roomId, snapshot);
                ok = true;
            } catch (RuntimeException e) {
                LOG.log(Level.WARNING, "Chưa lưu được ảnh chụp phòng " + roomId + " tại seq " + snapshot.seq(), e);
                ok = false;
            }
            boolean result = ok;
            post(h -> h.onSnapshotSaved(result));
        });
    }

    @Override
    public void release(long roomId, long epoch) {
        submit(() -> {
            boolean ok;
            try {
                ok = store.release(roomId, node, epoch);
            } catch (RuntimeException e) {
                LOG.log(Level.WARNING, "Chưa trả được phòng " + roomId, e);
                ok = false;
            }
            boolean result = ok;
            post(h -> h.onReleased(result));
        });
    }

    @Override
    public void reply(Object replyTo, RoomHost.Reply reply) {
        try {
            replies.accept(replyTo, reply);
        } catch (RuntimeException e) {
            LOG.log(Level.WARNING, "Không gửi được trả lời của phòng " + handle.roomId(), e);
        }
    }

    @Override
    public void later(long delayMillis, Runnable action) {
        try {
            timer.schedule(() -> {
                try {
                    mailbox.execute(action);
                } catch (RejectedExecutionException closing) {
                    // node đang tắt
                }
            }, delayMillis, TimeUnit.MILLISECONDS);
        } catch (RejectedExecutionException closing) {
            // node đang tắt: phòng sắp dừng, không còn hẹn giờ nào cần chạy
        }
    }

    @Override
    public void faulted(long roomId, long epoch, String stage, Throwable cause) {
        LOG.log(Level.ERROR, "Phòng " + roomId + " bị cô lập ở bước " + stage + " (node " + node + ", thế hệ " + epoch
                + "); vẫn giữ quyền chủ, cần sửa luật hoặc dữ liệu rồi khởi động lại node", cause);
        String detail = describe(cause);
        submit(() -> {
            try {
                store.recordFault(roomId, epoch, node, stage, detail);
            } catch (RuntimeException e) {
                LOG.log(Level.WARNING, "Chưa ghi được lỗi cô lập của phòng " + roomId, e);
            }
        });
    }

    @Override
    public void ruleRejected(long roomId, String stage, RuntimeException cause) {
        long now = clock.nanos();
        if (ruleLogged && now - ruleLoggedAt < RULE_LOG_EVERY_NANOS) {
            rulesSuppressed++;
            return;
        }
        LOG.log(Level.ERROR, "Luật của phòng " + roomId + " lỗi ở bước " + stage + "; chỉ từ chối lệnh"
                + (rulesSuppressed > 0 ? " (bỏ qua " + rulesSuppressed + " lỗi trong 10 giây trước)" : ""), cause);
        ruleLogged = true;
        ruleLoggedAt = now;
        rulesSuppressed = 0;
    }

    /** Tên lỗi, thông điệp và vài khung đầu của ngăn xếp: đủ để biết lỗi nằm ở module luật nào. */
    static String describe(Throwable cause) {
        var out = new StringBuilder(cause.getClass().getName());
        if (cause.getMessage() != null) {
            out.append(": ").append(cause.getMessage());
        }
        StackTraceElement[] frames = cause.getStackTrace();
        for (int i = 0; i < Math.min(5, frames.length); i++) {
            out.append("\n  at ").append(frames[i]);
        }
        return out.length() <= DETAIL_LIMIT ? out.toString() : out.substring(0, DETAIL_LIMIT);
    }

    @Override
    public void stopped(long roomId, RoomHost.Phase reason) {
        handle.markStopped();
        onStopped.accept(reason);
    }
}
