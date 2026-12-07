package bzn.cell;

import static org.assertj.core.api.Assertions.assertThat;

import bzn.core.id.Uuid7Generator;
import bzn.core.time.Clock;
import bzn.protocol.client.v1alpha1.BalanceEvent;
import bzn.protocol.client.v1alpha1.Envelope;
import bzn.testkit.containers.BznContainers;
import bzn.wallet.WalletSchema;
import bzn.wallet.api.AccountIds;
import bzn.wallet.api.Balance;
import bzn.wallet.api.TxState;
import bzn.wallet.api.WalletRequest;
import bzn.wallet.api.WalletStatus;
import bzn.wallet.pg.OutboxPublisher;
import bzn.wallet.pg.PgWalletService;
import io.nats.client.Connection;
import io.nats.client.Nats;
import io.nats.client.api.StorageType;
import io.nats.client.api.StreamConfiguration;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;

class WalletOutboxRecoveryTest {

    private static final String STREAM = "WALLET_RECOVERY";
    private static final int VIN = 1;
    private static final int XU = 2;
    private static final long USER = 21;
    private static final long GAME = 1;
    private static final Clock CLOCK = Clock.system();

    @Test
    void republishesSameEventIdsAfterJetStreamAckBeforeDeletingOutbox() throws Exception {
        withWallet(WalletOutboxRecoveryTest::checkInterruptedRelay);
    }

    @Test
    void oldStreamAckCannotConsumeAReplayAfterRecreation() throws Exception {
        withWallet(WalletOutboxRecoveryTest::checkStreamRecreation);
    }

    @FunctionalInterface
    private interface Scenario {
        void run(PGSimpleDataSource ds, Connection nats) throws Exception;
    }

    private static void withWallet(Scenario scenario) throws Exception {
        try (var pg = BznContainers.postgres().withCommand("postgres", "-c", "fsync=on", "-c", "synchronous_commit=on");
             var broker = BznContainers.nats()) {
            pg.start();
            broker.start();
            var ds = new PGSimpleDataSource();
            ds.setURL(pg.getJdbcUrl());
            ds.setUser(pg.getUsername());
            ds.setPassword(pg.getPassword());
            WalletSchema.migrate(ds);
            seed(ds);
            var nats = Nats.connect(BznContainers.natsUrl(broker));
            try {
                scenario.run(ds, nats);
            } finally {
                nats.close();
            }
        }
    }

    private static void checkInterruptedRelay(PGSimpleDataSource ds, Connection nats) throws Exception {
        var js = nats.jetStreamManagement();
        js.addStream(StreamConfiguration.builder().name(STREAM).subjects("user.*.out").storageType(StorageType.File)
                .duplicateWindow(Duration.ofMinutes(2)).build());
        var config = PgWalletService.Config.defaults("outbox-restart").withLanes(1)
                .withPartitions(AccountIds.partition(USER));
        var atAck = new CompletableFuture<List<OutboxPublisher.Event>>();
        var blocked = new CountDownLatch(1);
        var publish = WalletBalanceRoutes.publisher(nats.jetStream(), STREAM);
        var ids = Uuid7Generator.system();
        var vin = new WalletRequest.Hold(ids.next(), USER, VIN, GAME, 100, CLOCK.millis() + 60_000);
        var xu = new WalletRequest.Hold(ids.next(), USER, XU, GAME, 10, CLOCK.millis() + 60_000);
        try (var writer = new PgWalletService(ds, config, CLOCK, null)) {
            writer.start();
            assertThat(writer.submit(vin).get(3, TimeUnit.SECONDS).status()).isEqualTo(WalletStatus.OK);
            assertThat(writer.submit(xu).get(3, TimeUnit.SECONDS).status()).isEqualTo(WalletStatus.OK);
        }
        int rowsBefore = pendingRows(ds);
        assertThat(rowsBefore).isPositive();
        List<OutboxPublisher.Event> original;
        try (var interrupted = new PgWalletService(ds, config, CLOCK, events -> {
            publish.publish(events);
            atAck.complete(events);
            blocked.await();
        })) {
            interrupted.start();
            original = atAck.get(5, TimeUnit.SECONDS);
            assertThat(original).hasSize(2);
            assertThat(pendingRows(ds)).isEqualTo(rowsBefore);
            assertThat(js.getStreamInfo(STREAM).getStreamState().getMsgCount()).isEqualTo(2);
        }
        assertThat(pendingRows(ds)).isEqualTo(rowsBefore);
        var replayed = new CompletableFuture<List<OutboxPublisher.Event>>();
        try (var resumed = new PgWalletService(ds, config, CLOCK, events -> {
            publish.publish(events);
            replayed.complete(events);
        })) {
            resumed.start();
            assertThat(replayed.get(5, TimeUnit.SECONDS)).extracting(OutboxPublisher.Event::eventId)
                    .containsExactlyElementsOf(original.stream().map(OutboxPublisher.Event::eventId).toList());
            awaitEmpty(ds);
            assertThat(js.getStreamInfo(STREAM).getStreamState().getMsgCount()).isEqualTo(2);
            var balances = resumed.balances(USER).get(3, TimeUnit.SECONDS);
            assertBalance(balances, VIN, 900, 100);
            assertBalance(balances, XU, 70, 10);
            for (int i = 0; i < original.size(); i++) {
                var message = js.getMessage(STREAM, i + 1L);
                var balance = BalanceEvent.parseFrom(Envelope.parseFrom(message.getData()).getBody());
                var expected = original.get(i);
                assertThat(balance.getEventId()).isEqualTo(expected.eventId().toString());
                assertThat(balance.getBalance().getVersion()).isEqualTo(expected.balanceUpdate().balance().version());
                assertThat(balance.getBalance().getAmount()).isEqualTo(expected.balanceUpdate().balance().available());
            }
            assertThat(resumed.submit(vin).get(3, TimeUnit.SECONDS).state()).isEqualTo(TxState.PENDING);
            assertThat(resumed.submit(xu).get(3, TimeUnit.SECONDS).status()).isEqualTo(WalletStatus.DUPLICATE);
            assertThat(resumed.balances(USER).get(3, TimeUnit.SECONDS)).isEqualTo(balances);
        }
    }

    private static void checkStreamRecreation(PGSimpleDataSource ds, Connection nats) throws Exception {
        var js = nats.jetStreamManagement();
        var stream = StreamConfiguration.builder().name(STREAM).subjects("user.*.out").storageType(StorageType.File).build();
        js.addStream(stream);
        var sink = WalletBalanceRoutes.publisher(nats.jetStream(), STREAM);
        var published = new AtomicInteger();
        var ackedByOldStream = new CompletableFuture<UUID>();
        var allowOldAck = new CountDownLatch(1);
        var replayed = new CompletableFuture<UUID>();
        var config = PgWalletService.Config.defaults("retained-outbox").withLanes(1)
                .withPartitions(AccountIds.partition(USER));
        try (var wallet = new PgWalletService(ds, config, CLOCK, events -> {
            sink.publish(events);
            UUID event = events.getFirst().eventId();
            if (published.incrementAndGet() == 1) {
                ackedByOldStream.complete(event);
                allowOldAck.await();
            } else {
                replayed.complete(event);
            }
        }, true)) {
            wallet.start();
            var request = new WalletRequest.Hold(Uuid7Generator.system().next(), USER, VIN, GAME, 100,
                    CLOCK.millis() + 60_000);
            assertThat(wallet.submit(request).get(3, TimeUnit.SECONDS).status()).isEqualTo(WalletStatus.OK);
            UUID expected = ackedByOldStream.get(5, TimeUnit.SECONDS);
            js.deleteStream(STREAM);
            js.addStream(stream);
            UUID job = UUID.randomUUID();
            replay(ds, job);
            allowOldAck.countDown();
            assertThat(replayed.get(5, TimeUnit.SECONDS)).isEqualTo(expected);
            replay(ds, job);
            assertThat(js.getStreamInfo(STREAM).getStreamState().getMsgCount()).isEqualTo(1);
            assertThat(wallet.submit(request).get(3, TimeUnit.SECONDS).status()).isEqualTo(WalletStatus.DUPLICATE);
        }
    }

    private static void replay(PGSimpleDataSource ds, UUID job) throws Exception {
        try (var conn = ds.getConnection();
             var statement = conn.prepareStatement(
                     "SELECT * FROM bzn_wallet_replay_balances(?, '2000-01-01'::timestamptz, 1)")) {
            statement.setObject(1, job);
            try (var rows = statement.executeQuery()) {
                assertThat(rows.next()).isTrue();
                assertThat(rows.getLong(1)).isEqualTo(1);
                assertThat(rows.getBoolean(2)).isTrue();
            }
        }
    }

    private static void seed(PGSimpleDataSource ds) throws Exception {
        try (var conn = ds.getConnection();
             var aggregate = conn.prepareStatement("SELECT bzn_wallet_open_aggregate(?, ?, ?, true)");
             var player = conn.prepareStatement("SELECT bzn_wallet_open_players(?, ?, ?, ?, ?)")) {
            for (int currency : new int[] {VIN, XU}) {
                aggregate.setLong(2, GAME);
                aggregate.setInt(3, currency);
                aggregate.setInt(1, AccountIds.HOUSE);
                aggregate.execute();
                aggregate.setInt(1, AccountIds.EXTERNAL);
                aggregate.execute();
                player.setLong(1, USER);
                player.setLong(2, USER);
                player.setInt(3, currency);
                player.setLong(4, currency == VIN ? 1000 : 80);
                player.setObject(5, AccountIds.external(GAME, currency));
                player.execute();
            }
        }
    }

    private static int pendingRows(PGSimpleDataSource ds) throws Exception {
        try (var conn = ds.getConnection(); var query = conn.prepareStatement("SELECT count(*) FROM outbox");
             var rows = query.executeQuery()) {
            rows.next();
            return rows.getInt(1);
        }
    }

    private static void awaitEmpty(PGSimpleDataSource ds) throws Exception {
        long end = CLOCK.nanos() + Duration.ofSeconds(5).toNanos();
        while (pendingRows(ds) != 0 && CLOCK.nanos() < end) {
            Thread.sleep(20);
        }
        assertThat(pendingRows(ds)).isZero();
    }

    private static void assertBalance(List<Balance> values, int currency, long available, long held) {
        assertThat(values.stream().filter(b -> b.currency() == currency)).singleElement().satisfies(balance -> {
            assertThat(balance.available()).isEqualTo(available);
            assertThat(balance.held()).isEqualTo(held);
        });
    }
}
