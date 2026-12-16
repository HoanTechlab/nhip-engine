package bzn.wallet.pg;

import bzn.wallet.api.WalletRequest;
import bzn.wallet.api.WalletResult;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.UUID;
import java.util.zip.CRC32C;

/** Định dạng nhị phân nội bộ, phiên bản 1. Chỉ hỗ trợ một game, một hũ và hai loại tiền của bài đo. */
final class LabBatch {
    static final int MAX = 256;
    private static final int MAGIC = 0x425a4e01;
    private final ByteBuffer data = ByteBuffer.allocate(128 * MAX + 64);
    private final CRC32C crc = new CRC32C();

    void begin(int trial, long seq, long epoch, int size) {
        data.clear().putInt(MAGIC).putInt(trial).putLong(seq).putLong(epoch).putInt(size);
    }

    void append(WalletRequest r, WalletResult res) {
        uuid(r.txId());
        data.putLong(r.userId());
        switch (r) {
            case WalletRequest.Spin s -> {
                data.put((byte) 1).putInt(s.currency());
                uuid(s.actionId());
                data.putLong(s.bet()).putLong(s.win()).putLong(s.contribution());
            }
            case WalletRequest.Hold h ->
                    data.put((byte) 2).putInt(h.currency()).putLong(h.amount()).putLong(h.expiresAtMillis());
            case WalletRequest.Settle s -> data.put((byte) 3).putLong(s.payout());
            default -> throw new IllegalArgumentException();
        }
        data.putInt(res.status().ordinal()).putInt(res.state() == null ? 0 : res.state().code())
                .putLong(res.available()).putLong(res.held()).putLong(res.version());
    }

    byte[] finish(LabLedger ledger) {
        for (int i = 0; i < 2; i++) data.putLong(ledger.house(i)).putLong(ledger.pot(i));
        data.putInt(checksum(data.array(), data.position()));
        return Arrays.copyOf(data.array(), data.position());
    }

    void replay(byte[] body, int trial, long seq, long epoch, LabLedger ledger) {
        if (body.length < 64 || body.length > data.capacity()) throw corrupt();
        var in = ByteBuffer.wrap(body);
        if (checksum(body, body.length - 4) != in.getInt(body.length - 4)
                || in.getInt() != MAGIC || in.getInt() != trial || in.getLong() != seq || in.getLong() != epoch) {
            throw corrupt();
        }
        int size = in.getInt();
        if (size < 1 || size > MAX) throw corrupt();
        for (int i = 0; i < size; i++) {
            UUID tx = uuid(in);
            long user = in.getLong();
            WalletRequest r = switch (in.get()) {
                case 1 -> {
                    int cur = in.getInt();
                    yield new WalletRequest.Spin(uuid(in), tx, user, cur, WalletDb.GAME, WalletDb.POT,
                            in.getLong(), in.getLong(), in.getLong());
                }
                case 2 -> new WalletRequest.Hold(tx, user, in.getInt(), WalletDb.GAME, in.getLong(), in.getLong());
                case 3 -> new WalletRequest.Settle(tx, user, in.getLong());
                default -> throw corrupt();
            };
            if (!LabLedger.supports(r)) throw corrupt();
            WalletResult res = ledger.apply(r);
            if (in.getInt() != res.status().ordinal() || in.getInt() != (res.state() == null ? 0 : res.state().code())
                    || in.getLong() != res.available() || in.getLong() != res.held() || in.getLong() != res.version()) {
                throw corrupt();
            }
        }
        for (int i = 0; i < 2; i++) {
            if (in.getLong() != ledger.house(i) || in.getLong() != ledger.pot(i)) throw corrupt();
        }
        if (in.remaining() != 4) throw corrupt();
    }

    private int checksum(byte[] bytes, int length) {
        crc.reset();
        crc.update(bytes, 0, length);
        return (int) crc.getValue();
    }

    private void uuid(UUID id) { data.putLong(id.getMostSignificantBits()).putLong(id.getLeastSignificantBits()); }
    private static UUID uuid(ByteBuffer b) { return new UUID(b.getLong(), b.getLong()); }
    private static IllegalStateException corrupt() { return new IllegalStateException("Sai nội dung lô ví thử"); }
}
