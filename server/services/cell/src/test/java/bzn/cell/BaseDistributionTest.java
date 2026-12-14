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
    void separateJarCompiledWithOnlyPublicApiCanOwnASecondRoom(@TempDir Path scratch) throws Exception {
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
                process.command().set(2, lib.resolve("*") + java.io.File.pathSeparator + scratch.resolve("signals.jar"));
                env.put("BZN_ROOM_BINDINGS", "11:manual:1,12:signals:0");
            } else {
                env.put("BZN_ROOM_BINDINGS", "11:manual:1");
            }
            assertThat(runMigration(process)).as(Files.readString(output)).isZero();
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
                            || sample && journal.head(12).orElseThrow().ownerNode() == null)
                            && System.nanoTime() < deadline) {
                        Thread.sleep(50);
                    }
                    assertThat(journal.head(11).orElseThrow().ownerNode()).as(Files.readString(output))
                            .startsWith("base-node-");
                    if (sample) {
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
