package bzn.runtime;

import bzn.cluster.node.HostHandle;
import bzn.cluster.room.AppendOutcome;
import bzn.cluster.room.BetIntent;
import bzn.cluster.room.ExcludeDecision;
import bzn.cluster.room.HoldOutcome;
import bzn.cluster.room.JournalRecord;
import bzn.cluster.room.Journaled;
import bzn.cluster.room.ReceiptIo;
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
import bzn.journal.ReceiptStore.Key;
import bzn.journal.Snapshot;
import bzn.journal.StoredReceipt;
import java.lang.System.Logger;
import java.lang.System.Logger.Level;
import java.util.List;
import java.util.Map;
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
 * Lỗi CSDL/ví ({@link JournalUnavailableException}, ngoại lệ của cổng ví) được hiểu là KHÔNG RÕ kết quả; lỗi bất ngờ
 * của ví được ghi log (có giới hạn) để vòng gửi lại không âm thầm. Lỗi bất ngờ khác khi ghi hoặc đọc journal cô lập
 * phòng (E1) thay vì để phòng chờ mãi một kết quả không bao giờ tới. Lỗi khi gửi trả lời hoặc khi phát trạng thái phòng
 * (phần trình bày) không bao giờ lọt vào máy trạng thái của phòng: client gửi lại cùng mã hoặc đọc lại ảnh chụp.
 */
public final class JdbcRoomIo implements RoomIo, ReceiptIo {

    private static final Logger LOG = System.getLogger(JdbcRoomIo.class.getName());
    private static final long LOG_EVERY_NANOS = TimeUnit.SECONDS.toNanos(10);
    private static final int DETAIL_LIMIT = 2_000;
    private static final long FAULT_RECORD_RETRY_MS = 1_000;
    private static final long FAULT_RECORD_RETRY_MAX_MS = 30_000;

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
    private final Throttle ruleLog = new Throttle();
    private final Throttle walletLog = new Throttle();
    private final Throttle rejectedSettlementLog = new Throttle();
    private final Throttle presentationLog = new Throttle();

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
    private void unexpected(String stage, Throwable failure) {
        post(h -> h.fault(stage, failure));
    }

    /** Ví lỗi bất ngờ: coi như không rõ (phòng gửi lại cùng mã) nhưng không để vòng gửi lại âm thầm. */
    private void walletFailed(String op, UUID transferId, Throwable failure) {
        long skipped = walletLog.admit(clock.nanos());
        if (skipped >= 0) {
            LOG.log(Level.ERROR, "Gọi ví " + op + " cho " + transferId + " ở phòng " + handle.roomId()
                    + " lỗi bất ngờ; coi như chưa rõ, sẽ gửi lại cùng mã" + suppressed(skipped), failure);
        }
    }

    private static String suppressed(long skipped) {
        return skipped > 0 ? " (bỏ qua " + skipped + " lỗi trong 10 giây trước)" : "";
    }

    @Override
    public void fence(long roomId, long seenEpoch) {
        submit(() -> {
            OptionalLong r;
            try {
                r = store.fence(roomId, node, seenEpoch);
            } catch (JournalUnavailableException e) {
                r = OptionalLong.empty(); // không rõ: node thấy mình là chủ mà không giữ phòng thì giành lại
            } catch (RuntimeException | Error e) {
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
                        .map(l -> new Recovery(l.head(), l.snapshot(), l.entries(), false, l.observedAt(),
                                l.resumeAfterDrain()))
                        .orElse(Recovery.failure());
            } catch (JournalUnavailableException e) {
                r = Recovery.failure();
            } catch (RuntimeException | Error e) {
                unexpected("journal.recover", e);
                return;
            }
            Recovery result = r;
            post(h -> h.onRecovered(result));
        });
    }

    @Override
    public void append(long roomId, long epoch, long expectedSeq, JournalRecord record) {
        write(() -> store.append(roomId, epoch, expectedSeq, record.recordId(), record.kind(), record.payload()));
    }

    @Override
    public int appendLimit() { return store.appendLimit(); }

    @Override
    public void appendBatch(long roomId, long epoch, long expectedSeq, List<JournalRecord> records) {
        write(() -> store.appendBatch(roomId, epoch, expectedSeq, records.stream()
                .map(r -> new JournalStore.Write(r.recordId(), r.kind(), r.payload())).toList()));
    }

    private void write(java.util.function.Supplier<OptionalLong> append) {
        submit(() -> {
            AppendOutcome o;
            try {
                OptionalLong seq = append.get();
                o = seq.isPresent() ? new AppendOutcome.Committed(seq.getAsLong()) : new AppendOutcome.Lost();
            } catch (JournalAdmissionException e) {
                o = new AppendOutcome.Denied(e.rateLimited());
            } catch (JournalUnavailableException e) {
                o = new AppendOutcome.Unknown();
            } catch (RuntimeException | Error e) {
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
            } catch (RuntimeException | Error e) {
                walletFailed("hold", t, e);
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
            } catch (RuntimeException | Error e) {
                walletFailed("cancel", t, e);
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
            } catch (RuntimeException | Error e) {
                walletFailed("settle", transferId, e);
                outcome = SettlementOutcome.UNKNOWN;
            }
            if (outcome == SettlementOutcome.REJECTED) {
                // Chốt đã ghi journal mà ví từ chối dứt khoát: ván không đi tiếp được. Phòng chưa tự cô lập vì cổng ví
                // diễn tập trả REJECTED cho mọi lệnh chốt; ít nhất không để việc này âm thầm.
                long skipped = rejectedSettlementLog.admit(clock.nanos());
                if (skipped >= 0) {
                    LOG.log(Level.ERROR, "Ví từ chối chốt " + transferId + " ở phòng " + handle.roomId()
                            + "; vé chưa chốt được, cần kiểm sổ ví và journal" + suppressed(skipped));
                }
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
            } catch (RuntimeException | Error e) {
                walletFailed("spin", intent.value().transferId(), e);
                outcome = SpinOutcome.of(SpinOutcome.Status.UNKNOWN);
            }
            SpinOutcome result = outcome;
            post(h -> h.onSpinResult(intent.value().transferId(), result));
        });
    }

    @Override
    public void roundChanged(RoomHost room) {
        try {
            onStateChanged.accept(room);
        } catch (RuntimeException e) {
            // Phần trình bày (NATS, view hoặc outcome của luật) lỗi không được cô lập một phòng đang chạy đúng: client
            // đọc lại ảnh chụp khi cần, lần phát sau sẽ đúng.
            presentationFailed(room.roomId(), "publish", e);
        }
    }

    @Override
    public void presentationFailed(long roomId, String stage, RuntimeException cause) {
        long skipped = presentationLog.admit(clock.nanos());
        if (skipped >= 0) {
            LOG.log(Level.ERROR, "Lỗi trình bày phòng " + roomId + " ở bước " + stage + suppressed(skipped), cause);
        }
    }

    @Override
    public ReceiptIo receipts() {
        return store.receipts() == null ? null : this;
    }

    @Override
    public void archive(long room, long epoch, long throughSeq, List<StoredReceipt> rows, Consumer<Boolean> done) {
        submit(() -> {
            try {
                if (store.receipts().archive(room, node, epoch, throughSeq, rows)) {
                    post(h -> done.accept(true));
                } else {
                    post(h -> h.stop(RoomHost.Phase.STOPPED));
                }
            } catch (JournalUnavailableException e) {
                LOG.log(Level.WARNING, "Chưa xác nhận lưu biên nhận phòng " + room, e);
                post(h -> done.accept(false));
            } catch (RuntimeException | Error e) {
                unexpected("journal.receipt.archive", e);
            }
        });
    }

    @Override
    public void find(long room, List<Key> keys, Consumer<Map<Key, StoredReceipt>> done) {
        submit(() -> {
            try {
                var found = store.receipts().find(room, keys);
                post(h -> done.accept(found));
            } catch (JournalUnavailableException e) {
                post(h -> done.accept(null));
            } catch (RuntimeException | Error e) {
                unexpected("journal.receipt.find", e);
            }
        });
    }

    @Override
    public void saveSnapshot(long roomId, Snapshot snapshot) {
        submit(() -> {
            boolean ok;
            try {
                store.saveSnapshot(roomId, snapshot);
                ok = true;
            } catch (RuntimeException | Error e) {
                LOG.log(Level.WARNING, "Chưa lưu được ảnh chụp phòng " + roomId + " tại seq " + snapshot.seq(), e);
                ok = false;
            }
            boolean result = ok;
            post(h -> h.onSnapshotSaved(snapshot.seq(), result));
        });
    }

    @Override
    public void release(long roomId, long epoch) {
        submit(() -> {
            boolean ok;
            try {
                ok = store.release(roomId, node, epoch);
            } catch (RuntimeException | Error e) {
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
        recordFault(roomId, epoch, stage, describe(cause), FAULT_RECORD_RETRY_MS);
    }

    /**
     * Ghi lỗi cô lập cho giám sát; kho journal lỗi thì thử lại có giãn cách chừng nào phòng còn bị cô lập (ghi trùng
     * không sao: mỗi thế hệ một dòng). Không ghi được thì cảnh báo không bật, nên không bỏ cuộc sau một lần.
     */
    private void recordFault(long roomId, long epoch, String stage, String detail, long retryMs) {
        submit(() -> {
            try {
                store.recordFault(roomId, epoch, node, stage, detail);
            } catch (RuntimeException | Error e) {
                LOG.log(Level.WARNING, "Chưa ghi được lỗi cô lập của phòng " + roomId + "; thử lại sau " + retryMs
                        + " ms", e);
                later(retryMs, () -> {
                    if (host != null && host.phase() == RoomHost.Phase.FAULTED) {
                        recordFault(roomId, epoch, stage, detail, Math.min(retryMs * 2, FAULT_RECORD_RETRY_MAX_MS));
                    }
                });
            }
        });
    }

    @Override
    public void ruleRejected(long roomId, String stage, RuntimeException cause) {
        long skipped = ruleLog.admit(clock.nanos());
        if (skipped >= 0) {
            LOG.log(Level.ERROR, "Luật của phòng " + roomId + " lỗi ở bước " + stage + "; chỉ từ chối lệnh"
                    + suppressed(skipped), cause);
        }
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
        // PostgreSQL không nhận ký tự NUL trong text. Dữ liệu lỗi không được làm mất cảnh báo cô lập.
        return out.substring(0, Math.min(out.length(), DETAIL_LIMIT)).replace('\0', '�');
    }

    @Override
    public void stopped(long roomId, RoomHost.Phase reason) {
        handle.markStopped();
        onStopped.accept(reason);
    }

    /** Tối đa một dòng log mỗi 10 giây cho một loại lỗi của một phòng; gọi từ nhiều luồng ảo nên có khoá. */
    private static final class Throttle {
        private boolean used;
        private long at;
        private long skipped;

        /** Số dòng đã bỏ qua kể từ dòng trước nếu được ghi lần này; -1 nếu lần này cũng bỏ qua. */
        synchronized long admit(long now) {
            if (used && now - at < LOG_EVERY_NANOS) {
                skipped++;
                return -1;
            }
            long out = skipped;
            used = true;
            at = now;
            skipped = 0;
            return out;
        }
    }
}
