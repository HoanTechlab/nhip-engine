package bzn.wallet.pg;

import bzn.core.time.Clock;
import java.sql.SQLException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.LongAdder;

/** Gom đúng các yêu cầu có mặt trước khi đọc. Không nối yêu cầu mới vào ảnh đang đọc dở. */
final class WalletReadQueue<I, O> implements AutoCloseable {
    private static final long MAX_WAIT_NANOS = TimeUnit.MILLISECONDS.toNanos(750);

    interface Query<I, O> {
        List<O> read(List<I> inputs) throws SQLException;
    }

    private record Request<I, O>(I input, long queuedAt, CompletableFuture<O> answer) {}

    private final Executor threads;
    private final Clock clock;
    private final int concurrency;
    private final int capacity;
    private final int batchSize;
    private final Query<I, O> query;
    private final LongAdder rejected;
    private final ArrayDeque<Request<I, O>> waiting = new ArrayDeque<>();
    private final Set<CompletableFuture<O>> pending = new HashSet<>();
    private int workers;
    private boolean closed;

    WalletReadQueue(Executor threads, Clock clock, int concurrency, int capacity, int batchSize,
                    LongAdder rejected, Query<I, O> query) {
        this.threads = threads;
        this.clock = clock;
        this.concurrency = concurrency;
        this.capacity = capacity;
        this.batchSize = batchSize;
        this.rejected = rejected;
        this.query = query;
    }

    synchronized CompletableFuture<O> submit(I input) {
        if (closed) return CompletableFuture.failedFuture(new IllegalStateException("Ví đã dừng"));
        if (waiting.size() >= capacity) return CompletableFuture.failedFuture(busy());
        var request = new Request<>(input, clock.nanos(), new CompletableFuture<O>());
        pending.add(request.answer());
        waiting.addLast(request);
        if (workers < concurrency) {
            workers++;
            try {
                threads.execute(this::drain);
            } catch (RejectedExecutionException e) {
                workers--;
                waiting.removeLast();
                pending.remove(request.answer());
                request.answer().completeExceptionally(e);
            }
        }
        return request.answer();
    }

    private RejectedExecutionException busy() {
        rejected.increment();
        return new RejectedExecutionException("Hàng đợi đọc ví quá tải");
    }

    private void drain() {
        for (;;) {
            var batch = new ArrayList<Request<I, O>>(batchSize);
            synchronized (this) {
                if (waiting.isEmpty()) {
                    workers--;
                    return;
                }
                while (batch.size() < batchSize && !waiting.isEmpty()) batch.add(waiting.removeFirst());
            }
            // Không giữ khóa hàng đợi khi gọi SQL hay chạy phần xử lý câu trả lời.
            long now = clock.nanos();
            var live = new ArrayList<Request<I, O>>(batch.size());
            for (var r : batch) {
                if (r.answer().isDone()) continue;
                if (now - r.queuedAt() >= MAX_WAIT_NANOS) r.answer().completeExceptionally(busy());
                else live.add(r);
            }
            try {
                if (live.isEmpty()) continue;
                var results = query.read(live.stream().map(Request::input).toList());
                if (results.size() != live.size()) throw new IllegalStateException("Thiếu kết quả đọc ví");
                for (int i = 0; i < live.size(); i++) live.get(i).answer().complete(results.get(i));
            } catch (SQLException | RuntimeException e) {
                live.forEach(r -> r.answer().completeExceptionally(e));
            } finally {
                synchronized (this) {
                    for (var r : batch) pending.remove(r.answer());
                }
            }
        }
    }

    @Override
    public void close() {
        List<CompletableFuture<O>> answers;
        synchronized (this) {
            closed = true;
            waiting.clear();
            answers = List.copyOf(pending);
            pending.clear();
        }
        for (var answer : answers) answer.completeExceptionally(new IllegalStateException("Ví đã dừng"));
    }
}
