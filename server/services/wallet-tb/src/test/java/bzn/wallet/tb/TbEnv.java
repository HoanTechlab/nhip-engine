package bzn.wallet.tb;

import bzn.core.id.Uuid7Generator;
import bzn.testkit.containers.BznContainers;
import bzn.wallet.api.AccountIds;
import com.tigerbeetle.AccountBatch;
import com.tigerbeetle.Client;
import com.tigerbeetle.IdBatch;
import com.tigerbeetle.UInt128;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import org.testcontainers.containers.GenericContainer;

/** TigerBeetle cho test: container một replica, tài khoản nền, đọc số dư và kiểm bất biến của sổ. */
final class TbEnv implements AutoCloseable {

    static final int VND = 1;
    static final int CHIP = 2;
    static final long GAME = 1;
    static final long POT = 1;
    static final long GATEWAY = 1;
    static final int[] CURRENCIES = {VND, CHIP};

    /** Số dư thô của một tài khoản. */
    record Raw(long creditsPosted, long debitsPosted, long creditsPending, long debitsPending) {

        long available() {
            return creditsPosted - debitsPosted - debitsPending;
        }

        long held() {
            return debitsPending;
        }
    }

    /** Cỡ lô: cụm {@code --development} (tmpfs) chỉ nhận thông điệp rất nhỏ. */
    final int batch;
    final GenericContainer<?> container;
    final Client admin;
    final Uuid7Generator ids = Uuid7Generator.system();
    private final ConcurrentLinkedQueue<long[]> extraPlayers = new ConcurrentLinkedQueue<>();

    TbEnv(int cpus, String cacheGrid, boolean stablePort) throws InterruptedException {
        this(cpus, cacheGrid, stablePort, false);
    }

    TbEnv(int cpus, String cacheGrid, boolean stablePort, boolean memoryDisk) throws InterruptedException {
        batch = memoryDisk ? 25 : TbAccounts.BATCH;
        container = BznContainers.tigerbeetle(cpus, cacheGrid, stablePort, memoryDisk);
        container.start();
        admin = new Client(new byte[UInt128.SIZE], addresses());
        TbAccounts.openMeta(admin);
        for (int cur : CURRENCIES) {
            TbAccounts.openAggregate(admin, AccountIds.HOUSE, GAME, cur);
            TbAccounts.openAggregate(admin, AccountIds.JACKPOT, POT, cur);
            TbAccounts.openAggregate(admin, AccountIds.EXTERNAL, GATEWAY, cur);
        }
    }

    String[] addresses() {
        return new String[] {"127.0.0.1:" + container.getMappedPort(BznContainers.TIGERBEETLE_PORT)};
    }

    /** Mở người chơi [from, to] cho loại tiền và nạp {@code initial}; ghi nhớ để bộ kiểm bất biến quét. */
    void openPlayers(long from, long to, int currency, long initial) throws InterruptedException {
        TbAccounts.openPlayers(admin, ids, from, to, currency, initial, AccountIds.external(GATEWAY, currency), batch);
        extraPlayers.add(new long[] {from, to, currency});
    }

    Raw raw(UUID account) throws InterruptedException {
        IdBatch b = new IdBatch(1);
        b.add(TbIds.bytes(account));
        AccountBatch a = admin.lookupAccounts(b);
        if (!a.next()) {
            throw new IllegalStateException("account not found " + account);
        }
        return read(a);
    }

    /** {available, held} của người chơi. */
    long[] balance(long user, int currency) throws InterruptedException {
        Raw r = raw(AccountIds.player(user, currency));
        return new long[] {r.available(), r.held()};
    }

    private static Raw read(AccountBatch a) {
        return new Raw(a.getCreditsPosted(UInt128.LeastSignificant), a.getDebitsPosted(UInt128.LeastSignificant),
                a.getCreditsPending(UInt128.LeastSignificant), a.getDebitsPending(UInt128.LeastSignificant));
    }

    /** Đọc nhiều tài khoản người chơi theo lô; trả số dư theo thứ tự yêu cầu (lỗi nếu thiếu). */
    Raw[] players(long from, long to, int currency) throws InterruptedException {
        int n = (int) (to - from + 1);
        Raw[] out = new Raw[n];
        for (int start = 0; start < n; start += batch) {
            int end = Math.min(n, start + batch);
            IdBatch b = new IdBatch(end - start);
            for (int i = start; i < end; i++) {
                b.add(TbIds.bytes(AccountIds.player(from + i, currency)));
            }
            AccountBatch a = admin.lookupAccounts(b);
            while (a.next()) {
                long user = a.getId(UInt128.LeastSignificant); // 64 bit thấp của mã tài khoản = mã người chơi
                out[(int) (user - from)] = read(a);
            }
        }
        for (Raw r : out) {
            if (r == null) {
                throw new IllegalStateException("player account missing");
            }
        }
        return out;
    }

    /**
     * Bất biến của sổ, theo từng loại tiền (đọc lúc không có lệnh nào đang chạy):
     * Σ(credits_posted − debits_posted) = 0 và Σ credits_pending = Σ debits_pending trên mọi tài khoản đã biết (nên
     * chuyển khoản vào tài khoản lạ sẽ lộ ra); mỗi người chơi không âm kể cả số đang giữ.
     */
    List<String> violations() throws InterruptedException {
        List<String> out = new ArrayList<>();
        Map<Integer, long[]> sums = new TreeMap<>(); // {Σposted net, Σcredits pending, Σdebits pending}
        for (int cur : CURRENCIES) {
            sums.put(cur, new long[3]);
            for (UUID id : new UUID[] {AccountIds.house(GAME, cur), AccountIds.jackpot(POT, cur),
                AccountIds.external(GATEWAY, cur)}) {
                add(sums.get(cur), raw(id));
            }
        }
        // Tài khoản meta (bia mộ, dấu actionId) phải luôn 0.
        Raw metaD = raw(TbIds.META_DEBIT_ACCOUNT);
        Raw metaC = raw(TbIds.META_CREDIT_ACCOUNT);
        if (metaD.debitsPosted() != 0 || metaC.creditsPosted() != 0 || metaD.debitsPending() != 0) {
            out.add("meta accounts moved money: " + metaD + " " + metaC);
        }
        for (long[] r : extraPlayers) {
            int cur = (int) r[2];
            Raw[] ps = players(r[0], r[1], cur);
            for (int i = 0; i < ps.length; i++) {
                add(sums.get(cur), ps[i]);
                if (ps[i].available() < 0) {
                    out.add("player " + (r[0] + i) + "/" + cur + " negative: " + ps[i]);
                }
            }
        }
        for (Map.Entry<Integer, long[]> e : sums.entrySet()) {
            if (e.getValue()[0] != 0) {
                out.add("currency " + e.getKey() + ": sum of posted balances = " + e.getValue()[0]);
            }
            if (e.getValue()[1] != e.getValue()[2]) {
                out.add("currency " + e.getKey() + ": pending credits " + e.getValue()[1] + " != pending debits "
                        + e.getValue()[2]);
            }
        }
        return out;
    }

    private static void add(long[] sum, Raw r) {
        sum[0] += r.creditsPosted() - r.debitsPosted();
        sum[1] += r.creditsPending();
        sum[2] += r.debitsPending();
    }

    @Override
    public void close() {
        try {
            admin.close();
        } finally {
            container.stop();
        }
    }
}
