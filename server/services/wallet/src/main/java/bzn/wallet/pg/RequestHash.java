package bzn.wallet.pg;

import bzn.wallet.api.WalletRequest;
import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.UUID;

/** Mã băm nội dung lệnh (16 byte đầu của SHA-256) để nhận ra "cùng mã, khác nội dung". */
final class RequestHash {

    private RequestHash() {
    }

    static byte[] of(WalletRequest r) {
        ByteBuffer b = ByteBuffer.allocate(128);
        switch (r) {
            case WalletRequest.Hold h -> {
                b.put((byte) 1);
                uuid(b, h.txId());
                b.putLong(h.userId()).putInt(h.currency()).putLong(h.game()).putLong(h.amount());
            }
            case WalletRequest.Credit c -> {
                b.put((byte) 3);
                uuid(b, c.txId());
                b.putLong(c.userId()).putInt(c.currency());
                uuid(b, c.fromAccount());
                b.putLong(c.amount());
            }
            case WalletRequest.Spin s -> {
                b.put((byte) 4);
                uuid(b, s.txId());
                b.putLong(s.userId()).putInt(s.currency()).putLong(s.game()).putLong(s.pot()).putLong(s.bet())
                        .putLong(s.win()).putLong(s.contribution());
                if (s.jackpot()) {
                    b.put((byte) 1);
                }
            }
            case WalletRequest.Settle s -> {
                b.put((byte) 2);
                uuid(b, s.txId());
                b.putLong(s.payout());
            }
            case WalletRequest.Cancel c -> {
                b.put((byte) 5);
                uuid(b, c.txId());
            }
        }
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            md.update(b.array(), 0, b.position());
            return Arrays.copyOf(md.digest(), 16);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void uuid(ByteBuffer b, UUID id) {
        b.putLong(id.getMostSignificantBits()).putLong(id.getLeastSignificantBits());
    }
}
