package bzn.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import bzn.cell.RoundRoomRouter;
import bzn.cluster.node.Rendezvous;
import bzn.cluster.room.BetRoomCodec;
import bzn.cluster.room.HoldOutcome;
import bzn.core.id.Uuid7;
import bzn.core.id.Uuid7Generator;
import bzn.core.time.Clock;
import bzn.gateway.dev.CrashRoundNode;
import bzn.gateway.support.TestClient;
import bzn.gateway.support.TestKeys;
import bzn.journal.JdbcJournalStore;
import bzn.journal.JournalEntry;
import bzn.journal.JournalSchema;
import bzn.protocol.client.v1alpha1.Envelope;
import bzn.protocol.client.v1alpha1.RoundBetRequest;
import bzn.protocol.client.v1alpha1.RoundBetResponse;
import bzn.protocol.client.v1alpha1.RoundOp;
import bzn.protocol.client.v1alpha1.SystemOp;
import bzn.protocol.common.v1alpha1.Currency;
import bzn.protocol.common.v1alpha1.ErrorCode;
import bzn.testkit.containers.BznContainers;
import bzn.wallet.WalletSchema;
import bzn.wallet.api.AccountIds;
import bzn.wallet.api.TxState;
import bzn.wallet.api.WalletRequest;
import bzn.wallet.api.WalletStatus;
import bzn.wallet.pg.PgWalletService;
import com.google.protobuf.ByteString;
import io.nats.client.Connection;
import io.nats.client.Nats;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.stream.LongStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.postgresql.ds.PGSimpleDataSource;
import org.testcontainers.postgresql.PostgreSQLContainer;

class RoomProcessIntegrationTest {

    private static final String A = "crash.a";
    private static final String B = "standby.b";
    private static final long PLAYER = 21;
    private static final long GAME = 1;
    private static final long AMOUNT = 120;
    private static final int VIN = 1;
    private static final long ROOM = LongStream.rangeClosed(1, 64)
            .filter(room -> A.equals(Rendezvous.winner(room, List.of(A, B)))).findFirst().orElseThrow();
    private static final Clock CLOCK = Clock.system();
    private static final String[] DURABLE = {"postgres", "-c", "fsync=on", "-c", "synchronous_commit=on"};

    @Test
    @SuppressWarnings("try") // Router được kích hoạt trong constructor và đóng ở cuối khối.
    void resumesOnSameSocketAfterKillingOwnerWithCommittedHold(@TempDir Path logs) throws Exception {
        try (var journalPg = BznContainers.postgres().withCommand(DURABLE);
             var walletPg = BznContainers.postgres().withCommand(DURABLE);
             var broker = BznContainers.nats()) {
            journalPg.start();
            walletPg.start();
            broker.start();
            var journalDs = dataSource(journalPg);
            var walletDs = dataSource(walletPg);
            JournalSchema.migrate(journalDs);
            WalletSchema.migrate(walletDs);
            fund(walletDs);
            var store = new JdbcJournalStore(journalDs);
            store.createRoom(ROOM);
            String url = BznContainers.natsUrl(broker);
            var walletConfig = PgWalletService.Config.defaults("crash-proof").withLanes(1)
                    .withPartitions(AccountIds.partition(PLAYER));
            var nats = Nats.connect(url);
            try (var wallet = new PgWalletService(walletDs, walletConfig, CLOCK, null);
                 var router = new RoundRoomRouter(nats, store, ROOM)) {
                wallet.start();
                drill(logs, journalDs, walletDs, store, url, nats, wallet);
            } finally {
                nats.close();
            }
        }
    }

    private void drill(Path logs, PGSimpleDataSource journalDs, PGSimpleDataSource walletDs, JdbcJournalStore store,
                       String url, Connection nats, PgWalletService wallet) throws Exception {
        var committed = new CompletableFuture<UUID>();
        walletReceiver(nats, wallet, committed);
        nats.flush(Duration.ofSeconds(3));
        var keys = new TestKeys("crash-proof");
        var settings = GatewayConfig.builder(url, keys.publicJwks());
        settings.port = 0;
        settings.ioThreads = 2;
        settings.requestTimeoutMs = 500;
        try (var gateway = Gateway.start(settings.build(), CLOCK);
             var client = TestClient.connect(gateway.port());
             var io = Executors.newVirtualThreadPerTaskExecutor()) {
            client.login(keys.token(PLAYER, 60_000));
            Process a = startNode(logs, A, url, journalDs);
            try {
                await(Duration.ofSeconds(7), () -> !client.call(SystemOp.SYSTEM_OP_ROOM_JOIN_VALUE, ROOM,
                        ByteString.EMPTY).hasError(), "chủ A sẵn sàng");
                Process b = startNode(logs, B, url, journalDs);
                try {
                    await(Duration.ofSeconds(7), () -> store.liveNodes("crash-test").containsAll(List.of(A, B)),
                            "node dự phòng đã gia hạn lease");
                    var bet = RoundBetRequest.newBuilder().setActionId(Uuid7Generator.system().next().toString()).setRound(1)
                            .setCurrency(Currency.CURRENCY_VIN).setAmount(AMOUNT).build();
                    var pending = io.submit(() -> place(client, bet));
                    UUID transfer = committed.get(5, TimeUnit.SECONDS);
                    assertThat(store.head(ROOM).orElseThrow().ownerNode()).isEqualTo(A);
                    assertThat(store.readAfter(ROOM, 0)).extracting(JournalEntry::kind).containsExactly(BetRoomCodec.BET_INTENT);
                    long killedAt = CLOCK.nanos();
                    kill(a);
                    assertThat(pending.get(3, TimeUnit.SECONDS).getError().getCode())
                            .isEqualTo(ErrorCode.ERROR_CODE_OUTCOME_UNKNOWN);

                    var recovered = new CompletableFuture<Envelope>();
                    await(Duration.ofSeconds(10), () -> {
                        var reply = place(client, bet);
                        if (reply.hasError()) {
                            assertThat(reply.getError().getCode()).isIn(ErrorCode.ERROR_CODE_OUTCOME_UNKNOWN,
                                    ErrorCode.ERROR_CODE_ROOM_MOVED, ErrorCode.ERROR_CODE_UNAVAILABLE);
                            return false;
                        }
                        recovered.complete(reply);
                        return true;
                    }, "chủ B phục hồi và trả kết quả vé");
                    long recoveryMs = TimeUnit.NANOSECONDS.toMillis(CLOCK.nanos() - killedAt);
                    assertThat(recoveryMs).isLessThan(10_000);
                    assertThat(RoundBetResponse.parseFrom(recovered.join().getBody()).getTransferId())
                            .isEqualTo(transfer.toString());
                    assertThat(place(client, bet).getBody()).isEqualTo(recovered.join().getBody());
                    assertThat(client.awaitClosed(0)).isNull();

                    var head = store.head(ROOM).orElseThrow();
                    assertThat(head.ownerNode()).isEqualTo(B);
                    assertThat(head.ownerEpoch()).isEqualTo(2);
                    var events = store.readAfter(ROOM, 0);
                    assertThat(events).extracting(JournalEntry::kind).containsExactly(BetRoomCodec.BET_INTENT, BetRoomCodec.BET_HELD);
                    assertThat(events).extracting(JournalEntry::seq).containsExactly(1L, 2L);
                    assertThat(events).extracting(JournalEntry::epoch).containsExactly(1L, 2L);
                    var late = BetRoomCodec.held(Uuid7Generator.system().next(), transfer);
                    assertThat(store.append(ROOM, 1, head.lastSeq(), late.recordId(), late.kind(), late.payload())).isEmpty();
                    assertThat(store.readAfter(ROOM, 0)).containsExactlyElementsOf(events);
                    assertWallet(walletDs, wallet, transfer);
                    System.out.printf("P1.1 room recovery ms=%d lease_ms=%d journal=%d holds=1%n",
                            recoveryMs, CrashRoundNode.LEASE_MS, events.size());
                } finally {
                    kill(b);
                }
            } finally {
                kill(a);
            }
        }
    }

    private static Envelope place(TestClient client, RoundBetRequest bet) {
        return client.call(RoundOp.ROUND_OP_BET_VALUE, ROOM, bet.toByteString());
    }

    private static void walletReceiver(Connection nats, PgWalletService wallet, CompletableFuture<UUID> committed) {
        nats.createDispatcher(message -> {
            var bet = BetRoomCodec.readIntent(message.getData());
            var hold = new WalletRequest.Hold(bet.transferId(), bet.userId(), bet.currency(), GAME, bet.amount(),
                    Uuid7.timestampMillis(bet.transferId()) + Duration.ofDays(1).toMillis());
            wallet.submit(hold).whenComplete((reply, failure) -> {
                boolean held = failure == null && reply.state() == TxState.PENDING
                        && (reply.status() == WalletStatus.OK || reply.status() == WalletStatus.DUPLICATE);
                if (A.equals(message.getHeaders().getFirst(CrashRoundNode.NODE_HEADER))) {
                    if (held) {
                        committed.complete(hold.txId());
                    } else {
                        String status = reply == null ? "lỗi" : reply.status() + "/" + reply.state();
                        committed.completeExceptionally(new IllegalStateException("Ví chưa ghi giữ tiền: " + status, failure));
                    }
                } else {
                    var outcome = held ? HoldOutcome.HELD : HoldOutcome.UNKNOWN;
                    nats.publish(message.getReplyTo(), outcome.name().getBytes(StandardCharsets.US_ASCII));
                }
            });
        }).subscribe(CrashRoundNode.TEST_WALLET_HOLD);
    }

    private static PGSimpleDataSource dataSource(PostgreSQLContainer pg) {
        var ds = new PGSimpleDataSource();
        ds.setURL(pg.getJdbcUrl());
        ds.setUser(pg.getUsername());
        ds.setPassword(pg.getPassword());
        return ds;
    }

    private static Process startNode(Path logs, String id, String url, PGSimpleDataSource ds) throws Exception {
        var builder = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp", System.getProperty("java.class.path"), CrashRoundNode.class.getName(), id, url, Long.toString(ROOM))
                .redirectErrorStream(true).redirectOutput(logs.resolve(id + ".log").toFile());
        builder.environment().put("BZN_DRILL_JOURNAL_URL", ds.getURL());
        builder.environment().put("BZN_DRILL_JOURNAL_USER", ds.getUser());
        builder.environment().put("BZN_DRILL_JOURNAL_PASSWORD", ds.getPassword());
        return builder.start();
    }

    private static void kill(Process process) throws InterruptedException {
        if (process.isAlive()) {
            process.destroyForcibly();
            assertThat(process.waitFor(5, TimeUnit.SECONDS)).isTrue();
        }
    }

    private static void await(Duration timeout, BooleanSupplier condition, String description) throws InterruptedException {
        long deadline = CLOCK.nanos() + timeout.toNanos();
        do {
            if (condition.getAsBoolean()) {
                return;
            }
            Thread.sleep(50);
        } while (CLOCK.nanos() < deadline);
        throw new AssertionError("Hết thời gian chờ " + description);
    }

    private static void fund(PGSimpleDataSource ds) throws Exception {
        try (var conn = ds.getConnection(); var statement = conn.createStatement()) {
            statement.execute("SELECT bzn_wallet_open_aggregate(" + AccountIds.HOUSE + ", " + GAME + ", 1, true)");
            statement.execute("SELECT bzn_wallet_open_aggregate(" + AccountIds.EXTERNAL + ", " + GAME + ", 1, true)");
            statement.execute("SELECT bzn_wallet_open_players(" + PLAYER + ", " + PLAYER + ", 1, 1000, '"
                    + AccountIds.external(GAME, VIN) + "')");
        }
    }

    private static void assertWallet(PGSimpleDataSource ds, PgWalletService wallet, UUID transfer) throws Exception {
        assertThat(wallet.balances(PLAYER).get(3, TimeUnit.SECONDS)).singleElement().satisfies(balance -> {
            assertThat(balance.available()).isEqualTo(1000 - AMOUNT);
            assertThat(balance.held()).isEqualTo(AMOUNT);
        });
        try (var conn = ds.getConnection(); var query = conn.prepareStatement("SELECT tx_id, amount FROM tx_registry WHERE kind = 1");
             var rows = query.executeQuery()) {
            assertThat(rows.next()).isTrue();
            assertThat(rows.getObject(1, UUID.class)).isEqualTo(transfer);
            assertThat(rows.getLong(2)).isEqualTo(AMOUNT);
            assertThat(rows.next()).isFalse();
        }
    }
}
