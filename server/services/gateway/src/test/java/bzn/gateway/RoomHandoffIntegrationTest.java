package bzn.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import bzn.cluster.node.HostHandle;
import bzn.cluster.node.NodeAgent;
import bzn.cluster.node.Rendezvous;
import bzn.cluster.room.BetIntent;
import bzn.cluster.room.BetRoomCodec;
import bzn.cluster.room.ExcludeDecision;
import bzn.cluster.room.HoldOutcome;
import bzn.cluster.room.Journaled;
import bzn.cluster.room.RoomHost;
import bzn.cluster.room.RoomHost.BetReply;
import bzn.cluster.room.RoomHost.BetStatus;
import bzn.cluster.room.RoomHost.Phase;
import bzn.core.id.Uuid7Generator;
import bzn.core.time.Clock;
import bzn.gateway.bus.NatsHeaders;
import bzn.gateway.bus.Subjects;
import bzn.gateway.support.RoomFenceGate;
import bzn.gateway.support.TestClient;
import bzn.gateway.support.TestKeys;
import bzn.journal.JdbcJournalStore;
import bzn.journal.JournalEntry;
import bzn.journal.JournalSchema;
import bzn.journal.RoomHead;
import bzn.protocol.client.v1alpha1.Envelope;
import bzn.protocol.client.v1alpha1.SystemOp;
import bzn.protocol.common.v1alpha1.Error;
import bzn.protocol.common.v1alpha1.ErrorCode;
import bzn.runtime.RuntimeNode;
import bzn.runtime.WalletPort;
import bzn.testkit.containers.BznContainers;
import bzn.wallet.WalletSchema;
import bzn.wallet.api.AccountIds;
import bzn.wallet.api.TxState;
import bzn.wallet.api.WalletRequest;
import bzn.wallet.api.WalletResult;
import bzn.wallet.api.WalletService;
import bzn.wallet.api.WalletStatus;
import bzn.wallet.pg.PgWalletService;
import com.google.protobuf.ByteString;
import io.nats.client.Connection;
import io.nats.client.Dispatcher;
import io.nats.client.Message;
import io.nats.client.Nats;
import java.nio.ByteBuffer;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.stream.LongStream;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** T-S1-7: cùng phiên WebSocket, trao phòng ở ranh giới ván và giữ đúng tiền trên sổ cái PostgreSQL thật. */
class RoomHandoffIntegrationTest {

    private static final String A = "node-a";
    private static final String B = "node-b";
    private static final long PLAYER = 21;
    private static final int VND = 1;
    private static final long GAME = 1;
    private static final long FUNDING = 1;
    private static final long INITIAL = 1_000;
    // Các mã và nội dung sau chỉ thuộc bài thử, không định nghĩa giao thức của trò chơi thật.
    private static final int OP_BET = 2001;
    private static final int OP_ROOM_MARKER = 2101;
    private static final Uuid7Generator IDS = Uuid7Generator.system();
    private static final Duration WAIT = Duration.ofSeconds(12);

    private final List<Throwable> failures = new CopyOnWriteArrayList<>();
    private final CompletableFuture<Phase> oldOwnerStopped = new CompletableFuture<>();

    @Test
    void ts1_7_sameSocketKeepsBetsThroughPlannedHandoff() throws Exception {
        try (PostgreSQLContainer pg = BznContainers.postgres(); GenericContainer<?> broker = BznContainers.nats()) {
            pg.start();
            broker.start();
            PGSimpleDataSource journalDs = dataSource(pg);
            PGSimpleDataSource walletDs = createWalletDatabase(pg, journalDs);
            JournalSchema.migrate(journalDs);
            JdbcJournalStore journal = new JdbcJournalStore(journalDs);
            RoomFenceGate fence = new RoomFenceGate(journal, B);
            String natsUrl = BznContainers.natsUrl(broker);
            PgWalletService.Config config = PgWalletService.Config.defaults("wallet-test").withLanes(1)
                    .withPartitions(AccountIds.partition(PLAYER));
            try (PgWalletService wallet = new PgWalletService(walletDs, config, Clock.system(), null)) {
                runWithNodes(journal, walletDs, fence, natsUrl, wallet);
            }
            assertThat(failures).isEmpty();
        }
    }

    private void runWithNodes(JdbcJournalStore journal, PGSimpleDataSource walletDs, RoomFenceGate fence,
                              String natsUrl, PgWalletService wallet) throws Exception {
        WalletPort walletPort = new TestWalletPort(wallet, Clock.system().millis() + 600_000);
        try (RuntimeNode a = node(A, fence, walletPort); RuntimeNode b = node(B, fence, walletPort)) {
            wallet.start();
            Connection nats = Nats.connect(natsUrl);
            try {
                exercise(natsUrl, nats, journal, walletDs, wallet, fence, a, b);
            } finally {
                fence.allowFence(); // giải chốt kể cả khi một khẳng định thất bại
                nats.close();
            }
        }
    }

    private void exercise(String natsUrl, Connection nats, JdbcJournalStore journal, PGSimpleDataSource walletDs,
                          WalletService wallet, RoomFenceGate fence, RuntimeNode a, RuntimeNode b) throws Exception {
        long room = LongStream.rangeClosed(1, 64)
                .filter(id -> B.equals(Rendezvous.winner(id, List.of(A, B)))).findFirst().orElseThrow();
        journal.createRoom(room);
        a.start();
        awaitRoom(a, room, 1, true);

        TestKeys keys = new TestKeys("handoff-test");
        GatewayConfig.Builder gatewayConfig = GatewayConfig.builder(natsUrl, keys.publicJwks());
        gatewayConfig.port = 0;
        gatewayConfig.ioThreads = 2;
        gatewayConfig.drainWaitMs = 0;
        try (RoomRequests requests = new RoomRequests(nats, journal, room, a, b);
             Gateway gateway = Gateway.start(gatewayConfig.build(), Clock.system());
             TestClient client = TestClient.connect(gateway.port())) {
            String session = client.login(keys.token(PLAYER, 60_000)).getSessionId();
            assertThat(client.call(SystemOp.SYSTEM_OP_ROOM_JOIN_VALUE, room, ByteString.EMPTY).hasError()).isFalse();
            Envelope before = roomMarker(nats, client, room, "before");
            ByteString firstBet = bet(1, 100);
            ByteString secondBet = bet(1, 125);
            UUID firstTransfer = place(client, room, firstBet);
            UUID secondTransfer = place(client, room, secondBet);
            assertThat(firstTransfer).isNotEqualTo(secondTransfer);
            Map<UUID, Long> firstRound = Map.of(firstTransfer, 100L, secondTransfer, 125L);
            assertMoney(wallet, walletDs, firstRound);

            advance(a, room);
            awaitRoom(a, room, 1, false);
            b.start();
            fence.awaitFence();
            assertThat(value(oldOwnerStopped)).isEqualTo(Phase.HANDED_OFF);
            RoomHead gap = journal.head(room).orElseThrow();
            assertThat(gap.ownerNode()).isNull();
            assertThat(gap.ownerEpoch()).isEqualTo(1);
            assertThat(journal.latestSnapshot(room, gap.lastSeq()).orElseThrow().seq()).isEqualTo(gap.lastSeq());
            assertThat(journal.readAfter(room, 0).getLast().kind()).isEqualTo(BetRoomCodec.HANDOFF_READY);

            // Chủ cũ đã nhả phòng, chủ mới chưa được rào. Không kết nối lại và không đăng nhập lại.
            assertThat(client.call(SystemOp.SYSTEM_OP_PING_VALUE, 0, ByteString.EMPTY).getOp())
                    .isEqualTo(SystemOp.SYSTEM_OP_PONG_VALUE);
            Envelope moved = client.call(OP_BET, room, firstBet);
            assertThat(moved.getError().getCode()).isEqualTo(ErrorCode.ERROR_CODE_ROOM_MOVED);
            Envelope during = roomMarker(nats, client, room, "during");
            assertThat(during.getSeq()).isEqualTo(before.getSeq() + 1);

            fence.allowFence();
            awaitRoom(b, room, 1, false);
            RoomHead after = journal.head(room).orElseThrow();
            assertThat(after.ownerNode()).isEqualTo(B);
            assertThat(after.ownerEpoch()).isEqualTo(gap.ownerEpoch() + 1);
            assertThat(place(client, room, firstBet)).isEqualTo(firstTransfer); // gửi lại đúng byte và đúng mã
            assertThat(place(client, room, secondBet)).isEqualTo(secondTransfer);
            assertMoney(wallet, walletDs, firstRound);

            advance(b, room);
            awaitRoom(b, room, 2, true);
            UUID nextTransfer = place(client, room, bet(2, 75));
            assertMoney(wallet, walletDs, Map.of(firstTransfer, 100L, secondTransfer, 125L, nextTransfer, 75L));
            Envelope end = roomMarker(nats, client, room, "after");
            assertThat(end.getSeq()).isEqualTo(during.getSeq() + 1);
            assertThat(client.awaitClosed(0)).isNull();
            assertThat(requests.seen).extracting(SeenRequest::session).containsOnly(session);
            assertThat(requests.seen).extracting(SeenRequest::op).containsExactly(
                    SystemOp.SYSTEM_OP_ROOM_JOIN_VALUE, OP_BET, OP_BET, OP_BET, OP_BET, OP_BET, OP_BET);
            assertThat(requests.seen).extracting(SeenRequest::owner).containsExactly(A, A, A, null, B, B, B);
            assertJournal(journal.readAfter(room, 0), firstTransfer, secondTransfer, nextTransfer);
        }
    }

    private static void assertJournal(List<JournalEntry> entries, UUID first, UUID second, UUID next) {
        assertThat(entries).extracting(JournalEntry::seq).containsExactlyElementsOf(
                LongStream.rangeClosed(1, entries.size()).boxed().toList());
        assertThat(entries).extracting(JournalEntry::recordId).doesNotHaveDuplicates();
        List<JournalEntry> intents = entries.stream().filter(e -> e.kind() == BetRoomCodec.BET_INTENT).toList();
        assertThat(intents).extracting(e -> BetRoomCodec.readIntent(e.payload()).transferId())
                .containsExactly(first, second, next);
        assertThat(intents).extracting(JournalEntry::epoch).containsExactly(1L, 1L, 2L);
        List<JournalEntry> held = entries.stream().filter(e -> e.kind() == BetRoomCodec.BET_HELD).toList();
        assertThat(held).extracting(e -> BetRoomCodec.readTransferId(e.payload())).containsExactly(first, second, next);
        assertThat(held).extracting(JournalEntry::epoch).containsExactly(1L, 1L, 2L);
    }

    private static void assertMoney(WalletService wallet, PGSimpleDataSource ds, Map<UUID, Long> expected)
            throws Exception {
        long total = expected.values().stream().mapToLong(Long::longValue).sum();
        assertThat(value(wallet.balances(PLAYER))).singleElement().satisfies(balance -> {
            assertThat(balance.currency()).isEqualTo(VND);
            assertThat(balance.available()).isEqualTo(INITIAL - total);
            assertThat(balance.held()).isEqualTo(total);
        });
        Map<UUID, Long> actual = new HashMap<>();
        try (var c = ds.getConnection(); PreparedStatement p = c.prepareStatement(
                "SELECT tx_id, state, amount FROM tx_registry WHERE debit_account = ? AND kind = 1")) {
            p.setObject(1, AccountIds.player(PLAYER, VND));
            try (var rs = p.executeQuery()) {
                while (rs.next()) {
                    assertThat(TxState.ofCode(rs.getInt(2))).isEqualTo(TxState.PENDING);
                    actual.put(rs.getObject(1, UUID.class), rs.getLong(3));
                }
            }
        }
        assertThat(actual).isEqualTo(expected);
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

    private static PGSimpleDataSource createWalletDatabase(PostgreSQLContainer pg, PGSimpleDataSource journalDs)
            throws SQLException {
        try (var c = journalDs.getConnection(); var s = c.createStatement()) {
            s.execute("CREATE DATABASE handoff_wallet");
        }
        PGSimpleDataSource ds = dataSource(pg);
        ds.setDatabaseName("handoff_wallet");
        WalletSchema.migrate(ds);
        try (var c = ds.getConnection();
             var aggregate = c.prepareStatement("SELECT bzn_wallet_open_aggregate(?, ?, ?, true)");
             var player = c.prepareStatement("SELECT bzn_wallet_open_players(?, ?, ?, ?, ?)")) {
            aggregate.setInt(3, VND);
            aggregate.setInt(1, AccountIds.HOUSE);
            aggregate.setLong(2, GAME);
            aggregate.execute();
            aggregate.setInt(1, AccountIds.EXTERNAL);
            aggregate.setLong(2, FUNDING);
            aggregate.execute();
            player.setLong(1, PLAYER);
            player.setLong(2, PLAYER);
            player.setInt(3, VND);
            player.setLong(4, INITIAL);
            player.setObject(5, AccountIds.external(FUNDING, VND));
            player.execute();
        }
        return ds;
    }

    private RuntimeNode node(String name, RoomFenceGate store, WalletPort wallet) {
        return new RuntimeNode(new NodeAgent.Config(name, 8_000, 150), "cell-test", store, wallet,
                (target, reply) -> ((ReplyTo) target).accept(reply),
                (from, room, phase) -> {
                    if (A.equals(from)) {
                        oldOwnerStopped.complete(phase);
                    }
                }, failures::add);
    }

    private static <T> T value(CompletableFuture<T> f) throws Exception {
        return f.get(WAIT.toMillis(), TimeUnit.MILLISECONDS);
    }

    private static <T> T read(HostHandle handle, Function<RoomHost, T> read) throws Exception {
        CompletableFuture<T> f = new CompletableFuture<>();
        handle.submit(host -> f.complete(read.apply(host)));
        return value(f);
    }

    private static void awaitRoom(RuntimeNode node, long room, long round, boolean open) throws Exception {
        long until = System.nanoTime() + WAIT.toNanos();
        do {
            var handle = value(node.route(room));
            if (handle.isPresent() && read(handle.get(), h -> h.phase() == Phase.SERVING
                    && h.ledger().round() == round && h.ledger().open() == open)) {
                return;
            }
            Thread.sleep(25);
        } while (System.nanoTime() < until);
        throw new AssertionError(node.node() + " chưa phục vụ phòng " + room + ", ván " + round + ", mở=" + open);
    }

    private static void advance(RuntimeNode node, long room) throws Exception {
        CompletableFuture<RoomHost.Reply> result = new CompletableFuture<>();
        value(node.route(room)).orElseThrow().submit(host -> host.advanceRound((ReplyTo) result::complete));
        assertThat(((RoomHost.RoundReply) value(result)).moved()).isFalse();
    }

    private static ByteString bet(long round, long amount) {
        UUID action = IDS.next();
        return ByteString.copyFrom(ByteBuffer.allocate(4 * Long.BYTES).putLong(action.getMostSignificantBits())
                .putLong(action.getLeastSignificantBits()).putLong(round).putLong(amount).flip());
    }

    private static UUID place(TestClient client, long room, ByteString request) {
        Envelope reply = client.call(OP_BET, room, request);
        assertThat(reply.hasError()).as("đặt cược: %s", reply.getError()).isFalse();
        return UUID.fromString(reply.getBody().toStringUtf8());
    }

    private static Envelope roomMarker(Connection nats, TestClient client, long room, String marker) {
        nats.publish(Subjects.roomOut(room), Envelope.newBuilder().setOp(OP_ROOM_MARKER).setRoom(room)
                .setBody(ByteString.copyFromUtf8(marker)).build().toByteArray());
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(4);
        for (long left; (left = until - System.nanoTime()) > 0; ) {
            Envelope event = client.nextEvent(Math.max(1L, TimeUnit.NANOSECONDS.toMillis(left)));
            if (event != null && event.getOp() == OP_ROOM_MARKER) {
                assertThat(event.getRoom()).isEqualTo(room);
                assertThat(event.getBody().toStringUtf8()).isEqualTo(marker);
                assertThat(event.getSeq()).isPositive();
                return event;
            }
        }
        throw new AssertionError("không nhận được sự kiện phòng: " + marker);
    }

    @FunctionalInterface
    private interface ReplyTo {
        void accept(RoomHost.Reply reply);
    }

    /** Chỉ dịch cổng S1 sang API S3, không tạo số dư hay chống trùng trong đồ thử. */
    private record TestWalletPort(WalletService wallet, long expiresAt) implements WalletPort {
        @Override
        public HoldOutcome hold(Journaled<BetIntent> record) {
            BetIntent bet = record.value();
            WalletResult r = wallet.submit(new WalletRequest.Hold(bet.transferId(), bet.userId(), bet.currency(),
                    GAME, bet.amount(), expiresAt)).orTimeout(5, TimeUnit.SECONDS).join();
            if ((r.status() == WalletStatus.OK || r.status() == WalletStatus.DUPLICATE) && r.state() == TxState.PENDING) {
                return HoldOutcome.HELD;
            }
            return r.status() == WalletStatus.INSUFFICIENT_FUNDS ? HoldOutcome.REJECTED : HoldOutcome.UNKNOWN;
        }

        @Override
        public boolean cancel(Journaled<ExcludeDecision> decision) {
            // Bài thử chỉ có vé đã giữ thành công, không cần nhánh loại vé.
            throw new UnsupportedOperationException("không huỷ vé trong kịch bản trao phòng");
        }
    }

    private record SeenRequest(int op, String session, String owner) {
    }

    /** Đầu nhận NATS chỉ dùng trong test: chọn chủ từ journal thật, không chứa logic sở hữu hoặc ghi tiền. */
    private final class RoomRequests implements AutoCloseable {
        private final Connection nats;
        private final Dispatcher dispatcher;
        private final JdbcJournalStore journal;
        private final long room;
        private final Map<String, RuntimeNode> nodes;
        private final List<SeenRequest> seen = new CopyOnWriteArrayList<>();

        private RoomRequests(Connection nats, JdbcJournalStore journal, long room, RuntimeNode a, RuntimeNode b)
                throws Exception {
            this.nats = nats;
            this.journal = journal;
            this.room = room;
            this.nodes = Map.of(A, a, B, b);
            dispatcher = nats.createDispatcher(this::onRequest);
            dispatcher.subscribe(Subjects.roomIn(room));
            nats.flush(Duration.ofSeconds(5));
        }

        private void onRequest(Message message) {
            try {
                Envelope request = Envelope.parseFrom(message.getData());
                String owner = journal.head(room).orElseThrow().ownerNode();
                seen.add(new SeenRequest(request.getOp(), message.getHeaders().getFirst(NatsHeaders.SESSION), owner));
                Optional<HostHandle> handle = owner == null ? Optional.empty() : value(nodes.get(owner).route(room));
                if (handle.isEmpty()) {
                    error(message, ErrorCode.ERROR_CODE_ROOM_MOVED);
                } else if (request.getOp() == SystemOp.SYSTEM_OP_ROOM_JOIN_VALUE) {
                    nats.publish(message.getReplyTo(), Envelope.getDefaultInstance().toByteArray());
                } else if (request.getOp() == OP_BET) {
                    ByteBuffer body = request.getBody().asReadOnlyByteBuffer();
                    UUID action = new UUID(body.getLong(), body.getLong());
                    long user = Long.parseUnsignedLong(message.getHeaders().getFirst(NatsHeaders.USER));
                    var bet = new RoomHost.PlaceBet(action, body.getLong(), user, VND, body.getLong());
                    handle.get().submit(host -> host.placeBet(bet, (ReplyTo) reply -> betReply(message, (BetReply) reply)));
                } else {
                    error(message, ErrorCode.ERROR_CODE_INVALID_ARGUMENT);
                }
            } catch (Exception e) {
                failures.add(e);
                error(message, ErrorCode.ERROR_CODE_INTERNAL);
            }
        }

        private void betReply(Message message, BetReply reply) {
            if (reply.status() == BetStatus.HELD) {
                nats.publish(message.getReplyTo(), Envelope.newBuilder()
                        .setBody(ByteString.copyFromUtf8(reply.transferId().toString())).build().toByteArray());
            } else if (reply.status() == BetStatus.MOVED) {
                error(message, ErrorCode.ERROR_CODE_ROOM_MOVED);
            } else {
                nats.publish(message.getReplyTo(), Envelope.newBuilder()
                        .setError(Error.newBuilder().setCode(ErrorCode.ERROR_CODE_INTERNAL)
                                .setMessage(reply.status().name())).build().toByteArray());
            }
        }

        private void error(Message message, ErrorCode code) {
            nats.publish(message.getReplyTo(), Envelope.newBuilder().setError(Error.newBuilder().setCode(code))
                    .build().toByteArray());
        }

        @Override
        public void close() {
            nats.closeDispatcher(dispatcher);
        }
    }
}
