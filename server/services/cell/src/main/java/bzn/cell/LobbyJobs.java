package bzn.cell;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/** Một việc mỗi khóa, lần kế tiếp xếp sau các khóa đã sẵn sàng. Tính cả việc đang chạy vào hạn mức. */
final class LobbyJobs implements AutoCloseable {
    private final int capacity;
    private final int perKey;
    private final Map<Long, ArrayDeque<Runnable>> queues = new HashMap<>();
    private final ExecutorService workers;
    private int pending;
    private boolean closing;

    LobbyJobs(String name, int threads, int capacity, int perKey) {
        if (perKey < 1 || perKey > capacity) throw new IllegalArgumentException();
        this.capacity = capacity;
        this.perKey = perKey;
        workers = Executors.newFixedThreadPool(threads, Thread.ofVirtual().name("lobby-" + name + "-", 0).factory());
    }

    synchronized boolean submit(long key, Runnable work) {
        if (closing || pending >= capacity) return false;
        var queue = queues.computeIfAbsent(key, ignored -> new ArrayDeque<>());
        if (queue.size() >= perKey) return false;
        queue.addLast(work);
        pending++;
        if (queue.size() == 1) schedule(key, work);
        return true;
    }

    private void schedule(long key, Runnable work) {
        workers.execute(() -> {
            try {
                work.run();
            } finally {
                finished(key);
            }
        });
    }

    private synchronized void finished(long key) {
        var queue = queues.get(key);
        queue.removeFirst();
        pending--;
        if (queue.isEmpty()) queues.remove(key);
        else if (!workers.isShutdown()) schedule(key, queue.getFirst());
        if (closing && pending == 0) workers.shutdown();
    }

    synchronized void stopAccepting() {
        closing = true;
        if (pending == 0) workers.shutdown();
    }

    @Override
    public void close() {
        stopAccepting();
        try {
            if (workers.awaitTermination(4, TimeUnit.SECONDS)) return;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        synchronized (this) {
            workers.shutdownNow();
        }
    }
}
