package bzn.journal;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Các thao tác chặn chạy trên luồng I/O. Mỗi kho dùng chung DB với journal. */
public interface ReceiptStore {
    record Key(UUID id, boolean byTransfer) { }

    /** False khi đã mất quyền. Có lỗi thì không được phép bỏ dữ liệu trong bộ nhớ. */
    boolean archive(long room, String node, long epoch, long throughSeq, List<StoredReceipt> receipts);

    /** Chỉ trả các khoá đã tồn tại trong phòng này. */
    Map<Key, StoredReceipt> find(long room, List<Key> keys);
}
