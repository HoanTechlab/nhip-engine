package bzn.cell;

import static org.assertj.core.api.Assertions.assertThat;

import bzn.cluster.node.HostHandle;
import bzn.cluster.node.NodeAgent;
import bzn.cluster.node.Rendezvous;
import bzn.cluster.room.BetIntent;
import bzn.cluster.room.BetLedger;
import bzn.cluster.room.BetRoomCodec;
import bzn.cluster.room.ExcludeDecision;
import bzn.cluster.room.HoldOutcome;
import bzn.cluster.room.Journaled;
import bzn.cluster.room.RoomHost;
import bzn.cluster.room.RoomHost.BetReply;
import bzn.cluster.room.RoomHost.BetStatus;
import bzn.cluster.room.RoomHost.PlaceBet;
import bzn.cluster.room.RoundRules;
import bzn.cluster.room.SettlementDecision;
import bzn.cluster.room.SettlementOutcome;
import bzn.cluster.room.SpinIntent;
import bzn.cluster.room.SpinOutcome;
import bzn.core.id.Uuid7;
import bzn.core.id.Uuid7Generator;
import bzn.core.time.Clock;
import bzn.gateway.bus.NatsHeaders;
import bzn.gateway.bus.Subjects;
import bzn.journal.JdbcJournalStore;
import bzn.journal.JournalEntry;
import bzn.journal.JournalSchema;
import bzn.journal.JournalStore;
import bzn.journal.JournalUnavailableException;
import bzn.journal.RoomHead;
import bzn.journal.RoomLoad;
import bzn.journal.Snapshot;
import bzn.protocol.client.v1alpha1.Envelope;
import bzn.protocol.client.v1alpha1.SystemOp;
import bzn.protocol.common.v1alpha1.ErrorCode;
import bzn.runtime.RuntimeNode;
import bzn.runtime.WalletPort;
import bzn.testkit.containers.BznContainers;
import bzn.wallet.WalletSchema;
import bzn.wallet.api.TxState;
import bzn.wallet.pg.PgWalletService;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import io.nats.client.Nats;
import io.nats.client.impl.Headers;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.stream.LongStream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * T-FAULT (E1, kế hoạch engine 1.0): luật hoặc kho journal lỗi bất ngờ thì phòng bị cô lập có báo động, không treo âm
 * thầm, không huỷ phần đã chốt, phòng khác vẫn chạy và không node nào nhận lại phòng rồi lặp lỗi. Sửa luật rồi thay node:
 * chủ mới đọc lại journal, giữ đúng kết quả đã rút và chốt phần còn dở đúng một lần. Chạy {@link RuntimeNode} thật
 * (NodeAgent, hộp thư, JdbcRoomIo) trên PostgreSQL 18.7 cho cả journal lẫn ví. Mỗi ca dùng phòng, người chơi và ô riêng.
 */
class RoomFaultIsolationTest {

    private static final long GAME = 1;
    private static final int VIN = 1;
    private static final long BET = 100;
    private static final long TTL_MS = 1_500;
    private static final long RENEW_MS = 200;
    private static final Uuid7Generator IDS = Uuid7Generator.system();
    private static final long DEADLINE = Clock.system().millis() + TimeUnit.HOURS.toMillis(1);
    private static final PostgreSQLContainer PG = BznContainers.postgres();
    private static HikariDataSource journalDb;
    private static HikariDataSource walletDb;
    private static JdbcJournalStore journal;
    private static PgWalletService wallet;

    private final List<RuntimeNode> nodes = new ArrayList<>();
    private final List<String> stops = new CopyOnWriteArrayList<>();
    private final List<Throwable> errors = new CopyOnWriteArrayList<>();

    @BeforeAll
    static void start() throws Exception {
        PG.start();
        journalDb = dataSource(PG.getDatabaseName(), 2_000);
        try (var c = journalDb.getConnection(); var s = c.createStatement()) {
            s.execute("CREATE DATABASE fault_wallet");
        }
        JournalSchema.migrate(journalDb);
        journal = new JdbcJournalStore(journalDb);
        walletDb = dataSource("fault_wallet", 3_000);
        WalletSchema.migrate(walletDb);
        try (var c = walletDb.getConnection(); var s = c.createStatement()) {
            s.execute("SELECT bzn_wallet_open_aggregate(2, 1, 1, true)");
            s.execute("SELECT bzn_wallet_open_aggregate(6, 1, 1, true)");
            s.execute("SELECT bzn_wallet_open_players(1, 40, 1, 1000, bzn_wallet_account_id(6, 1, 1))");
        }
        wallet = new PgWalletService(walletDb, PgWalletService.Config.defaults("fault-wallet").withLanes(1),
                Clock.system(), null);
        wallet.start();
    }

    @AfterAll
    static void stopAll() {
        if (wallet != null) {
            wallet.close();
        }
        if (walletDb != null) walletDb.close();
        if (journalDb != null) journalDb.close();
        PG.stop();
    }

    @AfterEach
    void closeNodes() {
        for (RuntimeNode node : nodes.reversed()) {
            node.close();
        }
        nodes.clear();
    }

    @Test
    void ingressBoundsHotRoomRechecksEachSessionAndDoesNotLoopForwardedMessages() throws Exception {
        long hot = 2871, healthy = 2872, remote = 2873;
        for (long id : List.of(hot, healthy, remote)) journal.createRoom(id);
        journal.fence(remote, "elsewhere", 0);
        var a = node("access-node", "access", journal,
                Map.of(hot, new TestRules(60_000), healthy, new TestRules(60_000)));
        var release = new CompletableFuture<Void>();
        var gate = new FlakyStore(journal);
        gate.beforeAccess = keys -> {
            if (keys.getFirst().roomId() == hot) release.orTimeout(8, TimeUnit.SECONDS).join();
        };
        var live = new AtomicBoolean(true);
        try (var broker = BznContainers.nats()) {
            broker.start();
            openRound(a, hot);
            openRound(a, healthy);
            var bus = Nats.connect(BznContainers.natsUrl(broker));
            try (var ingress = new RoomIngress(bus, gate, List.of(hot, healthy, remote), a, live::get);
                 var c = journalDb.getConnection(); var s = c.createStatement()) {
                var timeout = Duration.ofSeconds(4);
                var headers = new Headers().add(NatsHeaders.USER, "2874").add(NatsHeaders.ISSUED_MS, "20");
                var join = Envelope.newBuilder().setOp(SystemOp.SYSTEM_OP_ROOM_JOIN_VALUE);
                byte[] blocked = join.setRoom(hot).build().toByteArray();
                byte[] ok = join.setRoom(healthy).build().toByteArray();
                byte[] moved = join.setRoom(remote).build().toByteArray();
                bus.flush(timeout);
                try {
                    for (int i = 0; i < 128; i++) bus.requestWithTimeout(Subjects.roomIn(hot), headers, blocked, timeout);
                    var rejected = bus.requestWithTimeout(Subjects.roomIn(hot), headers, blocked, timeout).get();
                    assertThat(Envelope.parseFrom(rejected.getData()).getError().getCode())
                            .isEqualTo(ErrorCode.ERROR_CODE_RATE_LIMITED);
                    assertThat(ingress.requests()).isEqualTo(128);
                    var served = bus.requestWithTimeout(Subjects.roomIn(healthy), headers, ok, timeout).get();
                    assertThat(Envelope.parseFrom(served.getData()).hasError()).isFalse();
                } finally {
                    release.complete(null);
                }
                s.execute("INSERT INTO player_access VALUES(2874,false,20)");
                var denied = bus.requestWithTimeout(RoundRoomRouter.nodeSubject(healthy, a.node()), headers, ok, timeout).get();
                assertThat(Envelope.parseFrom(denied.getData()).getError().getCode())
                        .isEqualTo(ErrorCode.ERROR_CODE_PERMISSION_DENIED);
                var stale = bus.requestWithTimeout(RoundRoomRouter.nodeSubject(remote, a.node()), headers, moved, timeout).get();
                assertThat(Envelope.parseFrom(stale.getData()).getError().getCode()).isEqualTo(ErrorCode.ERROR_CODE_ROOM_MOVED);
                assertThat(ingress.forwarded()).isZero();
                live.set(false);
                var stopped = bus.requestWithTimeout(Subjects.roomIn(healthy), headers, ok, timeout).get();
                assertThat(Envelope.parseFrom(stopped.getData()).getError().getCode())
                        .isEqualTo(ErrorCode.ERROR_CODE_UNAVAILABLE);
            } finally {
                bus.close();
            }
        }
    }

    @Test
    void drawFaultIsolatesOnlyThatRoomAndTheFixedNodeFinishesItOnce() throws Exception {
        long faulty = 71;
        long healthy = 72;
        journal.createRoom(faulty);
        journal.createRoom(healthy);
        var rules = Map.of(faulty, new TestRules(5_000), healthy, new TestRules(5_000));
        rules.get(faulty).drawFails.set(true);
        rules.get(healthy).acceptsBroken.set(true);
        RuntimeNode a = node("draw-a", "draw", journal, rules);

        long round = openRound(a, faulty);
        UUID win = held(a, faulty, round, 1, 1);
        UUID lose = held(a, faulty, round, 2, 2);
        long otherRound = openRound(a, healthy);
        // Luật lỗi khi xét đầu vào của một lệnh chỉ từ chối lệnh đó; phòng vẫn nhận cược khác.
        assertThat(bet(a, healthy, new PlaceBet(IDS.next(), otherRound, 3, VIN, BET, 9)).get(10, TimeUnit.SECONDS)
                .status()).isEqualTo(BetStatus.UNAVAILABLE);
        UUID other = held(a, healthy, otherRound, 3, 1);

        until(() -> phase(a, faulty) == RoomHost.Phase.FAULTED);
        long epoch = journal.head(faulty).orElseThrow().ownerEpoch();
        assertThat(read(a, faulty, RoomHost::faultStage)).isEqualTo("round.draw");
        until(() -> !faulted(faulty).isEmpty());
        assertThat(faulted(faulty)).containsExactly(new Fault("round.draw", epoch, "draw-a"));
        // Không báo sẵn sàng giả: cửa cược đóng, lệnh mới nhận "chưa phục vụ được" để gửi lại sau.
        assertThat(read(a, faulty, RoomHost::betsOpen)).isFalse();
        assertThat(bet(a, faulty, new PlaceBet(IDS.next(), round, 4, VIN, BET, 1)).get(10, TimeUnit.SECONDS).status())
                .isEqualTo(BetStatus.UNAVAILABLE);
        assertThat(resultsInFirstRound(faulty)).isZero();
        // Phần đã chốt còn nguyên: tiền vẫn đang giữ, không bị huỷ hay trả.
        assertThat(transaction(win)).isEqualTo(new Tx(TxState.PENDING, BET));
        assertThat(transaction(lose)).isEqualTo(new Tx(TxState.PENDING, BET));

        // Phòng khác trên cùng node vẫn chạy hết ván.
        until(() -> transaction(other).state() == TxState.POSTED);
        // Không ai nhận lại phòng lỗi: qua hai lần hạn lease vẫn đúng chủ, đúng thế hệ, không dừng, không rút lại.
        Thread.sleep(2 * TTL_MS);
        assertThat(journal.head(faulty).orElseThrow().ownerEpoch()).isEqualTo(epoch);
        assertThat(phase(a, faulty)).isEqualTo(RoomHost.Phase.FAULTED);
        assertThat(stops).noneMatch(s -> s.contains(":" + faulty + ":"));
        assertThat(rules.get(faulty).draws).hasValue(1);

        // Sửa luật rồi thay node: chủ mới đọc lại journal và chốt mỗi vé đúng một lần.
        rules.get(faulty).drawFails.set(false);
        close(a);
        RuntimeNode b = node("draw-b", "draw", journal, rules);
        until(() -> count(faulty, BetRoomCodec.BET_SETTLED) == 2, 30);
        assertThat(phase(b, faulty)).isEqualTo(RoomHost.Phase.SERVING);
        assertThat(resultsInFirstRound(faulty)).isEqualTo(1);
        assertThat(count(faulty, BetRoomCodec.SETTLEMENT)).isEqualTo(2);
        assertThat(transaction(win)).isEqualTo(new Tx(TxState.POSTED, BET));
        assertThat(transaction(Uuid7.derive(win, "win"))).isEqualTo(new Tx(TxState.COMMITTED, 2 * BET));
        assertThat(transaction(lose)).isEqualTo(new Tx(TxState.POSTED, BET));
        assertThat(transaction(Uuid7.derive(lose, "win"))).isNull();
        assertBalance(1, 1_100);
        assertBalance(2, 900);
        assertBalance(3, 1_100);
        assertThat(faulted(faulty)).isEmpty(); // thế hệ mới không còn bị cô lập; bản ghi cũ là lịch sử
        assertThat(faultHistory(faulty)).isEqualTo(1);
        assertBalancedLedger();
        assertThat(errors).isEmpty();
    }

    @Test
    void payoutFaultOnTheSecondTicketKeepsTheResultAndSettlesEveryTicketOnce() throws Exception {
        long room = 73;
        journal.createRoom(room);
        var rules = Map.of(room, new TestRules(5_000));
        rules.get(room).payoutFailsOnCall.set(2);
        RuntimeNode a = node("payout-a", "payout", journal, rules);
        long round = openRound(a, room);
        List<UUID> tickets = List.of(held(a, room, round, 11, 1), held(a, room, round, 12, 2),
                held(a, room, round, 13, 1));

        until(() -> phase(a, room) == RoomHost.Phase.FAULTED);
        assertThat(read(a, room, RoomHost::faultStage)).isEqualTo("round.payout");
        int result = read(a, room, h -> h.ledger().resultValue());
        assertThat(resultsInFirstRound(room)).isEqualTo(1);
        until(() -> !faulted(room).isEmpty());
        assertThat(count(room, BetRoomCodec.BET_SETTLED)).isZero();
        for (UUID ticket : tickets) {
            assertThat(transaction(ticket)).isEqualTo(new Tx(TxState.PENDING, BET));
        }

        rules.get(room).payoutFailsOnCall.set(0);
        close(a);
        RuntimeNode b = node("payout-b", "payout", journal, rules);
        // Chủ mới có thể ghi đủ ba dòng trước khi công bố phòng sau khôi phục.
        until(() -> count(room, BetRoomCodec.BET_SETTLED) == 3 && phase(b, room) == RoomHost.Phase.SERVING, 30);
        // Kết quả đã ghi được giữ: không rút lại, không đổi.
        int kept = read(b, room, h -> h.ledger().resultValue());
        assertThat(kept).isEqualTo(result);
        assertThat(resultsInFirstRound(room)).isEqualTo(1);
        assertThat(rules.get(room).draws).hasValue(1);
        assertThat(count(room, BetRoomCodec.SETTLEMENT)).isEqualTo(3);
        for (UUID ticket : tickets) {
            assertThat(transaction(ticket)).isEqualTo(new Tx(TxState.POSTED, BET));
        }
        assertThat(transaction(Uuid7.derive(tickets.get(0), "win"))).isEqualTo(new Tx(TxState.COMMITTED, 2 * BET));
        assertThat(transaction(Uuid7.derive(tickets.get(1), "win"))).isNull();
        assertThat(transaction(Uuid7.derive(tickets.get(2), "win"))).isEqualTo(new Tx(TxState.COMMITTED, 2 * BET));
        assertBalance(11, 1_100);
        assertBalance(12, 900);
        assertBalance(13, 1_100);
        assertBalancedLedger();
        assertThat(errors).isEmpty();
    }

    @Test
    void negativePayoutFaultsTheRoomBeforeSettlement() throws Exception {
        long room = 79;
        journal.createRoom(room);
        var rules = new TestRules(3_000);
        rules.negativePayout = true;
        RuntimeNode a = node("negative-a", "negative", journal, Map.of(room, rules));
        UUID ticket = held(a, room, openRound(a, room), 39, 1);

        until(() -> phase(a, room) == RoomHost.Phase.FAULTED);
        assertThat(read(a, room, RoomHost::faultStage)).isEqualTo("round.payout");
        until(() -> !faulted(room).isEmpty());
        assertThat(resultsInFirstRound(room)).isEqualTo(1);
        assertThat(count(room, BetRoomCodec.SETTLEMENT)).isZero();
        assertThat(transaction(ticket)).isEqualTo(new Tx(TxState.PENDING, BET));
        assertThat(rules.payouts).hasValue(1);
        assertBalancedLedger();
    }

    @Test
    void handoffSnapshotThatKeepsFailingDoesNotHangTheRoom() throws Exception {
        String from = "snap-a";
        String to = "snap-b";
        long room = LongStream.range(80, 200).filter(r -> Rendezvous.winner(r, List.of(from, to)).equals(to))
                .findFirst().orElseThrow();
        journal.createRoom(room);
        var rules = Map.of(room, new TestRules(300));
        var flaky = new FlakyStore(journal);
        flaky.failSnapshots = true;
        RuntimeNode a = node(from, "snap", flaky, rules);
        until(() -> phase(a, room) == RoomHost.Phase.SERVING);
        long epoch = journal.head(room).orElseThrow().ownerEpoch();

        RuntimeNode b = node(to, "snap", journal, rules); // b thắng băm rendezvous: a phải trao phòng
        until(() -> stops.contains(from + ":" + room + ":HANDED_OFF"), 30);
        until(() -> phase(b, room) == RoomHost.Phase.SERVING, 30);
        assertThat(flaky.snapshotAttempts.get()).isGreaterThanOrEqualTo(10);
        assertThat(journal.latestSnapshot(room, Long.MAX_VALUE)).isEmpty(); // chủ mới phục hồi từ journal
        assertThat(journal.head(room).orElseThrow().ownerEpoch()).isGreaterThan(epoch);
        long round = read(b, room, h -> h.ledger().round());
        until(() -> read(b, room, h -> h.ledger().round()) > round, 30);
        assertThat(faulted(room)).isEmpty();
        assertThat(errors).isEmpty();
    }

    @Test
    void unexpectedJournalErrorFaultsTheRoomInsteadOfLeavingABetHanging() throws Exception {
        long room = 74;
        journal.createRoom(room);
        var rules = Map.of(room, new TestRules(10_000));
        var flaky = new FlakyStore(journal);
        flaky.faultRecordFailures.set(1); // lần ghi lỗi cô lập đầu tiên gặp kho tạm lỗi: phải thử lại, không bỏ cuộc
        RuntimeNode a = node("append-a", "append", flaky, rules);
        long round = openRound(a, room);
        flaky.appendFailure = new IllegalStateException("lỗi lập trình trong kho journal");

        BetReply reply = bet(a, room, new PlaceBet(IDS.next(), round, 21, VIN, BET, 1)).get(10, TimeUnit.SECONDS);
        assertThat(reply.status()).isEqualTo(BetStatus.UNAVAILABLE);
        assertThat(phase(a, room)).isEqualTo(RoomHost.Phase.FAULTED);
        assertThat(read(a, room, RoomHost::faultStage)).isEqualTo("journal.append");
        until(() -> faulted(room).stream().anyMatch(f -> f.stage().equals("journal.append")));
        assertThat(flaky.faultRecordAttempts.get()).isGreaterThanOrEqualTo(2);
        assertBalance(21, 1_000); // ý định chưa ghi nên chưa giữ tiền
        assertThat(errors).isEmpty();
    }

    @Test
    void lostReplyDoesNotFaultTheRoomAndTheSameActionGetsItsAnswer() throws Exception {
        long room = 76;
        journal.createRoom(room);
        var rules = Map.of(room, new TestRules(10_000));
        var failNext = new AtomicInteger(1);
        BiConsumer<Object, RoomHost.Reply> replies = (target, reply) -> {
            if (failNext.getAndDecrement() > 0) {
                throw new IllegalStateException("kênh trả lời đã đóng");
            }
            RoundRoomRoutes.reply(target, reply);
        };
        RuntimeNode a = node("reply-a", "reply", journal, rules, replies, port(), host -> { });
        long round = openRound(a, room);
        var cmd = new PlaceBet(IDS.next(), round, 22, VIN, BET, 1);

        CompletableFuture<BetReply> lost = bet(a, room, cmd);
        until(() -> read(a, room, h -> h.ledger().byAction(cmd.actionId())
                .map(b -> b.status() == BetLedger.Status.HELD).orElse(false)));
        assertThat(lost).isNotDone();
        assertThat(phase(a, room)).isEqualTo(RoomHost.Phase.SERVING);
        BetReply again = bet(a, room, cmd).get(10, TimeUnit.SECONDS);
        assertThat(again.status()).isEqualTo(BetStatus.HELD);
        assertThat(transaction(again.transferId())).isEqualTo(new Tx(TxState.PENDING, BET));
        assertThat(faulted(room)).isEmpty();
        assertThat(errors).isEmpty();
    }

    @Test
    void unhandledErrorOnTheRoomMailboxFaultsOnlyThatRoom() throws Exception {
        long room = 77;
        journal.createRoom(room);
        var rules = Map.of(room, new TestRules(10_000));
        RuntimeNode a = node("unhandled-a", "unhandled", journal, rules);
        long round = openRound(a, room);
        var failure = new IllegalStateException("lỗi lập trình\0trong phòng"); // vẫn phải ghi được room_fault
        handle(a, room).orElseThrow().submit(host -> {
            throw failure;
        });

        until(() -> phase(a, room) == RoomHost.Phase.FAULTED);
        assertThat(read(a, room, RoomHost::faultStage)).isEqualTo("room.unhandled");
        assertThat(errors).containsExactly(failure); // vẫn báo cho bộ ghi lỗi của node
        until(() -> faulted(room).stream().anyMatch(f -> f.stage().equals("room.unhandled")));
        assertThat(bet(a, room, new PlaceBet(IDS.next(), round, 24, VIN, BET, 1)).get(10, TimeUnit.SECONDS).status())
                .isEqualTo(BetStatus.UNAVAILABLE);
        assertBalance(24, 1_000);
    }

    @Test
    void presentationErrorDoesNotFaultTheRoom() throws Exception {
        long room = 75;
        journal.createRoom(room);
        var rules = Map.of(room, new TestRules(3_000));
        var published = new AtomicInteger();
        Consumer<RoomHost> broken = host -> {
            published.incrementAndGet();
            throw new IllegalArgumentException("bản tin trạng thái quá lớn");
        };
        RuntimeNode a = node("view-a", "view", journal, rules, RoundRoomRoutes::reply, port(), broken);
        long round = openRound(a, room);
        UUID ticket = held(a, room, round, 25, 1);

        // Phát trạng thái lỗi ở mọi lần, nhưng ván vẫn chạy hết và chốt đúng tiền.
        // Ghi ví và xử lý phản hồi trong phòng là hai bước. Giữ nguyên hạn chung cho cả hai.
        until(() -> transaction(ticket).state() == TxState.POSTED && phase(a, room) == RoomHost.Phase.SERVING, 30);
        assertThat(published.get()).isGreaterThan(1);
        assertThat(phase(a, room)).isEqualTo(RoomHost.Phase.SERVING);
        assertThat(faulted(room)).isEmpty();
        assertBalance(25, 1_100);
        assertBalancedLedger();
        assertThat(errors).isEmpty();
    }

    @Test
    void walletReplyArrivingAfterTheFaultIsIgnoredAndTheNewOwnerHoldsExactlyOnce() throws Exception {
        long room = 78;
        journal.createRoom(room);
        var rules = Map.of(room, new TestRules(10_000));
        var gated = new GatedWallet(port());
        RuntimeNode a = node("late-a", "late", journal, rules, RoundRoomRoutes::reply, gated, host -> { });
        long round = openRound(a, room);
        var cmd = new PlaceBet(IDS.next(), round, 31, VIN, BET, 1);

        CompletableFuture<BetReply> first = bet(a, room, cmd);
        until(() -> gated.holdsStarted.get() == 1); // ý định đã ghi journal, lệnh giữ tiền đang ở ví
        handle(a, room).orElseThrow().submit(host -> host.fault("test.manual",
                new IllegalStateException("cô lập khi ví đang xử lý")));
        assertThat(first.get(10, TimeUnit.SECONDS).status()).isEqualTo(BetStatus.UNAVAILABLE);
        UUID transfer = read(a, room, h -> h.ledger().byAction(cmd.actionId()).orElseThrow().intent().transferId());

        // Ví trả lời muộn, sau khi phòng đã bị cô lập: tiền đã giữ ở ví nhưng phòng không ghi gì thêm.
        gated.gate.countDown();
        until(() -> gated.holdsDone.get() == 1);
        assertThat(transaction(transfer)).isEqualTo(new Tx(TxState.PENDING, BET));
        Thread.sleep(300);
        assertThat(count(room, BetRoomCodec.BET_HELD)).isZero();
        assertThat(phase(a, room)).isEqualTo(RoomHost.Phase.FAULTED);

        // Chủ mới hỏi lại ví với cùng mã: ví chống trùng, giữ đúng một lần; client gửi lại cùng actionId nhận cùng vé.
        close(a);
        RuntimeNode b = node("late-b", "late", journal, rules);
        BetReply again = bet(b, room, cmd, 30).get(10, TimeUnit.SECONDS);
        assertThat(again.status()).isEqualTo(BetStatus.HELD);
        assertThat(again.transferId()).isEqualTo(transfer);
        until(() -> count(room, BetRoomCodec.BET_SETTLED) == 1, 30);
        assertThat(count(room, BetRoomCodec.BET_HELD)).isEqualTo(1);
        assertThat(transaction(transfer)).isEqualTo(new Tx(TxState.POSTED, BET));
        assertBalance(31, 1_100);
        assertBalancedLedger();
        assertThat(errors).isEmpty();
    }

    // ---------------------------------------------------------------- dựng node và đọc trạng thái

    private RuntimeNode node(String name, String cell, JournalStore store, Map<Long, TestRules> rules) {
        return node(name, cell, store, rules, RoundRoomRoutes::reply, port(), host -> { });
    }

    private RuntimeNode node(String name, String cell, JournalStore store, Map<Long, TestRules> rules,
                             BiConsumer<Object, RoomHost.Reply> replies, WalletPort port, Consumer<RoomHost> events) {
        var node = new RuntimeNode(new NodeAgent.Config(name, TTL_MS, RENEW_MS), cell, store,
                id -> new RuntimeNode.RoomConfig(rules.get(id), port, events), replies,
                (from, room, reason) -> stops.add(from + ":" + room + ":" + reason), errors::add, () -> true,
                rules.keySet());
        nodes.add(node);
        node.start();
        return node;
    }

    private static WalletPort port() {
        return RoundWallet.withSettlementDeadlines(wallet, GAME, round -> DEADLINE);
    }

    private void close(RuntimeNode node) {
        nodes.remove(node);
        node.close();
    }

    private static Optional<HostHandle> handle(RuntimeNode node, long room) {
        return node.route(room).orTimeout(5, TimeUnit.SECONDS).join();
    }

    private static <T> T read(RuntimeNode node, long room, Function<RoomHost, T> action) {
        HostHandle h = handle(node, room).orElseThrow(() -> new AssertionError("phòng " + room + " không ở "
                + node.node()));
        var out = new CompletableFuture<T>();
        h.submit(host -> out.complete(action.apply(host)));
        return out.orTimeout(5, TimeUnit.SECONDS).join();
    }

    private static RoomHost.Phase phase(RuntimeNode node, long room) {
        return handle(node, room).isPresent() ? read(node, room, RoomHost::phase) : null;
    }

    /** Đợi node phục vụ phòng (chủ mới vừa nhận) rồi đặt cược. */
    private static CompletableFuture<BetReply> bet(RuntimeNode node, long room, PlaceBet cmd, int seconds)
            throws InterruptedException {
        until(() -> phase(node, room) == RoomHost.Phase.SERVING, seconds);
        return bet(node, room, cmd);
    }

    private static CompletableFuture<BetReply> bet(RuntimeNode node, long room, PlaceBet cmd) {
        var reply = new CompletableFuture<BetReply>();
        HostHandle h = handle(node, room).orElseThrow();
        h.submit(host -> host.placeBet(cmd, (RoundRoomRoutes.ReplyTo) r -> reply.complete((BetReply) r)));
        return reply;
    }

    private static long openRound(RuntimeNode node, long room) throws InterruptedException {
        until(() -> phase(node, room) == RoomHost.Phase.SERVING && read(node, room, RoomHost::betsOpen));
        return read(node, room, h -> h.ledger().round());
    }

    private static UUID held(RuntimeNode node, long room, long round, long user, int selection) throws Exception {
        BetReply reply = bet(node, room, new PlaceBet(IDS.next(), round, user, VIN, BET, selection))
                .get(10, TimeUnit.SECONDS);
        assertThat(reply.status()).isEqualTo(BetStatus.HELD);
        return reply.transferId();
    }

    private static List<JournalEntry> events(long room) {
        return journal.readAfter(room, 0);
    }

    private static long count(long room, short kind) {
        return events(room).stream().filter(e -> e.kind() == kind).count();
    }

    /** Số lần ghi kết quả của ván đầu tiên (trước lần mở ván kế tiếp). */
    private static long resultsInFirstRound(long room) {
        return events(room).stream().takeWhile(e -> e.kind() != BetRoomCodec.ROUND_OPENED)
                .filter(e -> e.kind() == BetRoomCodec.ROUND_RESULT).count();
    }

    private record Fault(String stage, long epoch, String node) {
    }

    private static List<Fault> faulted(long room) {
        try (var c = journalDb.getConnection(); var ps = c.prepareStatement(
                "SELECT stage, owner_epoch, node_id FROM room_faulted WHERE room_id = ?")) {
            ps.setLong(1, room);
            try (var rs = ps.executeQuery()) {
                var out = new ArrayList<Fault>();
                while (rs.next()) {
                    out.add(new Fault(rs.getString(1), rs.getLong(2), rs.getString(3)));
                }
                return out;
            }
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    private static int faultHistory(long room) throws SQLException {
        try (var c = journalDb.getConnection(); var ps = c.prepareStatement(
                "SELECT count(*) FROM room_fault WHERE room_id = ?")) {
            ps.setLong(1, room);
            try (var rs = ps.executeQuery()) {
                rs.next();
                return rs.getInt(1);
            }
        }
    }

    // ---------------------------------------------------------------- ví

    private record Tx(TxState state, long amount) {
    }

    private static Tx transaction(UUID transfer) {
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

    private static void assertBalance(long user, long available) throws Exception {
        assertThat(wallet.balances(user).get(6, TimeUnit.SECONDS)).singleElement().satisfies(balance -> {
            assertThat(balance.currency()).isEqualTo(VIN);
            assertThat(balance.available()).isEqualTo(available);
            assertThat(balance.held()).isZero();
        });
    }

    private static void assertBalancedLedger() throws SQLException {
        try (var c = walletDb.getConnection(); var s = c.createStatement(); var r = s.executeQuery(
                "SELECT tx_id FROM ledger_entry GROUP BY tx_id, currency HAVING sum(amount) <> 0")) {
            assertThat(r.next()).isFalse();
        }
    }

    private static void until(BooleanSupplier condition) throws InterruptedException {
        until(condition, 20);
    }

    private static void until(BooleanSupplier condition, int seconds) throws InterruptedException {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds);
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() >= end) {
                throw new AssertionError("không thấy trạng thái mong đợi sau " + seconds + " giây");
            }
            Thread.sleep(20);
        }
    }

    // Giống RoomMain và WalletMain, tái sử dụng kết nối. Tránh mở phiên PostgreSQL mới
    // cho từng nhịp gia hạn và mỗi lần kiểm tra trạng thái cách nhau 20 ms trên máy ít CPU.
    private static HikariDataSource dataSource(String db, int waitMillis) {
        var ds = new PGSimpleDataSource();
        ds.setURL(PG.getJdbcUrl());
        ds.setDatabaseName(db);
        ds.setUser(PG.getUsername());
        ds.setPassword(PG.getPassword());
        ds.setConnectTimeout(3);
        ds.setSocketTimeout(3);
        var config = new HikariConfig();
        config.setDataSource(ds);
        config.setMinimumIdle(0);
        config.setMaximumPoolSize(12);
        config.setConnectionTimeout(waitMillis);
        return new HikariDataSource(config);
    }

    /** Luật thử: cửa 1 thắng (trả gấp đôi), cửa 2 thua. Lỗi bật/tắt được để mô phỏng bản luật hỏng rồi bản đã sửa. */
    static final class TestRules implements RoundRules {
        private final long bettingMillis;
        final AtomicBoolean drawFails = new AtomicBoolean();
        final AtomicBoolean acceptsBroken = new AtomicBoolean();
        boolean negativePayout;
        final AtomicInteger payoutFailsOnCall = new AtomicInteger();
        final AtomicInteger draws = new AtomicInteger();
        final AtomicInteger payouts = new AtomicInteger();

        TestRules(long bettingMillis) {
            this.bettingMillis = bettingMillis;
        }

        @Override
        public int version() {
            return 1;
        }

        @Override
        public long bettingMillis() {
            return bettingMillis;
        }

        @Override
        public boolean accepts(int selection, long amount) {
            if (acceptsBroken.get() && selection == 9) {
                throw new IllegalStateException("luật hỏng khi xét cửa 9");
            }
            return (selection == 1 || selection == 2) && amount > 0;
        }

        @Override
        public int draw() {
            draws.incrementAndGet();
            if (drawFails.get()) {
                throw new IllegalStateException("bộ rút kết quả hỏng");
            }
            return 1;
        }

        @Override
        public long payout(BetIntent bet, int result) {
            if (payouts.incrementAndGet() == payoutFailsOnCall.get()) {
                throw new ArithmeticException("tính thưởng hỏng ở vé thứ hai");
            }
            if (negativePayout) {
                return -1;
            }
            return bet.selection() == result ? 2 * bet.amount() : 0;
        }
    }

    /** Kho journal bọc kho thật để gây lỗi lưu ảnh chụp hoặc lỗi bất ngờ khi ghi. */
    static final class FlakyStore implements JournalStore {
        private final JournalStore delegate;
        volatile Consumer<List<AccessKey>> beforeAccess = keys -> { };

        @Override public List<Access> accesses(List<AccessKey> keys) {
            beforeAccess.accept(keys);
            return delegate.accesses(keys);
        }

        volatile boolean failSnapshots;
        volatile RuntimeException appendFailure;
        final AtomicInteger snapshotAttempts = new AtomicInteger();
        final AtomicInteger faultRecordFailures = new AtomicInteger();
        final AtomicInteger faultRecordAttempts = new AtomicInteger();

        FlakyStore(JournalStore delegate) {
            this.delegate = delegate;
        }

        @Override
        public void createRoom(long roomId) {
            delegate.createRoom(roomId);
        }

        @Override
        public OptionalLong fence(long roomId, String node, long seenEpoch) {
            return delegate.fence(roomId, node, seenEpoch);
        }

        @Override
        public Optional<RoomHead> head(long roomId) {
            return delegate.head(roomId);
        }

        @Override
        public OptionalLong append(long roomId, long epoch, long expectedSeq, UUID recordId, short kind,
                                   byte[] payload) {
            RuntimeException failure = appendFailure;
            if (failure != null) {
                throw failure;
            }
            return delegate.append(roomId, epoch, expectedSeq, recordId, kind, payload);
        }

        @Override
        public Optional<RoomLoad> load(long roomId, long afterSeq) {
            return delegate.load(roomId, afterSeq);
        }

        @Override
        public boolean release(long roomId, String node, long epoch) {
            return delegate.release(roomId, node, epoch);
        }

        @Override
        public List<JournalEntry> readAfter(long roomId, long afterSeq) {
            return delegate.readAfter(roomId, afterSeq);
        }

        @Override
        public void saveSnapshot(long roomId, Snapshot snapshot) {
            if (failSnapshots) {
                snapshotAttempts.incrementAndGet();
                throw new IllegalStateException("kho ảnh chụp lỗi"); // lỗi bất ngờ, không phải lỗi kết nối
            }
            delegate.saveSnapshot(roomId, snapshot);
        }

        @Override
        public Optional<Snapshot> latestSnapshot(long roomId, long maxSeq) {
            return delegate.latestSnapshot(roomId, maxSeq);
        }

        @Override
        public void renewNode(String node, String cell, int ttlMillis) {
            delegate.renewNode(node, cell, ttlMillis);
        }

        @Override
        public List<String> liveNodes(String cell) {
            return delegate.liveNodes(cell);
        }

        @Override
        public List<RoomHead> roomsToClaim(String node) {
            return delegate.roomsToClaim(node);
        }

        @Override
        public void recordFault(long roomId, long epoch, String node, String stage, String detail) {
            faultRecordAttempts.incrementAndGet();
            if (faultRecordFailures.getAndDecrement() > 0) {
                throw new JournalUnavailableException(new SQLException("kho journal tạm lỗi"));
            }
            delegate.recordFault(roomId, epoch, node, stage, detail);
        }
    }

    /** Cổng ví giữ lệnh giữ tiền tới khi mở cổng: mô phỏng ví trả lời muộn, sau khi phòng đã bị cô lập. */
    static final class GatedWallet implements WalletPort {
        private final WalletPort delegate;
        final CountDownLatch gate = new CountDownLatch(1);
        final AtomicInteger holdsStarted = new AtomicInteger();
        final AtomicInteger holdsDone = new AtomicInteger();

        GatedWallet(WalletPort delegate) {
            this.delegate = delegate;
        }

        @Override
        public HoldOutcome hold(Journaled<BetIntent> intent) {
            holdsStarted.incrementAndGet();
            try {
                if (!gate.await(30, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("cổng ví không mở");
                }
                return delegate.hold(intent);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(e);
            } finally {
                holdsDone.incrementAndGet();
            }
        }

        @Override
        public boolean cancel(Journaled<ExcludeDecision> decision) {
            return delegate.cancel(decision);
        }

        @Override
        public SpinOutcome spin(Journaled<SpinIntent> intent) {
            return delegate.spin(intent);
        }

        @Override
        public SettlementOutcome settle(Journaled<SettlementDecision> decision) {
            return delegate.settle(decision);
        }
    }
}
