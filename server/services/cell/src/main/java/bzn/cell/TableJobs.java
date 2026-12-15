package bzn.cell;

import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/** Mỗi bàn tối đa một việc đang chạy. Việc còn lại nằm bền ở DB, không xếp hàng vô hạn trên máy chủ. */
final class TableJobs implements AutoCloseable {
    private final int capacity;
    private final Set<Long> running = new HashSet<>();
    private final ExecutorService jobs = Executors.newThreadPerTaskExecutor(
            Thread.ofVirtual().name("duel-job-", 0).factory());

    TableJobs(int capacity) {
        if (capacity <= 0) throw new IllegalArgumentException();
        this.capacity = capacity;
    }

    synchronized boolean full() { return running.size() >= capacity || jobs.isShutdown(); }
    synchronized boolean busy(long room) { return running.contains(room); }

    synchronized boolean start(long room, Runnable work) {
        if (full() || !running.add(room)) return false;
        try {
            jobs.execute(() -> {
                try {
                    work.run();
                } finally {
                    synchronized (TableJobs.this) { running.remove(room); }
                }
            });
            return true;
        } catch (RuntimeException ex) {
            running.remove(room);
            throw ex;
        }
    }

    @Override
    public void close() {
        synchronized (this) { jobs.shutdownNow(); }
        try {
            if (!jobs.awaitTermination(6, TimeUnit.SECONDS)) {
                System.getLogger(TableJobs.class.getName()).log(System.Logger.Level.WARNING, "Còn bàn chờ khi dừng");
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }
}
