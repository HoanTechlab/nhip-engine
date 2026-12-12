package bzn.wallet.tb;

import bzn.core.id.Uuid7;
import bzn.core.time.Clock;
import bzn.wallet.api.AccountIds;
import bzn.wallet.api.Balance;
import bzn.wallet.api.TxState;
import bzn.wallet.api.WalletRequest;
import bzn.wallet.api.WalletResult;
import bzn.wallet.api.WalletService;
import bzn.wallet.api.WalletStatus;
import com.tigerbeetle.AccountBatch;
import com.tigerbeetle.Client;
import com.tigerbeetle.CreateTransferResultBatch;
import com.tigerbeetle.CreateTransferStatus;
import com.tigerbeetle.IdBatch;
import com.tigerbeetle.TransferBatch;
import com.tigerbeetle.TransferFlags;
import com.tigerbeetle.UInt128;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.LongAdder;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Wallet Service trên TigerBeetle 0.17.9 (nguyên mẫu S3b; kế hoạch 5.4). Cùng API với bản PostgreSQL.
 * <ul>
 *   <li>Một ledger mỗi loại tiền; người chơi {@code debits_must_not_exceed_credits}; nhà cái, hũ, bên ngoài được âm.</li>
 *   <li>Hold = chuyển khoản pending có timeout; Settle = post_pending liên kết với chuyển khoản thưởng; Cancel =
 *       void_pending; Credit = chuyển khoản một pha; Spin = chuỗi liên kết (dấu actionId, cược, thưởng, đóng góp hũ).</li>
 *   <li>Bia mộ: chuyển khoản số tiền 0 mang đúng mã của hold ở ledger meta (xem {@link #cancel}).</li>
 *   <li>Gom lô do client TigerBeetle tự làm: nhiều lệnh đồng thời được gộp vào một yêu cầu tới cụm; mỗi luồng ảo chạy
 *       một lệnh theo kiểu chặn.</li>
 * </ul>
 * Khác bản PostgreSQL (không có ở đây): chủ phân vùng có rào (NOT_OWNER), outbox sự kiện số dư, hạn của mã
 * (TX_EXPIRED/ACTION_EXPIRED), số {@code version}/{@code epoch} của số dư. Xem {@code docs/agile/sprints/P0.2-S3b.md}.
 */
public final class TbWalletService implements WalletService {

    private static final Logger LOG = Logger.getLogger(TbWalletService.class.getName());
    private static final long NANOS_PER_MILLI = 1_000_000L;
    private static final long TIMEOUT_MAX_SECONDS = 0xFFFF_FFFFL;
    private static final int MAX_ATTEMPTS = 4;

    /**
     * @param clients        số client (phiên) tới cụm; mỗi client chỉ có một yêu cầu đang bay, các lệnh đồng thời được gom
     * @param readClients    số client riêng cho tra cứu (0 = dùng chung client ghi). Đo trên ổ đĩa dev: thêm client đọc làm chậm đi, xem tài liệu S3b
     * @param returnBalances có đọc số dư người chơi sau lệnh để trả trong kết quả (một lần tra cứu thêm); tắt = 0/0
     * @param currencies     các loại tiền {@link #balances} trả về
     * @param holdCacheMax   số khoản giữ tối đa nhớ trong tiến trình (đầy thì xoá hết); xem {@link #holds}
     */
    public record Config(int clients, int readClients, boolean returnBalances, int[] currencies, int holdCacheMax) {

        public static Config defaults() {
            return new Config(1, 0, true, new int[] {1, 2}, 1_000_000);
        }

        public Config withClients(int n) {
            return new Config(n, readClients, returnBalances, currencies, holdCacheMax);
        }

        public Config withReturnBalances(boolean b) {
            return new Config(clients, readClients, b, currencies, holdCacheMax);
        }

        /** Số client riêng cho tra cứu (đọc), để thông điệp đọc và ghi cùng bay một lúc. */
        public Config withReadClients(int n) {
            return new Config(clients, n, returnBalances, currencies, holdCacheMax);
        }

        /** 0 = tắt bộ nhớ đệm khoản giữ: mọi settle/cancel tra cứu khoản giữ trước. */
        public Config withHoldCacheMax(int n) {
            return new Config(clients, readClients, returnBalances, currencies, n);
        }
    }

    /** Số liệu đếm cho báo cáo đo tải. */
    public static final class Metrics {
        public final LongAdder requests = new LongAdder();
        public final LongAdder transfers = new LongAdder();
        public final LongAdder lookups = new LongAdder();

        @Override
        public String toString() {
            return "requests=" + requests.sum() + " transfers=" + transfers.sum() + " lookups=" + lookups.sum();
        }
    }

    /** Chuyển khoản đọc lại từ sổ. */
    private record Tx(UUID id, UUID debit, UUID credit, long amount, int ledger, int code, int flags, long timestamp,
                      int timeout) {

        boolean pending() {
            return (flags & TransferFlags.PENDING) != 0;
        }

        boolean tombstone() {
            return code == TbIds.CODE_TOMBSTONE;
        }
    }

    private record HoldInfo(UUID player, UUID house, int ledger) {
    }

    private final Client[] clients;
    private final Client[] readers;
    private final Config config;
    private final Clock clock;
    private final Metrics metrics = new Metrics();
    /**
     * Bộ nhớ đệm khoản giữ do chính dịch vụ này tạo: settle/cancel không mang loại tiền hay tài khoản nên phải biết khoản giữ
     * trước. Có sẵn thì bỏ được một vòng tra cứu tới cụm. Chỉ là tối ưu: trượt (khởi động lại, node khác tạo) thì tra
     * cứu như thường; mọi kết quả "lạ" của đường nhanh cũng rơi về đường tra cứu.
     */
    private final java.util.concurrent.ConcurrentHashMap<UUID, HoldInfo> holds =
            new java.util.concurrent.ConcurrentHashMap<>();
    private final ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor();
    private volatile boolean running = true;

    public TbWalletService(String[] addresses, Config config, Clock clock) {
        this.config = config;
        this.clock = clock;
        this.clients = new Client[config.clients()];
        for (int i = 0; i < clients.length; i++) {
            clients[i] = new Client(new byte[UInt128.SIZE], addresses);
        }
        this.readers = new Client[config.readClients()];
        for (int i = 0; i < readers.length; i++) {
            readers[i] = new Client(new byte[UInt128.SIZE], addresses);
        }
    }

    public Metrics metrics() {
        return metrics;
    }

    // ---------------------------------------------------------------------------------------------------------------
    // API

    @Override
    public CompletableFuture<WalletResult> submit(WalletRequest r) {
        WalletStatus invalid = validate(r);
        if (invalid != null) {
            return CompletableFuture.completedFuture(WalletResult.of(invalid));
        }
        if (!running) {
            return CompletableFuture.completedFuture(WalletResult.of(WalletStatus.OUTCOME_UNKNOWN));
        }
        Client client = clients[(int) Math.floorMod(r.userId(), (long) clients.length)];
        try {
            return CompletableFuture.supplyAsync(() -> execute(client, r), threads);
        } catch (RuntimeException e) {
            return CompletableFuture.completedFuture(WalletResult.of(WalletStatus.OUTCOME_UNKNOWN));
        }
    }

    private static WalletStatus validate(WalletRequest r) {
        if (!Uuid7.isV7(r.txId())) {
            return WalletStatus.INVALID;
        }
        return switch (r) {
            case WalletRequest.Hold h -> h.amount() > 0 ? null : WalletStatus.INVALID;
            case WalletRequest.Settle s -> s.payout() >= 0 ? null : WalletStatus.INVALID;
            case WalletRequest.Cancel c -> null;
            case WalletRequest.Credit c -> c.amount() > 0 ? null : WalletStatus.INVALID;
            case WalletRequest.Spin s -> {
                if (s.bet() <= 0 || s.win() < 0 || s.contribution() < 0 || s.contribution() > s.bet()) {
                    yield WalletStatus.INVALID;
                }
                yield s.actionId() != null && !Uuid7.isV7(s.actionId()) ? WalletStatus.INVALID : null;
            }
        };
    }

    private WalletResult execute(Client client, WalletRequest r) {
        try {
            return switch (r) {
                case WalletRequest.Hold h -> hold(client, h);
                case WalletRequest.Settle s -> settle(client, s);
                case WalletRequest.Cancel c -> cancel(client, c);
                case WalletRequest.Credit c -> credit(client, c);
                case WalletRequest.Spin s -> s.jackpot() ? WalletResult.of(WalletStatus.INVALID) : spin(client, s);
            };
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return WalletResult.of(WalletStatus.OUTCOME_UNKNOWN);
        } catch (UnexpectedStatus e) {
            LOG.log(Level.WARNING, "unexpected TigerBeetle status for " + r.txId(), e);
            return WalletResult.of(WalletStatus.INVALID);
        } catch (RuntimeException e) {
            // Client đóng/bị đẩy khỏi cụm/thông điệp quá lớn: không biết lệnh đã commit hay chưa; gửi lại cùng mã.
            if (running) {
                LOG.log(Level.FINE, "request outcome unknown " + r.txId(), e);
            }
            return WalletResult.of(WalletStatus.OUTCOME_UNKNOWN);
        }
    }

    @Override
    public CompletableFuture<List<Balance>> balances(long userId) {
        Client client = clients[(int) Math.floorMod(userId, (long) clients.length)];
        return CompletableFuture.supplyAsync(() -> {
            try {
                int[] cur = config.currencies();
                IdBatch ids = new IdBatch(cur.length);
                for (int c : cur) {
                    ids.add(TbIds.bytes(AccountIds.player(userId, c)));
                }
                metrics.lookups.increment();
                AccountBatch found = reader(client).lookupAccounts(ids);
                List<Balance> out = new ArrayList<>();
                while (found.next()) {
                    long held = found.getDebitsPending(UInt128.LeastSignificant);
                    long available = found.getCreditsPosted(UInt128.LeastSignificant)
                            - found.getDebitsPosted(UInt128.LeastSignificant) - held;
                    out.add(new Balance(found.getLedger(), available, held, 0, 0));
                }
                out.sort((a, b) -> Integer.compare(a.currency(), b.currency()));
                return out;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(e);
            }
        }, threads);
    }

    // ---------------------------------------------------------------------------------------------------------------
    // Hold

    private WalletResult hold(Client client, WalletRequest.Hold h) throws InterruptedException {
        UUID player = AccountIds.player(h.userId(), h.currency());
        UUID house = AccountIds.house(h.game(), h.currency());
        // timeout tính bằng giây, từ lúc cụm commit hold. Lệnh gửi lại có thể mang expiresAt khác (PostgreSQL không so
        // hạn), nên chênh timeout không được coi là "khác nội dung" (xem classifyExistingHold).
        long seconds = Math.ceilDiv(h.expiresAtMillis() - clock.millis(), 1000L);
        int timeout = (int) Math.max(1L, Math.min(TIMEOUT_MAX_SECONDS, seconds));
        TransferBatch b = new TransferBatch(1);
        put(b, h.txId(), player, house, h.amount(), h.currency(), TbIds.CODE_HOLD, TransferFlags.PENDING, h.txId());
        b.setTimeout(timeout);
        CreateTransferStatus st = createOne(client, b);
        return switch (st) {
            case Created -> {
                remember(h.txId(), new HoldInfo(player, house, h.currency()));
                yield reply(client, WalletStatus.OK, TxState.PENDING, player);
            }
            case ExceedsCredits -> reply(client, WalletStatus.INSUFFICIENT_FUNDS, TxState.REJECTED, player);
            case IdAlreadyFailed -> reply(client, WalletStatus.DUPLICATE, TxState.REJECTED, player);
            case DebitAccountNotFound, CreditAccountNotFound -> WalletResult.of(WalletStatus.NO_ACCOUNT);
            default -> {
                if (!isExists(st)) {
                    throw new UnexpectedStatus(st);
                }
                yield classifyExistingHold(client, h, player, house);
            }
        };
    }

    private WalletResult classifyExistingHold(Client client, WalletRequest.Hold h, UUID player, UUID house)
            throws InterruptedException {
        Tx t = lookup(client, h.txId()).get(h.txId());
        if (t == null) {
            return WalletResult.of(WalletStatus.OUTCOME_UNKNOWN);
        }
        if (t.tombstone()) {
            return reply(client, WalletStatus.DUPLICATE, TxState.CANCELLED, player);
        }
        if (!t.pending() || !t.debit().equals(player) || !t.credit().equals(house) || t.amount() != h.amount()
                || t.ledger() != h.currency()) {
            return reply(client, WalletStatus.MISMATCH, null, player);
        }
        return reply(client, WalletStatus.DUPLICATE, holdState(client, t), player);
    }

    /** Trạng thái hiện tại của một khoản giữ đã tồn tại: đã chốt, đã huỷ, hết hạn hay còn giữ. */
    private TxState holdState(Client client, Tx hold) throws InterruptedException {
        Map<UUID, Tx> m = lookup(client, Uuid7.derive(hold.id(), "post"), Uuid7.derive(hold.id(), "void"));
        if (m.containsKey(Uuid7.derive(hold.id(), "post"))) {
            return TxState.POSTED;
        }
        if (m.containsKey(Uuid7.derive(hold.id(), "void"))) {
            return TxState.VOIDED;
        }
        long expiresAtNanos = hold.timestamp() + hold.timeout() * 1_000_000_000L;
        return hold.timeout() > 0 && expiresAtNanos <= clock.millis() * NANOS_PER_MILLI ? TxState.EXPIRED
                : TxState.PENDING;
    }

    // ---------------------------------------------------------------------------------------------------------------
    // Settle

    private WalletResult settle(Client client, WalletRequest.Settle s) throws InterruptedException {
        UUID tx = s.txId();
        UUID postId = Uuid7.derive(tx, "post");
        UUID winId = Uuid7.derive(tx, "win");
        UUID voidId = Uuid7.derive(tx, "void");
        HoldInfo known = holds.get(tx);
        if (known != null) {
            WalletResult fast = settleKnown(client, s, known, postId, winId);
            if (fast != null) {
                holds.remove(tx);
                return fast;
            }
        }
        for (int attempt = 0; attempt < MAX_ATTEMPTS; attempt++) {
            // Một lần tra cứu cho cả bốn mã: khoản giữ (cho biết tài khoản, loại tiền) và các chuyển khoản dẫn xuất.
            Map<UUID, Tx> m = lookup(client, tx, postId, voidId, winId);
            Tx hold = m.get(tx);
            if (hold == null) {
                return WalletResult.of(WalletStatus.NOT_FOUND);
            }
            if (hold.tombstone()) {
                return new WalletResult(WalletStatus.NOT_PENDING, TxState.CANCELLED, 0, 0, 0);
            }
            if (!hold.pending() || hold.code() != TbIds.CODE_HOLD) {
                return WalletResult.of(WalletStatus.NOT_FOUND);
            }
            UUID player = hold.debit();
            if (m.containsKey(postId)) {
                Tx win = m.get(winId);
                boolean same = s.payout() > 0 ? win != null && win.amount() == s.payout() : win == null;
                return reply(client, same ? WalletStatus.DUPLICATE : WalletStatus.MISMATCH, TxState.POSTED, player);
            }
            if (m.containsKey(voidId)) {
                return reply(client, WalletStatus.NOT_PENDING, TxState.VOIDED, player);
            }
            boolean pays = s.payout() > 0;
            TransferBatch b = new TransferBatch(pays ? 2 : 1);
            b.add();
            setId(b, postId);
            b.setPendingId(tx.getLeastSignificantBits(), tx.getMostSignificantBits());
            b.setAmount(-1L, -1L); // AMOUNT_MAX: chốt đủ số tiền đang giữ
            b.setFlags(TransferFlags.POST_PENDING_TRANSFER | (pays ? TransferFlags.LINKED : 0));
            b.setUserData128(tx.getLeastSignificantBits(), tx.getMostSignificantBits());
            if (pays) {
                put(b, winId, hold.credit(), player, s.payout(), hold.ledger(), TbIds.CODE_WIN, TransferFlags.NONE, tx);
            }
            CreateTransferStatus[] st = createAll(client, b);
            CreateTransferStatus bad = firstFailure(st);
            if (bad == null) {
                return reply(client, WalletStatus.OK, TxState.POSTED, player);
            }
            switch (bad) {
                case PendingTransferExpired -> {
                    return reply(client, WalletStatus.NOT_PENDING, TxState.EXPIRED, player);
                }
                case PendingTransferAlreadyVoided -> {
                    return reply(client, WalletStatus.NOT_PENDING, TxState.VOIDED, player);
                }
                default -> {
                    if (!isExists(bad) && bad != CreateTransferStatus.PendingTransferAlreadyPosted) {
                        throw new UnexpectedStatus(bad);
                    }
                    // Một lệnh settle khác đã chốt trước: đọc lại để phân biệt trùng và khác nội dung.
                }
            }
        }
        return WalletResult.of(WalletStatus.OUTCOME_UNKNOWN);
    }

    /** Đường nhanh: biết khoản giữ nên gửi thẳng post (+ thưởng). Trả null nếu kết quả cần đường tra cứu. */
    private WalletResult settleKnown(Client client, WalletRequest.Settle s, HoldInfo known, UUID postId, UUID winId)
            throws InterruptedException {
        UUID tx = s.txId();
        boolean pays = s.payout() > 0;
        TransferBatch b = new TransferBatch(pays ? 2 : 1);
        b.add();
        setId(b, postId);
        b.setPendingId(tx.getLeastSignificantBits(), tx.getMostSignificantBits());
        b.setAmount(-1L, -1L);
        b.setFlags(TransferFlags.POST_PENDING_TRANSFER | (pays ? TransferFlags.LINKED : 0));
        b.setUserData128(tx.getLeastSignificantBits(), tx.getMostSignificantBits());
        if (pays) {
            put(b, winId, known.house(), known.player(), s.payout(), known.ledger(), TbIds.CODE_WIN,
                    TransferFlags.NONE, tx);
        }
        CreateTransferStatus bad = firstFailure(createAll(client, b));
        if (bad == null) {
            return reply(client, WalletStatus.OK, TxState.POSTED, known.player());
        }
        return switch (bad) {
            case PendingTransferExpired -> reply(client, WalletStatus.NOT_PENDING, TxState.EXPIRED, known.player());
            case PendingTransferAlreadyVoided -> reply(client, WalletStatus.NOT_PENDING, TxState.VOIDED, known.player());
            default -> null; // đã chốt/trùng/không thấy: đường tra cứu phân loại
        };
    }

    private void remember(UUID tx, HoldInfo info) {
        if (config.holdCacheMax() <= 0) {
            return;
        }
        if (holds.size() >= config.holdCacheMax()) {
            holds.clear();
        }
        holds.put(tx, info);
    }

    // ---------------------------------------------------------------------------------------------------------------
    // Cancel (ADR-0008: một ý nghĩa)

    /**
     * Huỷ theo mã gốc. Đang giữ → void_pending (VOIDED); chưa từng tới → bia mộ (CANCELLED): chuyển khoản số tiền 0 mang
     * chính mã của hold ở ledger meta. TigerBeetle chỉ cho một chuyển khoản mỗi mã, nên hold đến muộn (mã trùng) nhận
     * "exists with different ..." và được dịch thành {@code DUPLICATE + CANCELLED}; tombstone đến trước hold đến, hoặc
     * hold đến trước tombstone (khi đó tombstone nhận "exists" và cancel chạy lại void), không có thứ tự thứ ba.
     * Hold bị từ chối trước đó (mã đã "failed") làm tombstone nhận {@code id_already_failed}: DUPLICATE + REJECTED.
     */
    private WalletResult cancel(Client client, WalletRequest.Cancel c) throws InterruptedException {
        UUID tx = c.txId();
        UUID postId = Uuid7.derive(tx, "post");
        UUID voidId = Uuid7.derive(tx, "void");
        HoldInfo known = holds.get(tx);
        if (known != null) {
            TransferBatch b = new TransferBatch(1);
            b.add();
            setId(b, voidId);
            b.setPendingId(tx.getLeastSignificantBits(), tx.getMostSignificantBits());
            b.setFlags(TransferFlags.VOID_PENDING_TRANSFER);
            b.setUserData128(tx.getLeastSignificantBits(), tx.getMostSignificantBits());
            if (createOne(client, b) == CreateTransferStatus.Created) {
                holds.remove(tx);
                return reply(client, WalletStatus.OK, TxState.VOIDED, known.player());
            }
            // Mọi kết quả khác (đã chốt, hết hạn, trùng): đường tra cứu phân loại.
        }
        for (int attempt = 0; attempt < MAX_ATTEMPTS; attempt++) {
            Map<UUID, Tx> m = lookup(client, tx, postId, voidId);
            Tx hold = m.get(tx);
            if (hold == null) {
                TransferBatch b = new TransferBatch(1);
                put(b, tx, TbIds.META_DEBIT_ACCOUNT, TbIds.META_CREDIT_ACCOUNT, 0, TbIds.META_LEDGER,
                        TbIds.CODE_TOMBSTONE, TransferFlags.NONE, tx);
                CreateTransferStatus st = createOne(client, b);
                switch (st) {
                    case Created -> {
                        return new WalletResult(WalletStatus.OK, TxState.CANCELLED, 0, 0, 0);
                    }
                    case IdAlreadyFailed -> {
                        return new WalletResult(WalletStatus.DUPLICATE, TxState.REJECTED, 0, 0, 0);
                    }
                    default -> {
                        if (!isExists(st)) {
                            throw new UnexpectedStatus(st);
                        }
                        // Bia mộ đã có (cancel khác tới trước) hoặc hold vừa tới: đọc lại để biết.
                    }
                }
                continue;
            }
            if (hold.tombstone()) {
                return new WalletResult(WalletStatus.DUPLICATE, TxState.CANCELLED, 0, 0, 0);
            }
            if (!hold.pending() || hold.code() != TbIds.CODE_HOLD) {
                return new WalletResult(WalletStatus.ALREADY_POSTED, TxState.COMMITTED, 0, 0, 0);
            }
            UUID player = hold.debit();
            if (m.containsKey(postId)) {
                return reply(client, WalletStatus.ALREADY_POSTED, TxState.POSTED, player);
            }
            if (m.containsKey(voidId)) {
                return reply(client, WalletStatus.DUPLICATE, TxState.VOIDED, player);
            }
            TransferBatch b = new TransferBatch(1);
            b.add();
            setId(b, voidId);
            b.setPendingId(tx.getLeastSignificantBits(), tx.getMostSignificantBits());
            b.setFlags(TransferFlags.VOID_PENDING_TRANSFER);
            b.setUserData128(tx.getLeastSignificantBits(), tx.getMostSignificantBits());
            CreateTransferStatus st = createOne(client, b);
            switch (st) {
                case Created -> {
                    return reply(client, WalletStatus.OK, TxState.VOIDED, player);
                }
                case PendingTransferExpired -> {
                    return reply(client, WalletStatus.DUPLICATE, TxState.EXPIRED, player);
                }
                case PendingTransferAlreadyPosted -> {
                    return reply(client, WalletStatus.ALREADY_POSTED, TxState.POSTED, player);
                }
                case PendingTransferAlreadyVoided -> {
                    return reply(client, WalletStatus.DUPLICATE, TxState.VOIDED, player);
                }
                default -> {
                    if (!isExists(st)) {
                        throw new UnexpectedStatus(st);
                    }
                }
            }
        }
        return WalletResult.of(WalletStatus.OUTCOME_UNKNOWN);
    }

    // ---------------------------------------------------------------------------------------------------------------
    // Credit

    private WalletResult credit(Client client, WalletRequest.Credit c) throws InterruptedException {
        UUID player = AccountIds.player(c.userId(), c.currency());
        TransferBatch b = new TransferBatch(1);
        put(b, c.txId(), c.fromAccount(), player, c.amount(), c.currency(), TbIds.CODE_CREDIT, TransferFlags.NONE,
                c.txId());
        CreateTransferStatus st = createOne(client, b);
        return switch (st) {
            case Created -> reply(client, WalletStatus.OK, TxState.COMMITTED, player);
            case Exists -> reply(client, WalletStatus.DUPLICATE, TxState.COMMITTED, player);
            case ExceedsCredits -> reply(client, WalletStatus.INSUFFICIENT_FUNDS, TxState.REJECTED, player);
            case IdAlreadyFailed -> reply(client, WalletStatus.DUPLICATE, TxState.REJECTED, player);
            case DebitAccountNotFound, CreditAccountNotFound -> WalletResult.of(WalletStatus.NO_ACCOUNT);
            default -> {
                if (!isExists(st)) {
                    throw new UnexpectedStatus(st);
                }
                yield classifyExistingOther(client, c.txId(), player);
            }
        };
    }

    /** Mã đã dùng nhưng khác nội dung: bia mộ thì CANCELLED, còn lại MISMATCH. */
    private WalletResult classifyExistingOther(Client client, UUID tx, UUID player) throws InterruptedException {
        Tx t = lookup(client, tx).get(tx);
        if (t != null && t.tombstone()) {
            return reply(client, WalletStatus.DUPLICATE, TxState.CANCELLED, player);
        }
        return reply(client, WalletStatus.MISMATCH, null, player);
    }

    // ---------------------------------------------------------------------------------------------------------------
    // Spin

    private enum Role { ACTION, BET, WIN, POT }

    private WalletResult spin(Client client, WalletRequest.Spin s) throws InterruptedException {
        UUID player = AccountIds.player(s.userId(), s.currency());
        UUID house = AccountIds.house(s.game(), s.currency());
        UUID tx = s.txId();
        boolean hasAction = s.actionId() != null;
        boolean hasWin = s.win() > 0;
        boolean hasPot = s.contribution() > 0;
        long hash = hash(s);
        int n = 1 + (hasAction ? 1 : 0) + (hasWin ? 1 : 0) + (hasPot ? 1 : 0);
        Role[] roles = new Role[n];
        TransferBatch b = new TransferBatch(n);
        int i = 0;
        if (hasAction) {
            // Dấu actionId: chuyển khoản số tiền 0, mã = actionId; mang mã chuyển khoản và băm nội dung để nhận ra "cùng
            // actionId, khác nội dung". Cùng chuỗi liên kết với cược nên chỉ tồn tại nếu cược commit.
            put(b, s.actionId(), TbIds.META_DEBIT_ACCOUNT, TbIds.META_CREDIT_ACCOUNT, 0, TbIds.META_LEDGER,
                    TbIds.CODE_ACTION, TransferFlags.LINKED, tx);
            b.setUserData64(hash);
            roles[i++] = Role.ACTION;
        }
        put(b, tx, player, house, s.bet(), s.currency(), TbIds.CODE_SPIN,
                hasWin || hasPot ? TransferFlags.LINKED : TransferFlags.NONE, tx);
        b.setUserData64(hash);
        roles[i++] = Role.BET;
        if (hasWin) {
            put(b, Uuid7.derive(tx, "win"), house, player, s.win(), s.currency(), TbIds.CODE_WIN,
                    hasPot ? TransferFlags.LINKED : TransferFlags.NONE, tx);
            roles[i++] = Role.WIN;
        }
        if (hasPot) {
            put(b, Uuid7.derive(tx, "pot"), house, AccountIds.jackpot(s.pot(), s.currency()), s.contribution(),
                    s.currency(), TbIds.CODE_POT, TransferFlags.NONE, tx);
            roles[i] = Role.POT;
        }
        CreateTransferStatus[] st = createAll(client, b);
        int badAt = -1;
        for (int k = 0; k < st.length; k++) {
            if (st[k] != CreateTransferStatus.Created && st[k] != CreateTransferStatus.LinkedEventFailed) {
                badAt = k;
                break;
            }
        }
        if (badAt < 0) {
            for (CreateTransferStatus x : st) {
                if (x != CreateTransferStatus.Created) {
                    throw new UnexpectedStatus(x);
                }
            }
            return reply(client, WalletStatus.OK, TxState.COMMITTED, player);
        }
        CreateTransferStatus bad = st[badAt];
        Role role = roles[badAt];
        switch (bad) {
            case ExceedsCredits -> {
                return reply(client, WalletStatus.INSUFFICIENT_FUNDS, TxState.REJECTED, player);
            }
            case IdAlreadyFailed -> {
                return reply(client, WalletStatus.DUPLICATE, TxState.REJECTED, player);
            }
            case DebitAccountNotFound, CreditAccountNotFound -> {
                return WalletResult.of(WalletStatus.NO_ACCOUNT);
            }
            case Exists -> {
                // Dấu actionId hoặc cược đã có với đúng nội dung (kể cả băm): chuỗi là nguyên tử nên lượt đã commit.
                return reply(client, WalletStatus.DUPLICATE, TxState.COMMITTED, player);
            }
            default -> {
                if (!isExists(bad)) {
                    throw new UnexpectedStatus(bad);
                }
                if (role == Role.ACTION) {
                    return reply(client, WalletStatus.MISMATCH, null, player);
                }
                return classifyExistingOther(client, tx, player);
            }
        }
    }

    private static long hash(WalletRequest.Spin s) {
        long h = 0x9E3779B97F4A7C15L;
        for (long v : new long[] {s.userId(), s.currency(), s.game(), s.pot(), s.bet(), s.win(), s.contribution()}) {
            h = (h ^ v) * 0xBF58476D1CE4E5B9L;
            h ^= h >>> 31;
        }
        return h;
    }

    // ---------------------------------------------------------------------------------------------------------------
    // Hạ tầng

    /** Client đọc đi cùng client ghi (cùng chỉ số), để mỗi người chơi cố định một cặp. */
    private Client reader(Client writer) {
        for (int i = 0; i < clients.length && readers.length > 0; i++) {
            if (clients[i] == writer) {
                return readers[i % readers.length];
            }
        }
        return readers.length > 0 ? readers[0] : writer;
    }

    private static void setId(TransferBatch b, UUID id) {
        b.setId(id.getLeastSignificantBits(), id.getMostSignificantBits());
    }

    /** Thêm một chuyển khoản vào lô; {@code userData128} là mã của lệnh để tra ngược từ sổ. */
    private static void put(TransferBatch b, UUID id, UUID debit, UUID credit, long amount, int ledger, int code,
                            int flags, UUID tx) {
        b.add();
        setId(b, id);
        b.setDebitAccountId(debit.getLeastSignificantBits(), debit.getMostSignificantBits());
        b.setCreditAccountId(credit.getLeastSignificantBits(), credit.getMostSignificantBits());
        b.setAmount(amount, 0);
        b.setLedger(ledger);
        b.setCode(code);
        b.setFlags(flags);
        b.setUserData128(tx.getLeastSignificantBits(), tx.getMostSignificantBits());
    }

    private CreateTransferStatus createOne(Client client, TransferBatch b) throws InterruptedException {
        return createAll(client, b)[0];
    }

    private CreateTransferStatus[] createAll(Client client, TransferBatch b) throws InterruptedException {
        metrics.requests.increment();
        metrics.transfers.add(b.getLength());
        CreateTransferResultBatch r = client.createTransfers(b);
        CreateTransferStatus[] out = new CreateTransferStatus[b.getLength()];
        int i = 0;
        while (r.next() && i < out.length) {
            out[i++] = r.getStatus();
        }
        if (i != out.length) {
            throw new IllegalStateException("result count " + i + " != events " + out.length);
        }
        return out;
    }

    /** Kết quả lỗi đầu tiên của chuỗi (các sự kiện khác chỉ là LinkedEventFailed), hoặc null nếu cả chuỗi thành công. */
    private static CreateTransferStatus firstFailure(CreateTransferStatus[] st) {
        for (CreateTransferStatus x : st) {
            if (x != CreateTransferStatus.Created && x != CreateTransferStatus.LinkedEventFailed) {
                return x;
            }
        }
        for (CreateTransferStatus x : st) {
            if (x != CreateTransferStatus.Created) {
                throw new UnexpectedStatus(x);
            }
        }
        return null;
    }

    private static boolean isExists(CreateTransferStatus s) {
        return s.name().startsWith("Exists");
    }

    private Map<UUID, Tx> lookup(Client client, UUID... ids) throws InterruptedException {
        IdBatch b = new IdBatch(ids.length);
        for (UUID id : ids) {
            b.add(TbIds.bytes(id));
        }
        metrics.lookups.increment();
        TransferBatch found = reader(client).lookupTransfers(b);
        Map<UUID, Tx> out = new HashMap<>();
        while (found.next()) {
            UUID id = TbIds.uuid(found.getId(UInt128.LeastSignificant), found.getId(UInt128.MostSignificant));
            out.put(id, new Tx(id,
                    TbIds.uuid(found.getDebitAccountId(UInt128.LeastSignificant),
                            found.getDebitAccountId(UInt128.MostSignificant)),
                    TbIds.uuid(found.getCreditAccountId(UInt128.LeastSignificant),
                            found.getCreditAccountId(UInt128.MostSignificant)),
                    found.getAmount(UInt128.LeastSignificant), found.getLedger(), found.getCode(), found.getFlags(),
                    found.getTimestamp(), found.getTimeout()));
        }
        return out;
    }

    /** Kết quả kèm số dư hiện tại của người chơi (một lần tra cứu thêm), nếu bật. */
    private WalletResult reply(Client client, WalletStatus status, TxState state, UUID player)
            throws InterruptedException {
        if (!config.returnBalances()) {
            return new WalletResult(status, state, 0, 0, 0);
        }
        IdBatch b = new IdBatch(1);
        b.add(TbIds.bytes(player));
        metrics.lookups.increment();
        AccountBatch a = reader(client).lookupAccounts(b);
        if (!a.next()) {
            return new WalletResult(status, state, 0, 0, 0);
        }
        long held = a.getDebitsPending(UInt128.LeastSignificant);
        long available = a.getCreditsPosted(UInt128.LeastSignificant) - a.getDebitsPosted(UInt128.LeastSignificant)
                - held;
        return new WalletResult(status, state, available, held, 0);
    }

    /** Trạng thái TigerBeetle không lường trước (lỗi lập trình hoặc cấu hình). */
    private static final class UnexpectedStatus extends RuntimeException {
        private static final long serialVersionUID = 1L;

        UnexpectedStatus(CreateTransferStatus status) {
            super(status.name());
        }
    }

    @Override
    public void close() {
        running = false;
        threads.shutdown();
        try {
            if (!threads.awaitTermination(10, TimeUnit.SECONDS)) {
                threads.shutdownNow();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        closeClients();
    }

    /** Giả lập tiến trình client chết: đóng ngay mọi client, lệnh đang bay trả OUTCOME_UNKNOWN. */
    public void crash() {
        running = false;
        closeClients();
        threads.shutdownNow();
    }

    private void closeClients() {
        List<Client> all = new ArrayList<>(List.of(clients));
        all.addAll(List.of(readers));
        for (Client c : all) {
            try {
                c.close();
            } catch (RuntimeException e) {
                LOG.log(Level.FINE, "close client", e);
            }
        }
    }
}
