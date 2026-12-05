package bzn.wallet.tb;

import bzn.core.id.Uuid7Generator;
import bzn.wallet.api.AccountIds;
import com.tigerbeetle.AccountBatch;
import com.tigerbeetle.AccountFlags;
import com.tigerbeetle.Client;
import com.tigerbeetle.CreateAccountResultBatch;
import com.tigerbeetle.CreateAccountStatus;
import com.tigerbeetle.CreateTransferResultBatch;
import com.tigerbeetle.CreateTransferStatus;
import com.tigerbeetle.TransferBatch;
import java.util.UUID;

/**
 * Mở tài khoản và nạp tiền ban đầu (dựng dữ liệu cho test và đo tải). TigerBeetle tạo tài khoản bằng lệnh riêng, không
 * có "tự mở khi gặp" như hàm SQL; người chơi phải được mở trước khi nhận lệnh.
 */
public final class TbAccounts {

    /** 8.189 là số sự kiện tối đa mỗi yêu cầu (thông điệp 1 MiB / 128 byte); lấy tròn cho gọn. */
    public static final int BATCH = 8_000;

    private TbAccounts() {
    }

    /** Hai tài khoản của ledger meta dùng cho bia mộ và dấu actionId (lệnh không đụng tiền). */
    public static void openMeta(Client client) throws InterruptedException {
        AccountBatch b = new AccountBatch(2);
        add(b, TbIds.META_DEBIT_ACCOUNT, TbIds.META_LEDGER, TbIds.KIND_META_DEBIT, AccountFlags.NONE);
        add(b, TbIds.META_CREDIT_ACCOUNT, TbIds.META_LEDGER, TbIds.KIND_META_CREDIT, AccountFlags.NONE);
        check(client.createAccounts(b));
    }

    /** Tài khoản cộng dồn (nhà cái, hũ, bên ngoài): được phép âm (không cờ ràng buộc). */
    public static UUID openAggregate(Client client, int kind, long ref, int currency) throws InterruptedException {
        UUID id = AccountIds.of(kind, ref, currency);
        AccountBatch b = new AccountBatch(1);
        add(b, id, currency, kind, AccountFlags.NONE);
        check(client.createAccounts(b));
        return id;
    }

    /**
     * Mở người chơi [from, to] ({@code debits_must_not_exceed_credits}: không bao giờ âm, kể cả số đang giữ) và nạp
     * {@code initial} từ tài khoản bên ngoài bằng chuyển khoản một pha.
     */
    public static void openPlayers(Client client, Uuid7Generator ids, long from, long to, int currency, long initial,
                                   UUID external) throws InterruptedException {
        openPlayers(client, ids, from, to, currency, initial, external, BATCH);
    }

    /** Như trên với cỡ lô tuỳ chọn (cụm cấu hình {@code --development} chỉ nhận thông điệp rất nhỏ). */
    public static void openPlayers(Client client, Uuid7Generator ids, long from, long to, int currency, long initial,
                                   UUID external, int batch) throws InterruptedException {
        for (long start = from; start <= to; start += batch) {
            long end = Math.min(to, start + batch - 1);
            AccountBatch b = new AccountBatch((int) (end - start + 1));
            for (long u = start; u <= end; u++) {
                add(b, AccountIds.player(u, currency), currency, AccountIds.PLAYER,
                        AccountFlags.DEBITS_MUST_NOT_EXCEED_CREDITS);
            }
            check(client.createAccounts(b));
            if (initial > 0) {
                TransferBatch t = new TransferBatch((int) (end - start + 1));
                for (long u = start; u <= end; u++) {
                    UUID id = ids.next();
                    UUID player = AccountIds.player(u, currency);
                    t.add();
                    t.setId(id.getLeastSignificantBits(), id.getMostSignificantBits());
                    t.setDebitAccountId(external.getLeastSignificantBits(), external.getMostSignificantBits());
                    t.setCreditAccountId(player.getLeastSignificantBits(), player.getMostSignificantBits());
                    t.setAmount(initial, 0);
                    t.setLedger(currency);
                    t.setCode(TbIds.CODE_CREDIT);
                }
                CreateTransferResultBatch r = client.createTransfers(t);
                while (r.next()) {
                    if (r.getStatus() != CreateTransferStatus.Created) {
                        throw new IllegalStateException("funding failed: " + r.getStatus());
                    }
                }
            }
        }
    }

    private static void add(AccountBatch b, UUID id, int ledger, int code, int flags) {
        b.add();
        b.setId(id.getLeastSignificantBits(), id.getMostSignificantBits());
        b.setLedger(ledger);
        b.setCode(code);
        b.setFlags(flags);
    }

    private static void check(CreateAccountResultBatch r) {
        while (r.next()) {
            CreateAccountStatus s = r.getStatus();
            if (s != CreateAccountStatus.Created && s != CreateAccountStatus.Exists) {
                throw new IllegalStateException("create account failed: " + s);
            }
        }
    }
}
