package bzn.runtime;

import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * Hộp thư của một actor: chạy các việc TUẦN TỰ theo thứ tự gửi, trên một executor chung (luồng ảo). Không bao giờ
 * có hai việc của cùng hộp thư chạy cùng lúc; mỗi lượt chạy thấy mọi ghi của lượt trước (happens-before qua CAS).
 */
public final class Mailbox implements Executor {

    private final Executor carrier;
    private final Consumer<Throwable> onError;
    private final ConcurrentLinkedQueue<Runnable> queue = new ConcurrentLinkedQueue<>();
    private final AtomicBoolean scheduled = new AtomicBoolean();

    public Mailbox(Executor carrier, Consumer<Throwable> onError) {
        this.carrier = carrier;
        this.onError = onError;
    }

    @Override
    public void execute(Runnable task) {
        queue.add(task);
        schedule();
    }

    private void schedule() {
        if (scheduled.compareAndSet(false, true)) {
            carrier.execute(this::drain);
        }
    }

    private void drain() {
        try {
            Runnable r;
            while ((r = queue.poll()) != null) {
                try {
                    r.run();
                } catch (Throwable t) {
                    onError.accept(t);
                }
            }
        } finally {
            scheduled.set(false);
            if (!queue.isEmpty()) {
                schedule();
            }
        }
    }
}
