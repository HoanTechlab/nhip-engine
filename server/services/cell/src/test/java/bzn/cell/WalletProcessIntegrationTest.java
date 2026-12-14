package bzn.cell;

import static org.assertj.core.api.Assertions.assertThat;

import bzn.core.id.Uuid7Generator;
import bzn.core.time.Clock;
import bzn.gateway.bus.NatsHeaders;
import bzn.gateway.bus.Subjects;
import bzn.protocol.client.v1alpha1.BalancesGetResponse;
import bzn.protocol.client.v1alpha1.Envelope;
import bzn.protocol.client.v1alpha1.JackpotSnapshot;
import bzn.protocol.client.v1alpha1.WalletOp;
import bzn.protocol.common.v1alpha1.Balance;
import bzn.protocol.internal.wallet.v1alpha1.WalletCommandResponse;
import bzn.testkit.containers.BznContainers;
import bzn.wallet.api.AccountIds;
import bzn.wallet.api.TxState;
import bzn.wallet.api.WalletRequest;
import bzn.wallet.api.WalletStatus;
import io.nats.client.Connection;
import io.nats.client.Nats;
import io.nats.client.api.StorageType;
import io.nats.client.api.StreamConfiguration;
import io.nats.client.impl.Headers;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.postgresql.ds.PGSimpleDataSource;

class WalletProcessIntegrationTest {

    private static final Clock CLOCK = Clock.system();
    private static final String REGION = "test-region";
    private static final String FIRST_NODE = "wallet-a";
    private static final String SECOND_NODE = "wallet-b";
    private static final String NEW_NODE = "wallet-c";
    private static final String STREAM = "BALANCE_EVENTS";
    private static final int VIN = 1;
    private static final long GAME = 1;
    private static final long ALICE = 21;
    private static final long BOB = 33;
    private static final Duration TIMEOUT = Duration.ofSeconds(3);

    @Test
    void twoOwnersServeInParallelAndReplacementReplaysCommittedHold(@TempDir Path scratch) throws Exception {
        withWallets(scratch, WalletProcessIntegrationTest::runScenario);
    }

    @Test
    void automaticPlacementBalancesJoinsAndRecoversDeadWorker(@TempDir Path scratch) throws Exception {
        withWallets(scratch, WalletProcessIntegrationTest::runAutomaticScenario);
    }

    @FunctionalInterface
    private interface Scenario {
        void run(PGSimpleDataSource db, Connection nats, Workers workers) throws Exception;
    }

    private static void withWallets(Path scratch, Scenario scenario) throws Exception {
        try (var pg = BznContainers.postgres().withCommand("postgres", "-c", "fsync=on", "-c", "synchronous_commit=on");
             var broker = BznContainers.nats()) {
            pg.start();
            broker.start();
            var ds = new PGSimpleDataSource();
            ds.setURL(pg.getJdbcUrl());
            ds.setUser(pg.getUsername());
            ds.setPassword(pg.getPassword());
            final Path password = Files.createFile(scratch.resolve("db-password"),
                    PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
            Files.writeString(password, pg.getPassword());
            var env = Map.of("BZN_WALLET_DB_URL", pg.getJdbcUrl(), "BZN_WALLET_DB_USER", pg.getUsername(),
                    "BZN_WALLET_DB_PASSWORD_FILE", password.toString(), "BZN_WALLET_REGION", REGION,
                    "BZN_WALLET_NATS_URLS", BznContainers.natsUrl(broker), "BZN_WALLET_BALANCES_STREAM", STREAM,
                    "BZN_WALLET_LANES", "1");
            try (var workers = new Workers(scratch, env)) {
                Process migration = workers.launch("migrate", Map.of(), "migrate");
                assertThat(migration.waitFor(10, TimeUnit.SECONDS)).isTrue();
                assertThat(migration.exitValue()).isZero();
                seed(ds);
                var nats = Nats.connect(env.get("BZN_WALLET_NATS_URLS"));
                try {
                    nats.jetStreamManagement().addStream(StreamConfiguration.builder().name(STREAM)
                            .subjects("user.*.out").storageType(StorageType.File).build());
                    scenario.run(ds, nats, workers);
                } finally {
                    nats.close();
                }
            }
        }
    }

    private static void runScenario(PGSimpleDataSource ds, Connection nats, Workers workers) throws Exception {
        int alicePart = AccountIds.partition(ALICE);
        int bobPart = AccountIds.partition(BOB);
        Process a = workers.start(FIRST_NODE, alicePart);
        workers.start(SECOND_NODE, bobPart);
        var blocked = workers.launch("overlap", assignment("overlap", alicePart));
        assertThat(blocked.waitFor(8, TimeUnit.SECONDS)).isTrue();
        assertThat(blocked.exitValue()).isNotZero();
        assertThat(workers.log("overlap")).contains("Phân vùng ví đang được tiến trình khác giữ");
        assertThat(ownerEpoch(ds, alicePart)).isEqualTo(1);

        var client = new WalletCommandClient(nats, REGION, TIMEOUT);
        var ids = Uuid7Generator.system();
        long expiry = CLOCK.millis() + 60_000;
        var bobHold = new WalletRequest.Hold(ids.next(), BOB, VIN, GAME, 40, expiry);
        var warmRoute = new WalletRequest.Hold(ids.next(), ALICE, VIN, GAME, 0, expiry);
        assertThat(client.submit(warmRoute).get(5, TimeUnit.SECONDS).status()).isEqualTo(WalletStatus.INVALID);
        var unknownHold = new WalletRequest.Hold(ids.next(), ALICE, VIN, GAME, 120, expiry);
        CompletableFuture<Void> committed = new CompletableFuture<>();
        var lost = nats.createDispatcher(message -> nats.requestWithTimeout(
                        WalletCommandRoutes.subject(REGION, FIRST_NODE), message.getData(), TIMEOUT)
                .whenComplete((response, error) -> {
                    try {
                        if (error != null) {
                            committed.completeExceptionally(error);
                        } else {
                            var result = WalletCommandWire.decode(WalletCommandResponse.parseFrom(response.getData()));
                            assertThat(result.status()).isEqualTo(WalletStatus.OK);
                            assertThat(result.state()).isEqualTo(TxState.PENDING);
                            committed.complete(null);
                            // Bỏ đúng phản hồi đã commit, để client thử lại cùng tx_id sau khi đổi chủ.
                        }
                    } catch (Exception | AssertionError e) {
                        committed.completeExceptionally(e);
                    }
                }));
        lost.subscribe(WalletCommandRoutes.subject(REGION, "discard-reply"));
        nats.flush(TIMEOUT);
        var uncertainClient = new WalletCommandClient(nats, REGION, part -> "discard-reply", TIMEOUT);
        var waiting = uncertainClient.submit(unknownHold);
        assertThat(client.submit(bobHold).get(5, TimeUnit.SECONDS).status()).isEqualTo(WalletStatus.OK);
        committed.get(5, TimeUnit.SECONDS);
        a.destroyForcibly();
        assertThat(a.waitFor(5, TimeUnit.SECONDS)).isTrue();
        assertThat(waiting.get(5, TimeUnit.SECONDS).status()).isEqualTo(WalletStatus.OUTCOME_UNKNOWN);
        assertThat(client.submit(new WalletRequest.Cancel(bobHold.txId(), BOB)).get(5, TimeUnit.SECONDS).state())
                .isEqualTo(TxState.VOIDED);
        nats.closeDispatcher(lost);

        workers.start(NEW_NODE, alicePart);
        assertThat(ownerEpoch(ds, alicePart)).isEqualTo(2);
        assertThat(ownerEpoch(ds, bobPart)).isEqualTo(1);
        // Lần đầu dùng tuyến cũ và hết thời gian chờ. Lần sau tự đọc chủ mới từ PostgreSQL.
        assertThat(client.submit(unknownHold).get(5, TimeUnit.SECONDS).status()).isEqualTo(WalletStatus.OUTCOME_UNKNOWN);
        var duplicate = client.submit(unknownHold).get(5, TimeUnit.SECONDS);
        assertThat(duplicate.status()).isEqualTo(WalletStatus.DUPLICATE);
        assertThat(duplicate.state()).isEqualTo(TxState.PENDING);
        assertThat(duplicate.held()).isEqualTo(120);
        var changed = new WalletRequest.Hold(unknownHold.txId(), ALICE, VIN, GAME, 121, expiry);
        assertThat(client.submit(changed).get(5, TimeUnit.SECONDS).status()).isEqualTo(WalletStatus.MISMATCH);
        var snapshot = balance(nats, ALICE);
        assertThat(snapshot.getAmount()).isEqualTo(880);
        assertThat(snapshot.getVersion()).isEqualTo(duplicate.version());
        assertThat(balance(nats, BOB).getAmount()).isEqualTo(1000);
        assertThat(client.submit(new WalletRequest.Settle(unknownHold.txId(), ALICE, 180)).get(5, TimeUnit.SECONDS).state())
                .isEqualTo(TxState.POSTED);
        assertThat(balance(nats, ALICE).getAmount()).isEqualTo(1060);
        System.out.println("P1.2 wallet writers=2 concurrent_partition_start=rejected owner_epoch=1->2 route=reloaded replay=duplicate");
    }

    private static void runAutomaticScenario(PGSimpleDataSource ds, Connection nats, Workers workers) throws Exception {
        long spinner = 1337;
        seedPlayer(ds, spinner);
        try (var c = ds.getConnection(); var cmd = c.createStatement()) {
            cmd.execute("SELECT bzn_wallet_open_tier(1,10,1,440)");
        }
        workers.startAuto(FIRST_NODE);
        await("một chủ giữ mọi phân vùng", () -> ownerCount(ds, FIRST_NODE) == AccountIds.PARTITIONS);
        Process b = workers.startAuto(SECOND_NODE);
        await("hai chủ chia đều", () -> ownerCount(ds, FIRST_NODE) + ownerCount(ds, SECOND_NODE) == AccountIds.PARTITIONS
                && ownerCount(ds, SECOND_NODE) > 300 && ownerCount(ds, SECOND_NODE) < 724);

        var mixed = workers.launch("mixed", assignment("mixed", AccountIds.partition(ALICE)));
        assertThat(mixed.waitFor(8, TimeUnit.SECONDS)).isTrue();
        assertThat(mixed.exitValue()).isNotZero();
        assertThat(workers.log("mixed")).contains("Các tiến trình ví phải dùng cùng chế độ phân công");

        int part;
        try (var conn = ds.getConnection();
             var stmt = conn.prepareStatement("SELECT min(partition_id) FROM partition_head WHERE owner_node LIKE ?")) {
            stmt.setString(1, SECOND_NODE + "-%");
            try (var rs = stmt.executeQuery()) {
                assertThat(rs.next()).isTrue();
                part = rs.getInt(1);
                assertThat(rs.wasNull()).isFalse();
            }
        }
        long user = part == 0 ? AccountIds.PARTITIONS : part;
        seedPlayer(ds, user);
        long oldEpoch = ownerEpoch(ds, part);
        var hold = new WalletRequest.Hold(Uuid7Generator.system().next(), user, VIN, GAME, 120, CLOCK.millis() + 60_000);
        var client = new WalletCommandClient(nats, REGION, TIMEOUT);
        assertThat(client.submit(hold).get(5, TimeUnit.SECONDS).status()).isEqualTo(WalletStatus.OK);

        var ids = Uuid7Generator.system();
        var spin = new WalletRequest.Spin(ids.next(), ids.next(), spinner, VIN, GAME, GAME, 10, 0, 1);
        var updates = nats.subscribe(Subjects.jackpots(REGION));
        long observed;
        try {
            assertThat(client.submit(spin).get(5, TimeUnit.SECONDS).status()).isEqualTo(WalletStatus.OK);
            observed = awaitAppliedPot(updates);
            assertThat(awaitAppliedPot(updates)).isGreaterThanOrEqualTo(observed + 900);
        } finally {
            updates.unsubscribe();
        }

        b.destroyForcibly();
        assertThat(b.waitFor(5, TimeUnit.SECONDS)).isTrue();
        await("nhận lại phân vùng khi hết hạn", () -> ownerCount(ds, FIRST_NODE) == AccountIds.PARTITIONS);
        assertThat(ownerEpoch(ds, part)).isEqualTo(oldEpoch + 1);
        // Lần gọi đầu có thể còn cache tuyến cũ, sau khi gặp lỗi client sẽ hỏi lại chủ.
        await("gửi lại đúng giao dịch", () -> client.submit(hold).get(5, TimeUnit.SECONDS).status() == WalletStatus.DUPLICATE);
        assertThat(balance(nats, user).getAmount()).isEqualTo(880);

        await("gửi lại lượt khi chuyển chủ", () ->
                client.submit(spin).get(5, TimeUnit.SECONDS).status() == WalletStatus.DUPLICATE);
        assertThat(balance(nats, spinner).getAmount()).isEqualTo(990);
        var recovered = nats.subscribe(Subjects.jackpots(REGION));
        try {
            assertThat(awaitAppliedPot(recovered)).isGreaterThan(observed);
        } finally {
            recovered.unsubscribe();
        }

        Process c = workers.startAuto(NEW_NODE);
        await("phân vùng sang tiến trình mới", () -> ownerCount(ds, NEW_NODE) > 300);
        c.destroy();
        assertThat(c.waitFor(8, TimeUnit.SECONDS)).isTrue();
        await("rút êm và nhận lại phân vùng", () -> ownerCount(ds, FIRST_NODE) == AccountIds.PARTITIONS);
        System.out.println("P1.3 wallet auto join=ok kill=ok drain=ok held_once=120");
    }

    private static long awaitAppliedPot(io.nats.client.Subscription updates) throws Exception {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(12);
        do {
            var msg = updates.nextMessage(TIMEOUT);
            if (msg == null) continue;
            var snapshot = JackpotSnapshot.parseFrom(msg.getData());
            assertThat(snapshot.getPotsCount()).isOne();
            var pot = snapshot.getPots(0);
            assertThat(pot.getGameId()).isEqualTo(GAME);
            assertThat(pot.getJackpotId()).isEqualTo(440);
            assertThat(pot.getStake()).isEqualTo(10);
            assertThat(pot.getCurrencyValue()).isEqualTo(VIN);
            assertThat(pot.getAmount()).isIn(0L, 1L);
            if (pot.getAmount() == 1L) return snapshot.getServerTimeMs();
        } while (System.nanoTime() < end);
        throw new AssertionError("Thiếu khoản góp đã áp dụng");
    }

    private static void await(String condition, Callable<Boolean> ready) throws Exception {
        long deadline = CLOCK.nanos() + Duration.ofSeconds(12).toNanos();
        do {
            if (ready.call()) {
                return;
            }
            Thread.sleep(50);
        } while (CLOCK.nanos() < deadline);
        throw new AssertionError("Hết thời gian chờ " + condition);
    }

    private static int ownerCount(PGSimpleDataSource ds, String node) throws Exception {
        try (var conn = ds.getConnection();
             var stmt = conn.prepareStatement("SELECT count(*) FROM partition_head WHERE owner_node LIKE ?")) {
            stmt.setString(1, node + "-%");
            try (var rows = stmt.executeQuery()) {
                assertThat(rows.next()).isTrue();
                return rows.getInt(1);
            }
        }
    }

    private static Balance balance(Connection nats, long user) throws Exception {
        String inbox = nats.createInbox();
        var sub = nats.subscribe(inbox);
        try {
            var headers = new Headers().add(NatsHeaders.USER, Long.toString(user));
            byte[] request = Envelope.newBuilder().setOp(WalletOp.WALLET_OP_BALANCES_GET_VALUE).build().toByteArray();
            nats.publish(Subjects.WALLET_BALANCES, inbox, headers, request);
            var message = sub.nextMessage(TIMEOUT);
            assertThat(message).isNotNull();
            var reply = Envelope.parseFrom(message.getData());
            assertThat(reply.hasError()).isFalse();
            var snapshot = BalancesGetResponse.parseFrom(reply.getBody());
            assertThat(snapshot.getBalancesCount()).isEqualTo(1);
            assertThat(sub.nextMessage(Duration.ofMillis(150))).as("mỗi lần đọc có đúng một phản hồi").isNull();
            return snapshot.getBalances(0);
        } finally {
            sub.unsubscribe();
        }
    }

    private static long ownerEpoch(PGSimpleDataSource ds, int part) throws Exception {
        try (var conn = ds.getConnection();
             var query = conn.prepareStatement("SELECT owner_epoch FROM partition_head WHERE partition_id = ?")) {
            query.setInt(1, part);
            try (var result = query.executeQuery()) {
                assertThat(result.next()).isTrue();
                return result.getLong(1);
            }
        }
    }

    private static void seed(PGSimpleDataSource ds) throws Exception {
        try (var conn = ds.getConnection();
             var account = conn.prepareStatement("SELECT bzn_wallet_open_aggregate(?, ?, ?, true)")) {
            account.setLong(2, GAME);
            account.setInt(3, VIN);
            account.setInt(1, AccountIds.EXTERNAL);
            account.execute();
            account.setInt(1, AccountIds.HOUSE);
            account.execute();
        }
        seedPlayer(ds, ALICE);
        seedPlayer(ds, BOB);
    }

    private static void seedPlayer(PGSimpleDataSource ds, long user) throws Exception {
        try (var conn = ds.getConnection();
             var player = conn.prepareStatement("SELECT bzn_wallet_open_players(?, ?, ?, ?, ?)")) {
            player.setLong(1, user);
            player.setLong(2, user);
            player.setInt(3, VIN);
            player.setLong(4, 1000);
            player.setObject(5, AccountIds.external(GAME, VIN));
            player.execute();
        }
    }

    private static Map<String, String> assignment(String node, int partition) {
        return Map.of("BZN_WALLET_NODE", node, "BZN_WALLET_PARTITIONS", Integer.toString(partition));
    }

    private record Workers(Path scratch, Map<String, String> env, Map<String, Process> processes) implements AutoCloseable {

        Workers(Path scratch, Map<String, String> env) {
            this(scratch, env, new HashMap<>());
        }

        Process start(String node, int partition) throws Exception {
            return start(node, assignment(node, partition));
        }

        Process startAuto(String node) throws Exception {
            return start(node, Map.of("BZN_WALLET_NODE", node, "BZN_WALLET_PARTITIONS", "auto"));
        }

        private Process start(String node, Map<String, String> config) throws Exception {
            var process = launch(node, config);
            long deadline = CLOCK.nanos() + Duration.ofSeconds(10).toNanos();
            while (process.isAlive() && CLOCK.nanos() < deadline) {
                if (log(node).contains("WALLET_READY node=" + node)) {
                    return process;
                }
                Thread.sleep(25);
            }
            throw new AssertionError("Tiến trình ví chưa sẵn sàng " + node + "\n" + log(node));
        }

        Process launch(String label, Map<String, String> extra, String... args) throws Exception {
            var command = new ArrayList<>(List.of(
                    Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                    "-cp", System.getProperty("java.class.path"), WalletMain.class.getName()));
            command.addAll(List.of(args));
            var builder = new ProcessBuilder(command).redirectErrorStream(true)
                    .redirectOutput(scratch.resolve(label + ".log").toFile());
            builder.environment().putAll(env);
            builder.environment().putAll(extra);
            var process = builder.start();
            processes.put(label, process);
            return process;
        }

        String log(String label) throws Exception {
            return Files.readString(scratch.resolve(label + ".log"));
        }

        @Override
        public void close() {
            processes.values().forEach(Process::destroyForcibly);
            CompletableFuture.allOf(processes.values().stream().map(Process::onExit)
                    .toArray(CompletableFuture[]::new)).orTimeout(5, TimeUnit.SECONDS).join();
        }
    }
}
