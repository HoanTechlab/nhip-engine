package bzn.runtime;

import static org.assertj.core.api.Assertions.assertThat;

import bzn.cluster.room.BetRoomCodec;
import bzn.cluster.room.RoomHost;
import bzn.cluster.room.RoomHost.BetReply;
import bzn.cluster.room.RoomHost.BetStatus;
import bzn.cluster.room.RoomHost.Phase;
import bzn.core.id.Uuid7Generator;
import bzn.core.time.Clock;
import bzn.journal.JdbcJournalStore;
import bzn.journal.JournalEntry;
import bzn.journal.JournalSchema;
import bzn.journal.JournalStore;
import bzn.testkit.containers.BznContainers;
import bzn.wallet.WalletSchema;
import bzn.wallet.api.AccountIds;
import bzn.wallet.api.Balance;
import bzn.wallet.api.TxState;
import bzn.wallet.api.WalletRequest;
import bzn.wallet.api.WalletService;
import bzn.wallet.api.WalletStatus;
import bzn.wallet.pg.PgWalletService;
import io.nats.client.Connection;
import io.nats.client.Nats;
import io.nats.client.Options;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** T-S1-3: hai thứ tự đến muộn, RPC NATS thật, nhật ký phòng và sổ ví ở hai PostgreSQL tách riêng. */
class OwnershipWalletNetworkTest {

    private static final Uuid7Generator IDS = Uuid7Generator.system();
    private static final long ROOM = 103;
    private static final long USER = 31;
    private static final long HOUSE = 1;
    private static final long FUNDING = 1;
    private static final int VND = 1;
    private static final long INITIAL = 1_000;
    private static final long AMOUNT = 120;

    private final List<Throwable> roomErrors = new CopyOnWriteArrayList<>();

    @Test
    void oldHoldArrivesAfterTheNewOwnerHoldsExactlyOnce() throws Exception {
        runScenario(false);
    }

    @Test
    void oldHoldArrivesAfterTheNewOwnerCancelsWithoutChangingMoney() throws Exception {
        runScenario(true);
    }

    private void runScenario(boolean exclude) throws Exception {
        try (PostgreSQLContainer roomPg = BznContainers.postgres(); PostgreSQLContainer walletPg = BznContainers.postgres();
             GenericContainer<?> broker = BznContainers.nats()) {
            roomPg.start();
            walletPg.start();
            broker.start();
            PGSimpleDataSource journalDs = dataSource(roomPg);
            PGSimpleDataSource walletDs = dataSource(walletPg);
            JournalSchema.migrate(journalDs);
            prepareWallet(walletDs);
            JournalStore journal = new JdbcJournalStore(journalDs);
            journal.createRoom(ROOM);
            var config = PgWalletService.Config.defaults("wallet-ts13").withLanes(1)
                    .withPartitions(AccountIds.partition(USER));
            try (PgWalletService wallet = new PgWalletService(walletDs, config, Clock.system(), null)) {
                wallet.start();
                runOverNats(BznContainers.natsUrl(broker), journal, walletDs, wallet, exclude);
            }
        }
    }

    private void runOverNats(String natsUrl, JournalStore journal, PGSimpleDataSource walletDs, WalletService wallet,
                            boolean exclude) throws Exception {
        Connection roomSide = Nats.connect(new Options.Builder().server(natsUrl).reportNoResponders().build());
        try {
            Connection walletSide = Nats.connect(natsUrl);
            try (WalletNatsRig wire = new WalletNatsRig(roomSide, walletSide, wallet, USER)) {
                long expiresAt = Clock.system().millis() + 600_000;
                HostRig a = new HostRig("A", ROOM, journal, wire.port("A", USER, HOUSE, expiresAt, false), roomErrors);
                HostRig b = new HostRig("B", ROOM, journal, wire.port("B", USER, HOUSE, expiresAt, exclude), roomErrors);
                try {
                    exercise(journal, walletDs, wallet, wire, a, b, exclude);
                } finally {
                    // Dừng cả hai hộp thư trước khi đóng đường mạng, kể cả khi bài thử thất bại giữa kịch bản.
                    try {
                        stop(a);
                    } finally {
                        stop(b);
                    }
                }
                assertThat(roomErrors).isEmpty();
                assertThat(wire.errors).isEmpty();
            } finally {
                walletSide.close();
            }
        } finally {
            roomSide.close();
        }
    }

    private static void exercise(JournalStore journal, PGSimpleDataSource walletDs, WalletService wallet,
                                 WalletNatsRig wire, HostRig a, HostRig b, boolean exclude) throws Exception {
        a.claim(0);
        a.awaitPhase(Phase.SERVING);
        RoomHost.PlaceBet bet = new RoomHost.PlaceBet(IDS.next(), 1, USER, VND, AMOUNT);
        var originalReply = a.placeAsync(bet);
        WalletRequest.Hold oldHold = wire.awaitOldHold(); // đã qua NATS, chưa được thực thi ở ví
        UUID transfer = oldHold.txId();
        assertThat(transfer.version()).isEqualTo(7);
        JournalEntry intent = journal.readAfter(ROOM, 0).getFirst();
        assertThat(intent.kind()).isEqualTo(BetRoomCodec.BET_INTENT);
        assertThat(intent.epoch()).isEqualTo(1);
        assertThat(BetRoomCodec.readIntent(intent.payload()).actionId()).isEqualTo(bet.actionId());
        assertThat(BetRoomCodec.readIntent(intent.payload()).transferId()).isEqualTo(transfer);
        WalletView initial = view(wallet, walletDs);
        assertThat(initial.rows()).isEmpty();
        assertThat(initial.balance().available()).isEqualTo(INITIAL);
        assertThat(initial.balance().held()).isZero();
        assertThat(wire.receipts()).isEmpty();
        assertThat(originalReply).isNotDone();

        b.claim(1);
        b.awaitPhase(exclude ? Phase.RECONCILING : Phase.SERVING);
        assertThat(journal.head(ROOM)).hasValueSatisfying(h -> {
            assertThat(h.ownerNode()).isEqualTo("B");
            assertThat(h.ownerEpoch()).isEqualTo(2);
        });
        TxState state = exclude ? TxState.CANCELLED : TxState.PENDING;
        WalletRequest firstRequest;
        if (exclude) {
            wire.awaitMissingHoldResponder();
            assertThat(b.advance().moved()).isFalse(); // ghi quyết định loại trước khi gọi huỷ
            firstRequest = new WalletRequest.Cancel(transfer, USER);
        } else {
            firstRequest = oldHold; // giữ lại đúng nội dung, mã và hạn của ý định trước rào
        }
        BetStatus end = exclude ? BetStatus.EXCLUDED : BetStatus.HELD;
        b.awaitPhase(Phase.SERVING);
        BetReply onB = (BetReply) b.place(bet);
        assertThat(onB.status()).isEqualTo(end);
        assertThat(onB.transferId()).isEqualTo(transfer);
        assertThat(wire.receipts()).containsExactly(new WalletNatsRig.Receipt("B", firstRequest, WalletStatus.OK, state));
        List<JournalEntry> decided = journal.readAfter(ROOM, 0);
        assertDecided(decided, exclude, transfer);

        WalletView beforeLate = view(wallet, walletDs);
        assertThat(beforeLate.rows()).containsExactly(new Registry(transfer, state, exclude ? null : AMOUNT));
        assertThat(beforeLate.balance().available()).isEqualTo(exclude ? INITIAL : INITIAL - AMOUNT);
        assertThat(beforeLate.balance().held()).isEqualTo(exclude ? 0 : AMOUNT);
        assertThat(beforeLate.balance().version()).isEqualTo(initial.balance().version() + (exclude ? 0 : 1));

        wire.deliverOldHold();
        assertThat(((BetReply) originalReply.get(8, TimeUnit.SECONDS)).status()).isEqualTo(BetStatus.MOVED);
        a.awaitPhase(Phase.STOPPED);
        assertThat(a.stops).containsExactly(Phase.STOPPED);
        assertThat(wire.receipts()).containsExactly(
                new WalletNatsRig.Receipt("B", firstRequest, WalletStatus.OK, state),
                new WalletNatsRig.Receipt("A", oldHold, WalletStatus.DUPLICATE, state));
        assertThat(view(wallet, walletDs)).isEqualTo(beforeLate); // cả phiên bản số dư không được nhảy lần hai
        assertThat(journal.readAfter(ROOM, 0)).containsExactlyElementsOf(decided);
        assertThat(b.place(bet)).isEqualTo(onB);
        assertThat(wire.receipts()).hasSize(2);
    }

    private static void assertDecided(List<JournalEntry> events, boolean exclude, UUID transfer) {
        if (exclude) {
            assertThat(events).extracting(JournalEntry::kind).containsExactly(
                    BetRoomCodec.BET_INTENT, BetRoomCodec.BETS_LOCKED, BetRoomCodec.BET_EXCLUDED);
            assertThat(events).extracting(JournalEntry::seq).containsExactly(1L, 2L, 3L);
            assertThat(events).extracting(JournalEntry::epoch).containsExactly(1L, 2L, 2L);
        } else {
            assertThat(events).extracting(JournalEntry::kind).containsExactly(BetRoomCodec.BET_INTENT, BetRoomCodec.BET_HELD);
            assertThat(events).extracting(JournalEntry::seq).containsExactly(1L, 2L);
            assertThat(events).extracting(JournalEntry::epoch).containsExactly(1L, 2L);
        }
        assertThat(events).extracting(JournalEntry::recordId).doesNotHaveDuplicates();
        assertThat(BetRoomCodec.readTransferId(events.getLast().payload())).isEqualTo(transfer);
    }

    private static void stop(HostRig node) {
        node.call(host -> {
            host.stop(Phase.STOPPED);
            return host.phase();
        });
    }

    private record Registry(UUID transfer, TxState state, Long amount) {
    }

    private record WalletView(Balance balance, List<Registry> rows) {
    }

    private static WalletView view(WalletService wallet, PGSimpleDataSource ds) throws Exception {
        List<Balance> balances = wallet.balances(USER).get(5, TimeUnit.SECONDS);
        assertThat(balances).hasSize(1);
        assertThat(balances.getFirst().currency()).isEqualTo(VND);
        List<Registry> rows = new ArrayList<>();
        try (var c = ds.getConnection(); var s = c.prepareStatement(
                "SELECT tx_id, state, amount FROM tx_registry WHERE kind = 1 AND partition_id = ? ORDER BY tx_id")) {
            s.setInt(1, AccountIds.partition(USER));
            try (var r = s.executeQuery()) {
                while (r.next()) {
                    rows.add(new Registry(r.getObject(1, UUID.class), TxState.ofCode(r.getInt(2)), r.getObject(3, Long.class)));
                }
            }
        }
        return new WalletView(balances.getFirst(), List.copyOf(rows));
    }

    private static PGSimpleDataSource dataSource(PostgreSQLContainer pg) {
        PGSimpleDataSource ds = new PGSimpleDataSource();
        ds.setUrl(pg.getJdbcUrl());
        ds.setUser(pg.getUsername());
        ds.setPassword(pg.getPassword());
        ds.setConnectTimeout(5);
        ds.setSocketTimeout(5);
        return ds;
    }

    private static void prepareWallet(PGSimpleDataSource ds) throws SQLException {
        WalletSchema.migrate(ds);
        try (var c = ds.getConnection();
             var aggregate = c.prepareStatement("SELECT bzn_wallet_open_aggregate(?, ?, ?, true)");
             var player = c.prepareStatement("SELECT bzn_wallet_open_players(?, ?, ?, ?, ?)")) {
            aggregate.setInt(3, VND);
            aggregate.setInt(1, AccountIds.HOUSE);
            aggregate.setLong(2, HOUSE);
            aggregate.execute();
            aggregate.setInt(1, AccountIds.EXTERNAL);
            aggregate.setLong(2, FUNDING);
            aggregate.execute();
            player.setLong(1, USER);
            player.setLong(2, USER);
            player.setInt(3, VND);
            player.setLong(4, INITIAL);
            player.setObject(5, AccountIds.external(FUNDING, VND));
            player.execute();
        }
    }
}
