package bzn.cluster.room;

import bzn.journal.ReceiptStore.Key;
import bzn.journal.StoredReceipt;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/** I/O bất đồng bộ. Mọi phản hồi phải về đúng hộp thư đã gửi yêu cầu. */
public interface ReceiptIo {
    /** False nếu chưa có bằng chứng ghi bền. */
    void archive(long room, long epoch, long throughSeq, List<StoredReceipt> rows, Consumer<Boolean> done);

    /** Null khi không đọc được. Một bản đồ rỗng có nghĩa đã đọc được và không thấy khoá nào. */
    void find(long room, List<Key> keys, Consumer<Map<Key, StoredReceipt>> done);
}
