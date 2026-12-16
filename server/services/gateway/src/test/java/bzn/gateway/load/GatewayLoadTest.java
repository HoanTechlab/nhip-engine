package bzn.gateway.load;

import bzn.gateway.support.FakeRoom;
import bzn.gateway.support.TestKeys;
import bzn.testkit.containers.BznContainers;
import io.nats.client.Connection;
import io.nats.client.Nats;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;

/**
 * T-S2-1 (thu nhỏ theo máy): mở N kết nối WebSocket tới gateway chạy ở JVM riêng, đẩy R lệnh/giây qua NATS tới phòng
 * giả trong D giây, đo chi phí riêng của gateway (không gồm thời gian phòng xử lý).
 *
 * <p>Không chạy trong {@code ./gradlew build}. Chạy: {@code ./gradlew :server:services:gateway:loadTest
 * -Pload.connections=10000 -Pload.rate=5000 -Pload.seconds=60} (xem docs/agile/sprints/P0.2-S2.md).
 */
@Tag("load")
class GatewayLoadTest {

    private static int intProp(String name, int def) {
        return Integer.parseInt(System.getProperty(name, String.valueOf(def)));
    }

    @Test
    void measureGatewayCost() throws Exception {
        int connections = intProp("bzn.load.connections", 10_000);
        int rate = intProp("bzn.load.rate", 5_000);
        int seconds = intProp("bzn.load.seconds", 60);
        int rooms = intProp("bzn.load.rooms", 1_000);
        String gwJvmArgs = System.getProperty("bzn.load.gwJvmArgs", "-Xmx4g");
        String gwTransport = System.getProperty("bzn.load.gwTransport", "AUTO");
        long openFiles = openFileLimit();
        System.out.println("LOAD ulimit -n = " + openFiles + ", connections = " + connections);
        if (openFiles < 2L * connections + 1000) {
            throw new IllegalStateException("ulimit -n quá thấp cho " + connections + " kết nối: " + openFiles);
        }

        TestKeys keys = new TestKeys("load-key");
        Path work = Files.createTempDirectory("bzn-load-");
        Path jwks = work.resolve("jwks.json");
        Files.writeString(jwks, keys.publicJwks().toString());

        GenericContainer<?> nats = BznContainers.nats();
        nats.start();
        Connection roomConn = null;
        Process gw = null;
        LoadClients clients = null;
        try {
            String natsUrl = BznContainers.natsUrl(nats);
            roomConn = Nats.connect(natsUrl);
            FakeRoom fakeRoom = new FakeRoom(roomConn);
            fakeRoom.record = false;

            List<String> cmd = new ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin", "java").toString()));
            cmd.addAll(List.of(gwJvmArgs.split(" ")));
            cmd.addAll(List.of("--enable-native-access=ALL-UNNAMED", "-cp", System.getProperty("java.class.path"),
                    "bzn.gateway.GatewayMain"));
            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.environment().put("BZN_GW_NATS_URL", natsUrl);
            pb.environment().put("BZN_GW_JWKS_FILE", jwks.toString());
            pb.environment().put("BZN_GW_TRANSPORT", gwTransport);
            // Đo tải: không để giới hạn tần suất hay idle timeout làm sai kết quả.
            pb.environment().put("BZN_GW_RATE_BURST", "1000000");
            pb.environment().put("BZN_GW_RATE_PER_SECOND", "1000000");
            pb.environment().put("BZN_GW_MAX_CONNECTIONS", String.valueOf(connections + 1000));
            pb.environment().put("BZN_GW_IDLE_TIMEOUT_MS", "3600000");
            pb.environment().put("BZN_GW_REQUEST_TIMEOUT_MS", "5000");
            pb.redirectError(ProcessBuilder.Redirect.INHERIT);
            gw = pb.start();
            BufferedReader out = new BufferedReader(new InputStreamReader(gw.getInputStream()));
            PrintWriter in = new PrintWriter(gw.getOutputStream(), true);
            int port = -1;
            String ready = null;
            for (String line; (line = out.readLine()) != null; ) {
                if (line.startsWith("GATEWAY_READY")) {
                    ready = line;
                    port = Integer.parseInt(line.split("port=")[1].split(" ")[0]);
                    break;
                }
            }
            if (port < 0) {
                throw new IllegalStateException("gateway không khởi động");
            }
            System.out.println("LOAD " + ready);

            // Pha 1: mở kết nối.
            clients = new LoadClients(connections, port, keys, rooms, Math.max(2, Runtime.getRuntime().availableProcessors() / 2), 1500);
            long t0 = System.nanoTime();
            for (int i = 0; i < connections; i++) {
                clients.open(i);
                if (i % 10_000 == 9_999) {
                    System.out.println("LOAD opened " + (i + 1) + " ready=" + clients.ready.get() + " failed="
                            + clients.failed.get() + " t=" + (System.nanoTime() - t0) / 1_000_000_000L + "s");
                }
            }
            long deadline = System.nanoTime() + 120_000_000_000L;
            while (clients.ready.get() + clients.failed.get() < connections && System.nanoTime() < deadline) {
                Thread.sleep(50);
            }
            double connectSeconds = (System.nanoTime() - t0) / 1e9;
            int readyCount = clients.ready.get();
            System.out.printf("LOAD connected ready=%d failed=%d in %.1fs%n", readyCount, clients.failed.get(), connectSeconds);
            Thread.sleep(2_000);

            // Pha 2: bắn lệnh với nhịp đều; xoá biểu đồ gateway trước để chỉ đo trong cửa sổ này.
            in.println("reset");
            out.readLine();
            long cpuBefore = gw.toHandle().info().totalCpuDuration().map(d -> d.toNanos()).orElse(0L);
            long total = (long) rate * seconds;
            long start = System.nanoTime();
            long rid = 10;
            int cursor = 0;
            for (long k = 0; k < total; k++) {
                long due = start + k * 1_000_000_000L / rate;
                long now;
                while ((now = System.nanoTime()) < due) {
                    LockSupport.parkNanos(Math.min(due - now, 200_000L));
                }
                for (int tries = 0; tries < 8; tries++) {
                    LoadClients.Conn c = clients.conns[cursor++ % connections];
                    if (c != null && c.isReady) {
                        c.sendCommand(++rid);
                        break;
                    }
                }
            }
            long sendEnd = System.nanoTime();
            long drainDeadline = sendEnd + 10_000_000_000L;
            while (clients.replied.get() + clients.skippedBusy.get() < clients.sent.get() + clients.skippedBusy.get()
                    && clients.replied.get() < clients.sent.get() && System.nanoTime() < drainDeadline) {
                Thread.sleep(20);
            }
            long cpuAfter = gw.toHandle().info().totalCpuDuration().map(d -> d.toNanos()).orElse(0L);
            double elapsed = (sendEnd - start) / 1e9;
            in.println("stats");
            StringBuilder stats = new StringBuilder();
            for (String line; (line = out.readLine()) != null; ) {
                if (line.equals("STATS_END")) {
                    break;
                }
                if (!line.equals("STATS_BEGIN")) {
                    stats.append(line).append('\n');
                }
            }
            long rssKb = rssKb(gw.pid());

            StringBuilder report = new StringBuilder();
            report.append("connections_requested=").append(connections).append('\n')
                    .append("connections_ready=").append(readyCount).append('\n')
                    .append("connections_failed=").append(clients.failed.get()).append('\n')
                    .append(String.format("connect_seconds=%.1f%n", connectSeconds))
                    .append("target_rate=").append(rate).append('\n')
                    .append(String.format("achieved_send_rate=%.0f%n", clients.sent.get() / elapsed))
                    .append("window_seconds=").append(String.format("%.1f", elapsed)).append('\n')
                    .append("commands_sent=").append(clients.sent.get()).append('\n')
                    .append("commands_replied=").append(clients.replied.get()).append('\n')
                    .append("client_skipped_busy=").append(clients.skippedBusy.get()).append('\n')
                    .append("reply_errors=").append(clients.errors.get()).append('\n')
                    .append("client_rtt_p50_us=").append(clients.rtt.quantileNanos(500) / 1000).append('\n')
                    .append("client_rtt_p99_us=").append(clients.rtt.quantileNanos(990) / 1000).append('\n')
                    .append(String.format("gateway_cpu_cores_in_window=%.2f%n", (cpuAfter - cpuBefore) / 1e9 / elapsed))
                    .append("gateway_rss_mb=").append(rssKb / 1024).append('\n')
                    .append(stats);
            System.out.println("LOAD REPORT\n" + report);
            Path reportFile = Path.of(System.getProperty("bzn.load.report", "build/load-report-" + connections + ".txt"));
            Files.createDirectories(reportFile.toAbsolutePath().getParent());
            Files.writeString(reportFile, report.toString());

            org.junit.jupiter.api.Assertions.assertTrue(readyCount >= connections * 0.99,
                    "chưa đủ 99% kết nối: " + readyCount);
            org.junit.jupiter.api.Assertions.assertEquals(0, clients.errors.get(), "có phản hồi lỗi");
            org.junit.jupiter.api.Assertions.assertTrue(clients.replied.get() >= clients.sent.get() * 0.999,
                    "thiếu phản hồi: " + clients.replied.get() + "/" + clients.sent.get());
        } finally {
            if (clients != null) {
                clients.close();
            }
            if (gw != null) {
                gw.destroy();
                gw.waitFor(20, TimeUnit.SECONDS);
                gw.destroyForcibly();
            }
            if (roomConn != null) {
                roomConn.close();
            }
            nats.stop();
        }
    }

    private static long openFileLimit() throws IOException {
        for (String l : Files.readAllLines(Path.of("/proc/self/limits"))) {
            if (l.startsWith("Max open files")) {
                String[] p = l.trim().split("\\s+");
                return Long.parseLong(p[3]);
            }
        }
        return -1;
    }

    private static long rssKb(long pid) throws IOException {
        for (String l : Files.readAllLines(Path.of("/proc/" + pid + "/status"))) {
            if (l.startsWith("VmRSS:")) {
                return Long.parseLong(l.replaceAll("[^0-9]", ""));
            }
        }
        return -1;
    }
}
