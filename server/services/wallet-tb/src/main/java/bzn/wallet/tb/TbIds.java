package bzn.wallet.tb;

import bzn.wallet.api.AccountIds;
import com.tigerbeetle.UInt128;
import java.util.UUID;

/**
 * Quy ước ánh xạ API ví lên TigerBeetle (S3b): mỗi loại tiền một {@code ledger} (mã loại tiền, 1..), tài khoản có
 * {@code code} = loại tài khoản của {@link AccountIds}, mã u128 = bit của UUIDv7 (không đổi thứ tự bit, nên mã tăng
 * dần theo thời gian như trong PostgreSQL).
 */
final class TbIds {

    /** Ledger riêng cho bia mộ và dấu actionId: không lẫn với loại tiền nào. */
    static final int META_LEDGER = 0xFF00;

    static final int KIND_META_DEBIT = 7;
    static final int KIND_META_CREDIT = 8;

    /** Mã (code) của chuyển khoản, để đọc lại sổ biết chuyển khoản thuộc lệnh nào. */
    static final int CODE_HOLD = 1;
    static final int CODE_WIN = 2;
    static final int CODE_CREDIT = 3;
    static final int CODE_SPIN = 4;
    static final int CODE_POT = 5;
    static final int CODE_ACTION = 90;
    static final int CODE_TOMBSTONE = 91;

    static final UUID META_DEBIT_ACCOUNT = AccountIds.of(KIND_META_DEBIT, 0, 0);
    static final UUID META_CREDIT_ACCOUNT = AccountIds.of(KIND_META_CREDIT, 0, 0);

    private TbIds() {
    }

    static byte[] bytes(UUID id) {
        return UInt128.asBytes(id);
    }

    static UUID uuid(long leastSignificant, long mostSignificant) {
        return new UUID(mostSignificant, leastSignificant);
    }
}
