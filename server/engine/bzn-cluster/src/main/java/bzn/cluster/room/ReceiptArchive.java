package bzn.cluster.room;

import bzn.journal.ReceiptStore.Key;
import bzn.journal.StoredReceipt;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/** Điều phối biên nhận trong hộp thư phòng. Một lượt ghi và một lượt đọc theo lô tối đa cùng lúc. */
final class ReceiptArchive {
    private static final byte COMPACT = 5;
    static final int BATCH = 64;
    private static final int READ_BATCH = 128;
    private record Pending(Key key, Consumer<StoredReceipt> complete, Runnable failed) { }

    private final long room;
    private final RoomIo io;
    private final ReceiptIo port;
    private final ArrayDeque<Pending> requests = new ArrayDeque<>();
    private boolean reading;
    private boolean writing;
    private boolean stopped;
    private long generation;

    ReceiptArchive(long room, RoomIo io) {
        this.room = room;
        this.io = io;
        port = io.receipts();
    }

    boolean compacted() {
        return generation != 0;
    }

    boolean busy() {
        return reading || writing;
    }

    boolean enabled() {
        return port != null;
    }

    byte[] wrap(byte[] original) {
        if (!compacted()) {
            return original;
        }
        byte[] bytes = new byte[original.length + 1];
        bytes[0] = COMPACT;
        System.arraycopy(original, 0, bytes, 1, original.length);
        return bytes;
    }

    byte[] restore(byte[] bytes) {
        if (bytes.length == 0 || bytes[0] != COMPACT) {
            return bytes;
        }
        if (!enabled()) {
            throw new IllegalStateException("Ảnh rút gọn yêu cầu kho biên nhận");
        }
        generation++;
        return unwrap(bytes);
    }

    static byte[] unwrap(byte[] bytes) {
        return bytes.length > 0 && bytes[0] == COMPACT ? Arrays.copyOfRange(bytes, 1, bytes.length) : bytes;
    }

    void store(long epoch, long seq, List<StoredReceipt> rows, Runnable confirmed) {
        if (writing || stopped || rows.isEmpty()) {
            throw new IllegalStateException("Sai thứ tự ghi biên nhận");
        }
        writing = true;
        save(epoch, seq, List.copyOf(rows), confirmed);
    }

    private void save(long epoch, long seq, List<StoredReceipt> rows, Runnable confirmed) {
        if (stopped) {
            return;
        }
        port.archive(room, epoch, seq, rows, saved -> {
            if (stopped) {
                return;
            }
            if (!saved) {
                io.later(RoomHost.RETRY_MS, () -> save(epoch, seq, rows, confirmed));
                return;
            }
            writing = false;
            generation++;
            confirmed.run();
        });
    }

    boolean writing() {
        return writing;
    }

    /** Các yêu cầu chưa được kết luận vẫn tính vào hạn mức cho tới khi nhận phản hồi. */
    void lookup(Key key, Consumer<StoredReceipt> complete, Runnable failed) {
        if (stopped || requests.size() >= RoomHost.MAX_PENDING) {
            failed.run();
            return;
        }
        requests.addLast(new Pending(key, complete, failed));
        pump();
    }

    /** Giữ thứ tự khoá ván với các lệnh đang tra, chừa một chỗ cho mốc khoá khi hàng tra đầy. */
    void afterReads(Runnable action, Runnable failed) {
        if (stopped || requests.size() > RoomHost.MAX_PENDING) {
            failed.run();
        } else if (requests.isEmpty()) {
            action.run();
        } else {
            requests.addLast(new Pending(null, ignored -> action.run(), failed));
        }
    }

    private void pump() {
        if (reading || stopped || requests.isEmpty()) {
            return;
        }
        reading = true;
        while (!requests.isEmpty() && requests.getFirst().key() == null) {
            requests.removeFirst().complete().accept(null);
        }
        if (requests.isEmpty()) {
            reading = false;
            return;
        }
        long before = generation;
        var keys = requests.stream().limit(READ_BATCH).map(Pending::key).takeWhile(k -> k != null).toList();
        port.find(room, keys, result -> onRead(before, keys.size(), result));
    }

    private void onRead(long before, int count, Map<Key, StoredReceipt> result) {
        if (stopped) {
            return;
        }
        // Có thể DB đã trả "trống" ngay trước khi lô vừa xong bị bỏ khỏi RAM.
        if (before == generation || result == null) {
            for (int i = 0; i < count && !stopped; i++) {
                var pending = requests.removeFirst();
                if (result == null) {
                    pending.failed().run();
                } else {
                    pending.complete().accept(result.get(pending.key()));
                }
            }
        }
        reading = false;
        pump();
    }

    void stop() {
        stopped = true;
        while (!requests.isEmpty()) {
            requests.removeFirst().failed().run();
        }
    }
}
