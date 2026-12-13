package bzn.runtime;

import static bzn.runtime.HostRig.bet;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import bzn.cluster.room.BetIntent;
import bzn.cluster.room.BetLedger;
import bzn.cluster.room.BetRoomCodec;
import bzn.cluster.room.RoomHost;
import bzn.cluster.room.RoomHost.BetReply;
import bzn.cluster.room.RoomHost.BetStatus;
import bzn.cluster.room.RoomHost.Phase;
import bzn.cluster.room.RoomHost.PlaceBet;
import bzn.core.id.Uuid7Generator;
import bzn.journal.JdbcJournalStore;
import bzn.journal.JournalSchema;
import bzn.journal.JournalStore;
import bzn.journal.ReceiptStore.Key;
import bzn.journal.RoomHead;
import bzn.journal.StoredReceipt;
import bzn.testkit.containers.BznContainers;
import bzn.testkit.wallet.FakeWalletBook;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * T-S1-1..5 trên PostgreSQL 18.7 với RoomHost và JdbcRoomIo thật: chủ cũ A và chủ mới B cùng tồn tại; ví giả dùng
 * chung (đặt ở "ô khác", không biết thế hệ của phòng).
 */
class OwnershipPostgresTest {

    private static final PostgreSQLContainer PG = BznContainers.postgres();
    private static PGSimpleDataSource ds;
    private static JournalStore store;

    private final List<Throwable> errors = new CopyOnWriteArrayList<>();
    private final TestWallet wallet = new TestWallet();

    @BeforeAll
    static void start() {
        PG.start();
        ds = dataSource(null);
        JournalSchema.migrate(ds);
        store = new JdbcJournalStore(ds);
    }

    @AfterAll
    static void stop() {
        PG.stop();
    }

    @AfterEach
    void noActorErrors() {
        assertThat(errors).isEmpty();
    }

    static PGSimpleDataSource dataSource(String options) {
        PGSimpleDataSource d = new PGSimpleDataSource();
        d.setUrl(PG.getJdbcUrl());
        d.setUser(PG.getUsername());
        d.setPassword(PG.getPassword());
        if (options != null) {
            d.setOptions(options);
        }
        return d;
    }

    private HostRig serving(String node, long room, long seen, TestWallet.Port port) {
        return serving(node, room, seen, port, store);
    }

    private HostRig serving(String node, long room, long seen, TestWallet.Port port, JournalStore s) {
        HostRig h = new HostRig(node, room, s, port, errors);
        h.claim(seen);
        h.awaitPhase(Phase.SERVING);
        return h;
    }

    private static BetReply held(HostRig h, PlaceBet cmd) {
        BetReply r = (BetReply) h.place(cmd);
        assertThat(r.status()).isEqualTo(BetStatus.HELD);
        return r;
    }

    record Row(long seq, long epoch, short kind, UUID recordId, String day, byte[] payload) {
    }

    private static List<Row> journal(long room) {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT seq, owner_epoch, kind, record_id, day::text, payload "
                     + "FROM room_journal WHERE room_id = ? ORDER BY seq")) {
            ps.setLong(1, room);
            List<Row> out = new ArrayList<>();
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(new Row(rs.getLong(1), rs.getLong(2), rs.getShort(3), rs.getObject(4, UUID.class),
                            rs.getString(5), rs.getBytes(6)));
                }
            }
            return out;
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void assertContinuous(List<Row> rows) {
        for (int i = 0; i < rows.size(); i++) {
            assertThat(rows.get(i).seq()).isEqualTo(i + 1);
        }
        assertThat(rows.stream().map(Row::recordId).distinct().count()).isEqualTo(rows.size());
        for (int i = 1; i < rows.size(); i++) {
            assertThat(rows.get(i).epoch()).isGreaterThanOrEqualTo(rows.get(i - 1).epoch());
        }
    }

    private static Map<UUID, BetLedger.Status> statuses(HostRig h) {
        return h.call(host -> {
            Map<UUID, BetLedger.Status> m = new TreeMap<>();
            host.ledger().bets().forEach(b -> m.put(b.intent().transferId(), b.status()));
            return m;
        });
    }

    private static long outcomesFor(long room, short kind, UUID transferId) {
        return journal(room).stream().filter(r -> r.kind() == kind)
                .filter(r -> BetRoomCodec.readTransferId(r.payload()).equals(transferId)).count();
    }

    /** Nạp trực tiếp nhật ký cũ, không bật bộ lưu biên nhận trong lúc tạo dữ liệu đầu vào. */
    private static void seedReceipts(long room, int rounds, PlaceBet first, UUID firstTransfer, UUID live)
            throws SQLException {
        store.createRoom(room);
        assertThat(store.fence(room, "seed", 0)).hasValue(1);
        var ids = Uuid7Generator.system();
        var source = dataSource(null);
        source.setReWriteBatchedInserts(true);
        try (var c = source.getConnection();
             var insert = c.prepareStatement("INSERT INTO room_journal(day,room_id,seq,owner_epoch,kind,record_id,payload)"
                     + " VALUES (bzn_utc_today(),?,?,1,?,?,?)");
             var update = c.prepareStatement("UPDATE room_head SET last_seq=? WHERE room_id=? AND owner_epoch=1")) {
            c.setAutoCommit(false);
            int seq = 0;
            for (int i = 1; i <= rounds; i++) {
                UUID action = i == 1 ? first.actionId() : ids.next();
                UUID transfer = i == 1 ? firstTransfer : i == 2 ? live : ids.next();
                var intent = new BetIntent(transfer, action, i, 21, 1, 10);
                for (var event : List.of(BetRoomCodec.intent(ids.next(), intent),
                        i == 2 ? BetRoomCodec.held(ids.next(), transfer) : BetRoomCodec.rejected(ids.next(), transfer),
                        BetRoomCodec.locked(ids.next(), i), BetRoomCodec.opened(ids.next(), i + 1))) {
                    insert.setLong(1, room);
                    insert.setInt(2, ++seq);
                    insert.setShort(3, event.kind());
                    insert.setObject(4, event.recordId());
                    insert.setBytes(5, event.payload());
                    insert.addBatch();
                    if (seq % 512 == 0) {
                        insert.executeBatch();
                    }
                }
            }
            insert.executeBatch();
            update.setInt(1, seq);
            update.setLong(2, room);
            assertThat(update.executeUpdate()).isEqualTo(1);
            c.commit();
        }
    }

    @Test
    void receiptsRecoverColdAndCompactedHistoryAcrossOwners() throws SQLException {
        var ids = Uuid7Generator.system();
        for (int rounds : List.of(1_000, 10_000)) {
            long room = 70_000L + rounds;
            long seq = rounds * 4L;
            var first = new PlaceBet(ids.next(), 1, 21, 1, 10);
            var transfer = ids.next();
            var live = ids.next();
            seedReceipts(room, rounds, first, transfer, live);
            long start = System.nanoTime();
            var a = serving("receipt-a", room, 1, wallet.port("receipt-a"));
            Await.until(Duration.ofSeconds(10), () -> store.latestSnapshot(room, seq).isPresent(), "ảnh rút gọn");
            long coldMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
            var image = store.latestSnapshot(room, seq).orElseThrow();
            assertThat(image.seq()).isEqualTo(seq);
            assertThat(image.state()[0]).isEqualTo((byte) 5);
            assertThat(image.state().length).isLessThan(12_000);
            int retained = a.call(h -> h.ledger().bets().size());
            assertThat(retained).isLessThanOrEqualTo(64);
            start = System.nanoTime();
            var b = serving("receipt-b", room, 2, wallet.port("receipt-b"));
            assertThat(b.place(first)).isEqualTo(new BetReply(first.actionId(), BetStatus.REJECTED, transfer, 1));
            long compactMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
            assertThat(statuses(b)).containsEntry(live, BetLedger.Status.HELD).doesNotContainKey(transfer);
            assertThat(b.place(new PlaceBet(first.actionId(), rounds + 1, 22, 1, 10)))
                    .isEqualTo(new BetReply(first.actionId(), BetStatus.MISMATCH, null, rounds + 1));
            assertThat(wallet.holdEffects()).isZero();
            assertThat(store.head(room).orElseThrow().lastSeq()).isEqualTo(seq);
            System.out.printf("E3 PG rounds=%d coldMs=%d compactReplayMs=%d bytes=%d%n",
                    rounds, coldMs, compactMs, image.state().length);
            assertThat(coldMs).isLessThan(10_000);
            assertThat(compactMs).isLessThan(10_000);

            var receipts = store.receipts();
            var key = new Key(first.actionId(), false);
            var byTransfer = new Key(transfer, true);
            var found = receipts.find(room, List.of(key, byTransfer));
            var row = found.get(key);
            assertThat(row).isNotNull().isEqualTo(found.get(byTransfer));
            assertThat(receipts.find(room + 1, List.of(key))).isEmpty();
            assertThat(receipts.archive(room, "receipt-a", 2, seq, List.of(row))).isFalse();
            assertThat(receipts.archive(room, "receipt-b", 3, seq, List.of(row))).isTrue();
            var next = new StoredReceipt(ids.next(), 21, ids.next(), row.kind(), 2, row.inputHash(), row.reply());
            var mismatch = new StoredReceipt(row.actionId(), 21, transfer, row.kind(), row.intentSeq(),
                    new byte[32], row.reply());
            assertThatThrownBy(() -> receipts.archive(room, "receipt-b", 3, seq, List.of(next, mismatch)))
                    .isInstanceOf(IllegalStateException.class);
            assertThat(receipts.find(room, List.of(new Key(next.actionId(), false)))).isEmpty();
        }
    }

    @Test
    void ts1_1_oldOwnerStillWritesBeforeTheFenceAndTheNewOwnerSeesEverything() {
        long room = 101;
        store.renewNode("A", "c1", 60_000);
        HostRig a = serving("A", room, 0, wallet.port("A"));
        assertThat(a.call(RoomHost::epoch)).isEqualTo(1);
        for (int i = 0; i < 3; i++) {
            held(a, bet(1, 1 + i, 100));
        }
        store.renewNode("B", "c1", 60_000); // B sống và có lease, nhưng CHƯA rào
        assertThat(store.head(room)).hasValueSatisfying(h -> {
            assertThat(h.ownerNode()).isEqualTo("A");
            assertThat(h.ownerEpoch()).isEqualTo(1);
        });
        for (int i = 0; i < 2; i++) {
            held(a, bet(1, 4 + i, 100)); // chủ cũ vẫn ghi được: quyền ghi là room_head, không phải lease
        }
        Map<UUID, BetLedger.Status> atA = statuses(a);

        HostRig b = serving("B", room, 1, wallet.port("B"));
        assertThat(b.call(RoomHost::epoch)).isEqualTo(2);
        assertThat(statuses(b)).isEqualTo(atA).hasSize(5);
        assertThat(atA.values()).containsOnly(BetLedger.Status.HELD);
        List<Row> rows = journal(room);
        assertContinuous(rows);
        assertThat(rows).hasSize(10).allMatch(r -> r.epoch() == 1);
        assertThat(wallet.holdEffects()).isEqualTo(5);
    }

    @Test
    void ts1_2_afterTheFenceEveryWriteOfTheOldOwnerIsRejectedAndItStops() {
        long room = 102;
        HostRig a = serving("A", room, 0, wallet.port("A"));
        held(a, bet(1, 1, 50));
        held(a, bet(1, 2, 50));
        long lastSeq = store.head(room).orElseThrow().lastSeq();

        HostRig b = serving("B", room, 1, wallet.port("B")); // rào + phục hồi, chưa xử lý lệnh nghiệp vụ nào
        assertThat(b.call(RoomHost::epoch)).isEqualTo(2);

        BetReply r = (BetReply) a.place(bet(1, 3, 50));
        assertThat(r.status()).isEqualTo(BetStatus.MOVED);
        assertThat(a.phase()).isEqualTo(Phase.STOPPED);
        assertThat(a.stops).containsExactly(Phase.STOPPED);
        assertThat(a.advance().moved()).isTrue();
        // Ghi thẳng bằng thế hệ cũ cũng bị từ chối.
        assertThat(store.append(room, 1, lastSeq, UUID.randomUUID(), (short) 1, new byte[] {1})).isEmpty();
        List<Row> rows = journal(room);
        assertThat(rows).hasSize((int) lastSeq).allMatch(x -> x.epoch() == 1);
        assertThat(store.head(room).orElseThrow().lastSeq()).isEqualTo(lastSeq);
    }

    @Test
    void ts1_3_oldOwnerWalletCallAfterTheFenceHasExactlyOneEffect_continue() {
        long room = 103;
        TestWallet.Port portA = wallet.port("A");
        HostRig a = serving("A", room, 0, portA);
        portA.closeGate();
        PlaceBet x = bet(1, 7, 120);
        var replyA = a.placeAsync(x); // BET_INTENT commit với epoch 1; lệnh hold của A kẹt trên đường tới ví
        await(() -> portA.arrivedAtGate.getCount() == 0, "A's hold on its way to the wallet");

        HostRig b = serving("B", room, 1, wallet.port("B")); // B phục hồi thấy ý định, tiếp tục với cùng transferId
        UUID t = b.call(h -> h.ledger().byAction(x.actionId()).orElseThrow().intent().transferId());
        await(() -> statuses(b).get(t) == BetLedger.Status.HELD, "B journals BET_HELD");

        portA.openGate(); // lệnh cũ của A tới ví SAU khi B đã giữ tiền
        assertThat(((BetReply) replyA.orTimeout(10, TimeUnit.SECONDS).join()).status()).isEqualTo(BetStatus.MOVED);
        a.awaitPhase(Phase.STOPPED);

        assertThat(wallet.holdEffects()).isEqualTo(1);
        assertThat(wallet.balance(7)).isEqualTo(TestWallet.INITIAL - 120);
        assertThat(outcomesFor(room, BetRoomCodec.BET_HELD, t)).isEqualTo(1);
        assertThat(outcomesFor(room, BetRoomCodec.BET_REJECTED, t)).isZero();
        assertContinuous(journal(room));
        BetReply retry = (BetReply) b.place(x); // client gửi lại cùng actionId tới chủ mới
        assertThat(retry.status()).isEqualTo(BetStatus.HELD);
        assertThat(retry.transferId()).isEqualTo(t);
    }

    @Test
    void ts1_3_oldOwnerWalletCallAfterTheFenceHasExactlyOneEffect_excludeWithTombstone() {
        long room = 104;
        TestWallet.Port portA = wallet.port("A");
        HostRig a = serving("A", room, 0, portA);
        portA.closeGate();
        PlaceBet y = bet(1, 8, 200);
        var replyA = a.placeAsync(y);
        await(() -> portA.arrivedAtGate.getCount() == 0, "A's hold on its way to the wallet");

        TestWallet.Port portB = wallet.port("B");
        portB.failHolds = true; // lệnh hold của B không tới được ví
        HostRig b = new HostRig("B", room, store, portB, errors);
        b.claim(1);
        b.awaitPhase(Phase.RECONCILING);
        assertThat(b.call(RoomHost::betsOpen)).isFalse();
        UUID t = b.call(h -> h.ledger().byAction(y.actionId()).orElseThrow().intent().transferId());
        assertThat(b.advance().moved()).isFalse(); // khoá cược: quyết định loại vé chưa giữ được tiền
        await(() -> statuses(b).get(t) == BetLedger.Status.EXCLUDED, "B journals BET_EXCLUDED");
        b.awaitPhase(Phase.SERVING);
        assertThat(wallet.state(t)).isEqualTo(FakeWalletBook.State.CANCELLED);

        portA.openGate(); // lệnh hold cũ của A tới sau bia mộ
        assertThat(((BetReply) replyA.orTimeout(10, TimeUnit.SECONDS).join()).status()).isEqualTo(BetStatus.MOVED);
        a.awaitPhase(Phase.STOPPED);

        assertThat(wallet.lateHoldsBlocked()).isEqualTo(1);
        assertThat(wallet.holdEffects()).isZero();
        assertThat(wallet.balance(8)).isEqualTo(TestWallet.INITIAL);
        assertThat(outcomesFor(room, BetRoomCodec.BET_EXCLUDED, t)).isEqualTo(1);
        assertThat(outcomesFor(room, BetRoomCodec.BET_HELD, t)).isZero();
        assertThat(outcomesFor(room, BetRoomCodec.BET_REJECTED, t)).isZero();
        assertThat(((BetReply) b.place(y)).status()).isEqualTo(BetStatus.EXCLUDED);
    }

    @Test
    void ts1_4_oldOwnerCannotCreateANewIntentAfterTheFence() {
        long room = 105;
        TestWallet.Port portA = wallet.port("A");
        HostRig a = serving("A", room, 0, portA);
        held(a, bet(1, 9, 10));
        int holdCallsBefore = portA.holdCalls.get();
        int transfersBefore = wallet.transferCount();
        serving("B", room, 1, wallet.port("B"));

        PlaceBet z = bet(1, 9, 10);
        assertThat(((BetReply) a.place(z)).status()).isEqualTo(BetStatus.MOVED);
        assertThat(a.phase()).isEqualTo(Phase.STOPPED);
        assertThat(portA.holdCalls.get()).isEqualTo(holdCallsBefore);
        assertThat(wallet.transferCount()).isEqualTo(transfersBefore);
        assertThat(journal(room)).noneMatch(r -> r.kind() == BetRoomCodec.BET_INTENT
                && BetRoomCodec.readIntent(r.payload()).actionId().equals(z.actionId()));
    }

    @Test
    void ts1_5_journalAcrossMidnightReplaysWithContinuousSeq() throws SQLException {
        long room = 106;
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT bzn_journal_ensure_partitions('2026-12-31', 2)")) {
            ps.execute();
        }
        PGSimpleDataSource dayDs = dataSource("-c bzn.today_override=2026-12-31");
        JournalStore dayStore = new JdbcJournalStore(dayDs);
        HostRig a = serving("A", room, 0, wallet.port("A"), dayStore);
        for (int i = 0; i < 5; i++) {
            held(a, bet(1, 20 + i, 10));
        }
        dayDs.setOptions("-c bzn.today_override=2027-01-01"); // qua nửa đêm: kết nối mới ghi vào phân vùng mới
        for (int i = 0; i < 5; i++) {
            held(a, bet(1, 30 + i, 10));
        }
        HostRig c = serving("C", room, 1, wallet.port("C")); // phát lại qua hai phân vùng ngày
        assertThat(statuses(c)).hasSize(10);
        assertThat(statuses(c).values()).containsOnly(BetLedger.Status.HELD);
        List<Row> rows = journal(room);
        assertContinuous(rows);
        assertThat(rows).hasSize(20);
        assertThat(rows.stream().filter(r -> r.day().equals("2026-12-31")).count()).isEqualTo(10);
        assertThat(rows.stream().filter(r -> r.day().equals("2027-01-01")).count()).isEqualTo(10);
        assertThat(rows.get(9).day()).isEqualTo("2026-12-31");
        assertThat(rows.get(10).day()).isEqualTo("2027-01-01");
    }

    private static void await(java.util.function.BooleanSupplier c, String what) {
        Await.until(Duration.ofSeconds(15), c, what);
    }

    static RoomHead head(long room) {
        return store.head(room).orElseThrow();
    }
}
