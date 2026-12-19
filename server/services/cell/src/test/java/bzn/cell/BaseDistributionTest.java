package bzn.cell;

import static org.assertj.core.api.Assertions.assertThat;

import bzn.journal.JdbcJournalStore;
import bzn.testkit.containers.BznContainers;
import io.nats.client.Nats;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import java.util.jar.JarFile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.postgresql.ds.PGSimpleDataSource;

class BaseDistributionTest {
    @Test
    void baseProcessOwnsARoomWithoutExamplesAndRefusesMissingModule(@TempDir Path scratch) throws Exception {
        verifyDistribution(scratch, false);
    }

    @Test
    void separateJarsCompiledWithOnlyPublicApiCanOwnStateAndTableRooms(@TempDir Path scratch) throws Exception {
        verifyDistribution(scratch, true);
    }

    private void verifyDistribution(Path scratch, boolean sample) throws Exception {
        Path lib = Path.of(System.getProperty("bzn.cell.lib"));
        try (var jars = Files.list(lib)) {
            for (var jar : jars.filter(p -> p.toString().endsWith(".jar")).toList()) {
                try (var archive = new JarFile(jar.toFile())) {
                    assertThat(archive.getEntry("META-INF/services/bzn.cluster.room.GameModule")).isNull();
                    assertThat(archive.stream().noneMatch(e -> e.getName().startsWith("bzn/games/"))).isTrue();
                }
            }
        }
        try (var pg = BznContainers.postgres(); var bus = BznContainers.nats()) {
            pg.start();
            bus.start();
            var db = new PGSimpleDataSource();
            db.setUrl(pg.getJdbcUrl());
            db.setUser(pg.getUsername());
            db.setPassword(pg.getPassword());
            var journal = new JdbcJournalStore(db);
            var password = Files.createFile(scratch.resolve("password"),
                    PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
            Files.writeString(password, pg.getPassword());
            Path output = scratch.resolve("room.log");
            var process = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                    "-cp", lib.resolve("*").toString(), WalletMain.class.getName(), "room-migrate")
                    .redirectErrorStream(true).redirectOutput(output.toFile());
            var env = process.environment();
            env.keySet().removeIf(key -> key.startsWith("BZN_ROOM_"));
            env.put("BZN_ROOM_DB_URL", pg.getJdbcUrl());
            env.put("BZN_ROOM_DB_USER", pg.getUsername());
            env.put("BZN_ROOM_DB_PASSWORD_FILE", password.toString());
            env.put("BZN_ROOM_BINDINGS", "11:test-counter:0");
            assertThat(runMigration(process)).isNotZero();
            assertThat(Files.readString(output)).contains("Thiếu module", "test-counter");

            if (sample) {
                var example = Path.of(System.getProperty("bzn.sdk.example"));
                var build = new ProcessBuilder("bash", example.resolve("build.sh").toString(),
                        lib.resolve("bzn-archetypes.jar").toString(), scratch.toString())
                        .redirectErrorStream(true).redirectOutput(output.toFile());
                assertThat(runMigration(build)).as(Files.readString(output)).isZero();
                process.command().set(2, lib.resolve("*") + java.io.File.pathSeparator + scratch.resolve("signals.jar")
                        + java.io.File.pathSeparator + scratch.resolve("high-choice.jar")
                        + java.io.File.pathSeparator + scratch.resolve("word-chain.jar"));
                env.put("BZN_ROOM_BINDINGS", "11:manual:1,12:signals:0,13:high-choice:0,14:word-chain:0");
            } else {
                env.put("BZN_ROOM_BINDINGS", "11:manual:1");
            }
            assertThat(runMigration(process)).as(Files.readString(output)).isZero();
            if (sample) {
                try (var c = db.getConnection(); var sql = c.createStatement()) {
                    sql.execute("INSERT INTO room_seating(room_id,capacity,hold_ms) VALUES(13,2,15000),(14,4,15000)");
                    sql.execute("SELECT bzn_enable_hosted(14,300)");
                    sql.execute("INSERT INTO duel_table(room_id,currency,buy_in,stake,fee,move_ms) "
                            + "VALUES(13,1,20,10,1,4000)");
                }
            }
            env.put("BZN_ROOM_NATS_URLS", BznContainers.natsUrl(bus));
            env.put("BZN_ROOM_NODE", "base-node");
            env.put("BZN_ROOM_CELL", "c1");
            env.put("BZN_ROOM_REGION", "test");
            process.command().set(process.command().size() - 1, "room");
            var nats = Nats.connect(BznContainers.natsUrl(bus));
            try {
                nats.createDispatcher(m -> nats.publish(m.getReplyTo(), new byte[0]))
                        .subscribe("bzn.test.health");
                nats.flush(Duration.ofSeconds(2));
                var child = process.start();
                try {
                    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
                    while (child.isAlive() && (journal.head(11).orElseThrow().ownerNode() == null
                            || sample && (journal.head(12).orElseThrow().ownerNode() == null
                            || journal.head(13).orElseThrow().ownerNode() == null
                            || journal.head(14).orElseThrow().ownerNode() == null))
                            && System.nanoTime() < deadline) {
                        Thread.sleep(50);
                    }
                    assertThat(journal.head(11).orElseThrow().ownerNode()).as(Files.readString(output))
                            .startsWith("base-node-");
                    if (sample) {
                        checkExternalHand(db, output);
                        ExternalTurnRoom.verify(nats);
                        assertThat(journal.head(14).orElseThrow().ownerNode()).as(Files.readString(output))
                                .isEqualTo(journal.head(11).orElseThrow().ownerNode());
                        assertThat(journal.head(13).orElseThrow().ownerNode()).as(Files.readString(output))
                                .isEqualTo(journal.head(11).orElseThrow().ownerNode());
                        assertThat(journal.head(12).orElseThrow().ownerNode()).as(Files.readString(output))
                                .isEqualTo(journal.head(11).orElseThrow().ownerNode());
                    }
                    assertThat(child.isAlive()).isTrue();
                } finally {
                    child.destroy();
                    if (!child.waitFor(10, TimeUnit.SECONDS)) {
                        child.destroyForcibly().waitFor();
                    }
                }
            } finally {
                nats.close();
            }
        }
    }

    /** Tạo hai ghế thử đã sẵn sàng. Không khởi động ví, chỉ kiểm quyết định bền trước khi gọi ví. */
    private static void checkExternalHand(PGSimpleDataSource db, Path output) throws Exception {
        try (var c = db.getConnection(); var sql = c.createStatement()) {
            c.setAutoCommit(false);
            sql.execute("""
                    INSERT INTO lobby_seat(reservation_id,room_id,position,user_id,expires_ms,confirmed)
                    VALUES(uuidv7(),13,0,21,1,true),(uuidv7(),13,1,22,1,true)
                    """);
            sql.execute("""
                    INSERT INTO duel_entry(reservation_id,room_id,player,position,currency,buy_in,stake,fee,phase,ready_until)
                    SELECT reservation_id,13,user_id,position,1,20,10,1,'READY',
                           floor(extract(epoch FROM clock_timestamp())*1000)::bigint+60000
                      FROM lobby_seat WHERE room_id=13
                    """);
            sql.execute("SELECT bzn_duel_tick(13)");
            assertThat(sql.executeUpdate("UPDATE duel_hand SET choice_a=1,choice_b=3 WHERE room_id=13")).isOne();
            c.commit();
            c.setAutoCommit(true);
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
            do {
                try (var row = sql.executeQuery("""
                        SELECT change_a,change_b,fee,settled FROM duel_hand
                         WHERE room_id=13 AND hand_no=1 AND change_a IS NOT NULL
                        """)) {
                    if (row.next()) {
                        assertThat(row.getLong(1)).isEqualTo(-10);
                        assertThat(row.getLong(2)).isEqualTo(9);
                        assertThat(row.getLong(3)).isOne();
                        assertThat(row.getBoolean(4)).isFalse();
                        return;
                    }
                }
                Thread.sleep(50);
            } while (System.nanoTime() < deadline);
            throw new AssertionError("Chưa có quyết định từ gói luật ngoài. " + Files.readString(output));
        }
    }

    private static int runMigration(ProcessBuilder process) throws Exception {
        var child = process.start();
        try {
            assertThat(child.waitFor(30, TimeUnit.SECONDS)).isTrue();
            return child.exitValue();
        } finally {
            if (child.isAlive()) {
                child.destroyForcibly().waitFor();
            }
        }
    }
}
