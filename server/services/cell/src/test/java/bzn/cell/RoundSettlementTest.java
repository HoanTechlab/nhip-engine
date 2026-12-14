package bzn.cell;

import static org.assertj.core.api.Assertions.assertThat;

import bzn.cluster.node.HostHandle;
import bzn.cluster.room.BetRoomCodec;
import bzn.cluster.room.RoomHost;
import bzn.cluster.room.BetIntent;
import bzn.cluster.room.OpposingBets;
import bzn.cluster.room.RoundRules;
import bzn.cluster.room.RoomHost.BetReply;
import bzn.cluster.room.RoomHost.BetStatus;
import bzn.cluster.room.RoomHost.PlaceBet;
import bzn.cluster.room.RoomHost.SettlementReply;
import bzn.cluster.room.RoomHost.SettlementStatus;
import bzn.core.id.Uuid7;
import bzn.core.id.Uuid7Generator;
import bzn.core.time.Clock;
import bzn.games.BauCua;
import bzn.journal.JdbcJournalStore;
import bzn.journal.JournalEntry;
import bzn.journal.JournalSchema;
import bzn.runtime.JdbcRoomIo;
import bzn.runtime.Mailbox;
import bzn.testkit.containers.BznContainers;
import bzn.wallet.WalletSchema;
import bzn.wallet.api.Balance;
import bzn.wallet.api.TxState;
import bzn.wallet.api.WalletRequest;
import bzn.wallet.api.WalletResult;
import bzn.wallet.api.WalletService;
import bzn.wallet.api.WalletStatus;
import bzn.wallet.pg.PgWalletService;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;
import org.testcontainers.postgresql.PostgreSQLContainer;

class RoundSettlementTest {

    private static final long ROOM = 51;
    private static final long GAME = 1;
    private static final int VIN = 1;
    private static final long BET = 100;
    private static final long CREDIT = 250;
    private static final Uuid7Generator IDS = Uuid7Generator.system();

    @Test
    void ts33SettlesInTimeAndHandlesWinDrawAndLossAfterExpiry() throws Exception {
        try (var rig = new Rig()) {
            HostHandle host = rig.claim("A", 0, rig.wallet);
            PlaceBet first = new PlaceBet(IDS.next(), 1, 1, VIN, BET);
            UUID normal = putBet(host, first);
            UUID win = putBet(host, new PlaceBet(IDS.next(), 1, 2, VIN, BET));
            UUID draw = putBet(host, new PlaceBet(IDS.next(), 1, 3, VIN, BET));
            UUID loss = putBet(host, new PlaceBet(IDS.next(), 1, 4, VIN, BET));
            assertThat(await(settle(host, normal, CREDIT)).status()).isEqualTo(SettlementStatus.INVALID);
            assertThat(rig.events()).extracting(JournalEntry::kind).doesNotContain(BetRoomCodec.SETTLEMENT);
            assertThat(rig.expiry(normal)).isEqualTo(rig.deadline + TimeUnit.HOURS.toMillis(24));

            closeBets(host);
            rig.expire(win, draw, loss);
            assertThat(await(settle(host, normal, CREDIT)).status()).isEqualTo(SettlementStatus.FINISHED);
            assertThat(await(settle(host, win, CREDIT)).status()).isEqualTo(SettlementStatus.FINISHED);
            assertThat(await(settle(host, draw, BET)).status()).isEqualTo(SettlementStatus.FINISHED);
            assertThat(await(settle(host, loss, 0)).status()).isEqualTo(SettlementStatus.FINISHED);
            assertThat(await(settle(host, win, CREDIT + 1)).status()).isEqualTo(SettlementStatus.MISMATCH);
            assertThat(putBet(host, first)).isEqualTo(normal);

            assertThat(rig.transaction(normal)).isEqualTo(new Tx(TxState.POSTED, BET));
            assertThat(rig.transaction(Uuid7.derive(normal, "win"))).isEqualTo(new Tx(TxState.COMMITTED, CREDIT));
            for (UUID id : List.of(win, draw, loss)) {
                assertThat(rig.transaction(id)).isEqualTo(new Tx(TxState.EXPIRED, BET));
                assertThat(rig.transaction(Uuid7.derive(id, "win"))).isNull();
            }
            assertThat(rig.transaction(Uuid7.derive(win, "expiry-comp"))).isEqualTo(new Tx(TxState.COMMITTED, 150));
            assertThat(rig.transaction(Uuid7.derive(draw, "expiry-comp"))).isNull();
            assertThat(rig.transaction(Uuid7.derive(loss, "expiry-comp"))).isNull();
            assertThat(rig.events()).filteredOn(e -> e.kind() == BetRoomCodec.BET_EXPIRED)
                    .extracting(e -> BetRoomCodec.readTransferId(e.payload())).containsExactly(win, draw, loss);
            assertThat(rig.events()).filteredOn(e -> e.kind() == BetRoomCodec.BET_SETTLED).hasSize(4);
            rig.assertBalance(1, 1_150);
            rig.assertBalance(2, 1_150);
            rig.assertBalance(3, 1_000);
            rig.assertBalance(4, 1_000);
            rig.assertBalancedLedger();
            assertThat(rig.errors).isEmpty();
        }
    }

    @Test
    void twoBurstsAndFullReplayAfterTakeoverMoveMoneyExactlyOnce() throws Exception {
        try (var rig = new Rig()) {
            var a = rig.claim("A", 0, rig.wallet);
            var commands = new ArrayList<PlaceBet>();
            var transfers = new ArrayList<UUID>();
            for (int round = 1; round <= 2; round++) {
                var sent = new ArrayList<CompletableFuture<BetReply>>();
                for (int i = 0; i < 64; i++) {
                    var cmd = new PlaceBet(IDS.next(), round, 1, VIN, 5);
                    commands.add(cmd);
                    sent.add(sendBet(a, cmd));
                }
                var ids = new ArrayList<UUID>();
                for (var future : sent) {
                    var reply = await(future);
                    assertThat(reply.status()).isEqualTo(BetStatus.HELD);
                    ids.add(reply.transferId());
                }
                transfers.addAll(ids);
                closeBets(a);
                var posted = ids.stream().map(id -> settle(a, id, 6)).toList();
                for (var future : posted) {
                    assertThat(await(future).status()).isEqualTo(SettlementStatus.FINISHED);
                }
                a.submit(h -> h.advanceRound(null));
                long next = round + 1L;
                until(() -> read(a, h -> h.ledger().round()) == next);
                long seq = read(a, RoomHost::lastSeq);
                until(() -> rig.journal.latestSnapshot(ROOM, seq)
                        .filter(image -> image.seq() == seq && image.state()[0] == 5).isPresent());
                rig.assertBalance(1, 1_000 + round * 64L);
            }
            assertThat(transfers).hasSize(128).doesNotHaveDuplicates();
            var events = rig.events();
            assertThat(events).filteredOn(e -> e.kind() == BetRoomCodec.BET_INTENT)
                    .extracting(e -> BetRoomCodec.readIntent(e.payload()).actionId())
                    .containsExactlyElementsOf(commands.stream().map(PlaceBet::actionId).toList());
            assertThat(events).filteredOn(e -> e.kind() == BetRoomCodec.BET_SETTLED).hasSize(128);
            var walletCalls = new CopyOnWriteArrayList<WalletRequest>();
            var b = rig.claim("B", 1, rig.walletThrough(request -> {
                walletCalls.add(request);
                return rig.wallet.submit(request);
            }));
            int retained = read(b, h -> h.ledger().bets().size());
            assertThat(retained).isZero();
            var replay = commands.stream().map(cmd -> sendBet(b, cmd)).toList();
            var settleAgain = transfers.stream().map(id -> settle(b, id, 6)).toList();
            for (int i = 0; i < commands.size(); i++) {
                var cmd = commands.get(i);
                assertThat(await(replay.get(i)))
                        .isEqualTo(new BetReply(cmd.actionId(), BetStatus.HELD, transfers.get(i), cmd.round()));
                assertThat(await(settleAgain.get(i)).status()).isEqualTo(SettlementStatus.FINISHED);
            }
            assertThat(walletCalls).isEmpty();
            assertThat(rig.events()).hasSameSizeAs(events);
            rig.assertBalance(1, 1_128);
            rig.assertBalancedLedger();
            assertThat(rig.errors).isEmpty();
        }
    }

    @Test
    void ts33RecoversCommittedCompensationAfterLostResponseAndFencesTheOldRoom() throws Exception {
        try (var rig = new Rig()) {
            var credit = new CompletableFuture<WalletRequest.Credit>();
            var eventsBeforeCredit = new CompletableFuture<List<JournalEntry>>();
            var committed = new CompletableFuture<WalletResult>();
            var releaseReply = new CompletableFuture<WalletResult>();
            WalletService delayed = rig.walletThrough(request -> {
                if (request instanceof WalletRequest.Credit compensation) {
                    credit.complete(compensation);
                    eventsBeforeCredit.complete(rig.events());
                    return rig.wallet.submit(request).thenCompose(result -> {
                        committed.complete(result);
                        return releaseReply;
                    });
                }
                return rig.wallet.submit(request);
            });

            HostHandle old = rig.claim("A", 0, delayed);
            UUID transfer = putBet(old, new PlaceBet(IDS.next(), 1, 1, VIN, BET));
            closeBets(old);
            rig.expire(transfer);
            var oldReply = settle(old, transfer, CREDIT);
            try {
                assertThat(await(committed).status()).isEqualTo(WalletStatus.OK);
                var request = await(credit);
                assertThat(request.txId()).isEqualTo(Uuid7.derive(transfer, "expiry-comp"));
                assertThat(await(eventsBeforeCredit)).extracting(JournalEntry::kind).endsWith(
                        BetRoomCodec.SETTLEMENT, BetRoomCodec.BET_EXPIRED);
                assertThat(oldReply).isNotDone();
                assertThat(read(old, RoomHost::handOff)).isFalse();
                rig.assertBalance(1, 1_150);

                var retried = new CompletableFuture<WalletResult>();
                var sent = new CopyOnWriteArrayList<WalletRequest>();
                HostHandle next = rig.claim("B", 1, rig.walletThrough(retry -> {
                    sent.add(retry);
                    return rig.wallet.submit(retry).thenApply(result -> {
                        retried.complete(result);
                        return result;
                    });
                }));
                assertThat(await(settle(next, transfer, CREDIT)).status()).isEqualTo(SettlementStatus.FINISHED);
                assertThat(sent).containsExactly(request);
                assertThat(await(retried).status()).isEqualTo(WalletStatus.DUPLICATE);
                releaseReply.complete(await(committed));
                assertThat(await(oldReply).status()).isEqualTo(SettlementStatus.MOVED);
                assertThat(rig.events()).filteredOn(e -> e.kind() == BetRoomCodec.BET_SETTLED)
                        .extracting(JournalEntry::epoch).containsExactly(2L);

                assertThat(read(next, RoomHost::handOff)).isTrue();
                until(() -> rig.journal.head(ROOM).orElseThrow().ownerNode() == null);
                assertThat(rig.journal.latestSnapshot(ROOM, Long.MAX_VALUE)).isPresent();
                var snapshotRequests = new CopyOnWriteArrayList<WalletRequest>();
                HostHandle fromSnapshot = rig.claim("C", 2, rig.walletThrough(retry -> {
                    snapshotRequests.add(retry);
                    return rig.wallet.submit(retry);
                }));
                assertThat(await(settle(fromSnapshot, transfer, CREDIT)).status()).isEqualTo(SettlementStatus.FINISHED);
                assertThat(await(settle(fromSnapshot, transfer, CREDIT + 1)).status()).isEqualTo(SettlementStatus.MISMATCH);
                assertThat(snapshotRequests).isEmpty();
                rig.assertBalance(1, 1_150);
                rig.assertBalancedLedger();
                assertThat(rig.errors).isEmpty();
            } finally {
                releaseReply.complete(WalletResult.of(WalletStatus.OUTCOME_UNKNOWN));
            }
        }
    }

    @Test
    void bauCuaOnlyPaysAcknowledgedHoldsAndCancelsAReplyLostAtTheDeadline() throws Exception {
        try (var rig = new Rig()) {
            var time = new AtomicLong(Clock.system().millis());
            var lateCommitted = new CompletableFuture<WalletResult>();
            var lateTransfer = new CompletableFuture<UUID>();
            var withheld = new CompletableFuture<WalletResult>();
            var delayed = rig.walletThrough(request -> {
                if (request instanceof WalletRequest.Hold hold && hold.userId() == 2) {
                    lateTransfer.complete(hold.txId());
                    return rig.wallet.submit(request).thenCompose(result -> {
                        lateCommitted.complete(result);
                        return withheld;
                    });
                }
                return rig.wallet.submit(request);
            });
            HostHandle host = rig.claim("A", 0, delayed, time::get, new BauCua(1_000, bound -> 0));
            try {
                until(() -> read(host, RoomHost::betsOpen));
                UUID winning = putBet(host, new PlaceBet(IDS.next(), 1, 1, VIN, BET, 1));
                var late = new CompletableFuture<BetReply>();
                var cmd = new PlaceBet(IDS.next(), 1, 2, VIN, BET, 1);
                host.submit(h -> h.placeBet(cmd, (RoundRoomRoutes.ReplyTo) r -> late.complete((BetReply) r)));
                assertThat(await(lateCommitted).state()).isEqualTo(TxState.PENDING);
                time.addAndGet(1_100);
                until(() -> !read(host, h -> h.ledger().open()));
                withheld.complete(WalletResult.of(WalletStatus.OUTCOME_UNKNOWN));
                assertThat(await(late).status()).isEqualTo(BetStatus.EXCLUDED);
                until(() -> read(host, h -> h.ledger().settlement(winning)
                        .map(b -> b.stage() == bzn.cluster.room.BetLedger.SettlementStage.FINISHED).orElse(false)));
                assertThat(rig.transaction(await(lateTransfer)).state()).isEqualTo(TxState.VOIDED);
                assertThat(rig.transaction(Uuid7.derive(winning, "win"))).isEqualTo(new Tx(TxState.COMMITTED, 394));
                assertThat(rig.events()).filteredOn(entry -> entry.kind() == BetRoomCodec.ROUND_RESULT).hasSize(1);
                rig.assertBalance(1, 1_294);
                rig.assertBalance(2, 1_000);
                rig.assertBalancedLedger();
                assertThat(rig.errors).isEmpty();
            } finally {
                withheld.complete(WalletResult.of(WalletStatus.OUTCOME_UNKNOWN));
            }
        }
    }

    @Test
    void matchedStakesAndCancelledRoundBalanceInPostgres() throws Exception {
        try (var rig = new Rig()) {
            var rules = new RoundRules() {
                @Override public int version() { return 2; }
                @Override public long bettingMillis() { return 30_000; }
                @Override public boolean accepts(int side, long amount) { return side == 0 || side == 1; }
                @Override public int draw() { return 0; }
                @Override public long payout(BetIntent ticket, int side) { throw new AssertionError("Cần đủ vé"); }
                @Override public List<Long> payouts(List<BetIntent> ordered, int side) {
                    return OpposingBets.match(ordered).stream().map(fill -> fill.evenOddsPayout(side)).toList();
                }
            };
            var host = rig.claim("matched", 0, rig.wallet, Clock.system(), rules);
            until(() -> read(host, RoomHost::betsOpen));
            UUID a = putBet(host, new PlaceBet(IDS.next(), 1, 1, VIN, 60, 0));
            UUID b = putBet(host, new PlaceBet(IDS.next(), 1, 2, VIN, 40, 0));
            UUID c = putBet(host, new PlaceBet(IDS.next(), 1, 3, VIN, 75, 1));
            closeBets(host);
            until(() -> read(host, h -> h.ledger().settlement(c).isPresent() && !h.ledger().hasUnresolved()));
            assertThat(read(host, h -> h.ledger().settlement(a).orElseThrow().payout()).longValue()).isEqualTo(120);
            assertThat(read(host, h -> h.ledger().settlement(b).orElseThrow().payout()).longValue()).isEqualTo(55);
            assertThat(read(host, h -> h.ledger().settlement(c).orElseThrow().payout()).longValue()).isZero();
            rig.assertBalance(1, 1_060);
            rig.assertBalance(2, 1_015);
            rig.assertBalance(3, 925);
            until(() -> read(host, h -> h.ledger().round() == 2 && h.betsOpen()));
            UUID d = putBet(host, new PlaceBet(IDS.next(), 2, 1, VIN, 50, 1));
            assertThat(read(host, h -> h.requestRoundCancellation(2)).booleanValue()).isTrue();
            until(() -> read(host, h -> h.ledger().settlement(d).isPresent() && !h.ledger().hasUnresolved()));
            assertThat(read(host, h -> h.ledger().resultCancelled()).booleanValue()).isTrue();
            rig.assertBalance(1, 1_060);
            rig.assertBalancedLedger();
            assertThat(rig.errors).isEmpty();
        }
    }

    private static CompletableFuture<BetReply> sendBet(HostHandle handle, PlaceBet bet) {
        var reply = new CompletableFuture<BetReply>();
        handle.submit(host -> host.placeBet(bet, (RoundRoomRoutes.ReplyTo) r -> reply.complete((BetReply) r)));
        return reply;
    }

    private static UUID putBet(HostHandle handle, PlaceBet bet) throws Exception {
        BetReply accepted = await(sendBet(handle, bet));
        assertThat(accepted.status()).isEqualTo(BetStatus.HELD);
        return accepted.transferId();
    }

    private static CompletableFuture<SettlementReply> settle(HostHandle handle, UUID transfer, long payout) {
        var reply = new CompletableFuture<SettlementReply>();
        handle.submit(host -> host.settleBet(transfer, payout,
                (RoundRoomRoutes.ReplyTo) r -> reply.complete((SettlementReply) r)));
        return reply;
    }

    private static void closeBets(HostHandle handle) throws Exception {
        handle.submit(host -> host.advanceRound((RoundRoomRoutes.ReplyTo) r -> { }));
        until(() -> !read(handle, host -> host.ledger().open()));
    }

    private static <T> T read(HostHandle handle, Function<RoomHost, T> action) {
        var reply = new CompletableFuture<T>();
        handle.submit(host -> reply.complete(action.apply(host)));
        return reply.orTimeout(5, TimeUnit.SECONDS).join();
    }

    private static <T> T await(CompletableFuture<T> reply) throws Exception {
        return reply.get(6, TimeUnit.SECONDS);
    }

    private static void until(BooleanSupplier condition) throws InterruptedException {
        long end = Clock.system().nanos() + TimeUnit.SECONDS.toNanos(5);
        while (!condition.getAsBoolean()) {
            if (Clock.system().nanos() >= end) {
                throw new AssertionError("did not observe expected state");
            }
            Thread.sleep(15);
        }
    }

    private record Tx(TxState state, long amount) {
    }

    private static final class Rig implements AutoCloseable {
        private final PostgreSQLContainer pg = BznContainers.postgres()
                .withCommand("postgres", "-c", "fsync=on", "-c", "synchronous_commit=on");
        private final ExecutorService io = Executors.newVirtualThreadPerTaskExecutor();
        private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
        private final List<Throwable> errors = new CopyOnWriteArrayList<>();
        private final long deadline = Clock.system().millis() + TimeUnit.HOURS.toMillis(1);
        private final PGSimpleDataSource walletDb;
        private final JdbcJournalStore journal;
        private PgWalletService wallet;

        Rig() throws Exception {
            try {
                pg.start();
                var journalDb = dataSource(pg.getDatabaseName());
                try (var c = journalDb.getConnection(); var s = c.createStatement()) {
                    s.execute("CREATE DATABASE settlement_wallet");
                }
                JournalSchema.migrate(journalDb);
                journal = new JdbcJournalStore(journalDb);
                journal.createRoom(ROOM);
                walletDb = dataSource("settlement_wallet");
                WalletSchema.migrate(walletDb);
                seed();
                wallet = new PgWalletService(walletDb, PgWalletService.Config.defaults("settlement-wallet").withLanes(1),
                        Clock.system(), null);
                wallet.start();
            } catch (Exception | Error failure) {
                close();
                throw failure;
            }
        }

        HostHandle claim(String node, long epoch, WalletService service) throws Exception {
            return claim(node, epoch, service, Clock.system(), null);
        }

        HostHandle claim(String node, long epoch, WalletService service, Clock clock, RoundRules rules) throws Exception {
            var mailbox = new Mailbox(io, errors::add);
            var handle = new HostHandle(ROOM, mailbox);
            var port = RoundWallet.withSettlementDeadlines(service, GAME, round -> deadline);
            JdbcRoomIo adapter = new JdbcRoomIo(node, journal, port, io, mailbox, timer, RoundRoomRoutes::reply,
                    handle, state -> { });
            var host = new RoomHost(ROOM, adapter, IDS, clock, rules, null);
            adapter.bind(host);
            handle.bind(host);
            handle.submit(h -> h.claim(epoch));
            until(() -> read(handle, RoomHost::phase) == RoomHost.Phase.SERVING);
            return handle;
        }

        List<JournalEntry> events() {
            return journal.readAfter(ROOM, 0);
        }

        WalletService walletThrough(Function<WalletRequest, CompletableFuture<WalletResult>> submit) {
            return new WalletService() {
                @Override
                public CompletableFuture<WalletResult> submit(WalletRequest request) {
                    return submit.apply(request);
                }

                @Override
                public CompletableFuture<List<Balance>> balances(long userId) {
                    return wallet.balances(userId);
                }

                @Override
                public void close() {
                    // Rig sở hữu kết nối ví.
                }
            };
        }

        private PGSimpleDataSource dataSource(String db) {
            var ds = new PGSimpleDataSource();
            ds.setURL(pg.getJdbcUrl());
            ds.setDatabaseName(db);
            ds.setUser(pg.getUsername());
            ds.setPassword(pg.getPassword());
            ds.setConnectTimeout(3);
            ds.setSocketTimeout(3);
            return ds;
        }

        private void seed() throws SQLException {
            try (var c = walletDb.getConnection(); var s = c.createStatement()) {
                s.execute("SELECT bzn_wallet_open_aggregate(2, 1, 1, true)");
                s.execute("SELECT bzn_wallet_open_aggregate(6, 1, 1, true)");
                s.execute("SELECT bzn_wallet_open_players(1, 4, 1, 1000, bzn_wallet_account_id(6, 1, 1))");
            }
        }

        long expiry(UUID transfer) throws SQLException {
            try (var c = walletDb.getConnection(); var read = c.prepareStatement(
                    "SELECT (extract(epoch FROM expires_at) * 1000)::bigint FROM tx_registry WHERE tx_id = ?")) {
                read.setObject(1, transfer);
                try (var r = read.executeQuery()) {
                    assertThat(r.next()).isTrue();
                    return r.getLong(1);
                }
            }
        }

        void expire(UUID... transfers) throws Exception {
            // Đưa hạn về hiện tại. Làn ví thật vẫn quét, huỷ phần giữ và phát sự kiện số dư.
            try (var c = walletDb.getConnection(); var update = c.prepareStatement(
                    "UPDATE tx_registry SET expires_at = statement_timestamp() WHERE tx_id = ANY(?) AND state = ?")) {
                update.setArray(1, c.createArrayOf("uuid", transfers));
                update.setInt(2, TxState.PENDING.code());
                assertThat(update.executeUpdate()).isEqualTo(transfers.length);
            }
            for (UUID transfer : transfers) {
                until(() -> new Tx(TxState.EXPIRED, BET).equals(transaction(transfer)));
            }
        }

        Tx transaction(UUID transfer) {
            try (var c = walletDb.getConnection(); var read = c.prepareStatement(
                    "SELECT state, amount FROM tx_registry WHERE tx_id = ?")) {
                read.setObject(1, transfer);
                try (var r = read.executeQuery()) {
                    return r.next() ? new Tx(TxState.ofCode(r.getInt(1)), r.getLong(2)) : null;
                }
            } catch (SQLException e) {
                throw new IllegalStateException(e);
            }
        }

        void assertBalance(long user, long available) throws Exception {
            assertThat(await(wallet.balances(user))).singleElement().satisfies(balance -> {
                assertThat(balance.currency()).isEqualTo(VIN);
                assertThat(balance.available()).isEqualTo(available);
                assertThat(balance.held()).isZero();
            });
        }

        void assertBalancedLedger() throws SQLException {
            try (var c = walletDb.getConnection(); var s = c.createStatement(); var r = s.executeQuery(
                    "SELECT tx_id FROM ledger_entry GROUP BY tx_id, currency HAVING sum(amount) <> 0")) {
                assertThat(r.next()).isFalse();
            }
        }

        @Override
        @SuppressWarnings("try")
        public void close() {
            timer.shutdownNow();
            try (pg; var service = wallet; io) {
                // Tài nguyên tự đóng theo thứ tự ngược.
            }
        }
    }
}
