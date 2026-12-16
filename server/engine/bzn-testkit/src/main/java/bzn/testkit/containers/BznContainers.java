package bzn.testkit.containers;

import com.github.dockerjava.api.model.ExposedPort;
import com.github.dockerjava.api.model.PortBinding;
import com.github.dockerjava.api.model.Ports;
import com.github.dockerjava.api.model.Volume;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.util.List;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * Container cho test tích hợp. Port chỉ mở trên 127.0.0.1 (cổng ngẫu nhiên), không mở ra mọi giao diện mạng.
 * Ryuk bị tắt trong Gradle, nên test phải tự dừng container (try-with-resources hoặc @AfterAll).
 */
public final class BznContainers {

    /** Bản PostgreSQL trong ma trận hỗ trợ của CloudNativePG 1.30 (ADR-0012). */
    public static final String POSTGRES_IMAGE = "postgres:18.7";

    /** Bản NATS trong ma trận hỗ trợ (ADR-0010, ADR-0012). */
    public static final String NATS_IMAGE = "nats:2.15.3-alpine";

    /** TigerBeetle 0.17.9 (7/2026): bản vá mới nhất của 0.17 đủ 7 ngày tuổi ngày 04/12/2026 (S3b). */
    public static final String TIGERBEETLE_IMAGE = "ghcr.io/tigerbeetle/tigerbeetle:0.17.9";
    public static final int TIGERBEETLE_PORT = 3000;

    /** Tạo trong JVM thực sự khởi động container, độc lập với bộ nhớ đệm cấu hình Gradle. */
    public static final String RUN_ID = java.util.UUID.randomUUID().toString();

    private BznContainers() {
    }

    private static void label(GenericContainer<?> container) {
        container.withLabel("bzn.testcontainers", "true");
        container.withLabel("bzn.test.run", RUN_ID);
    }

    public static PostgreSQLContainer postgres() {
        PostgreSQLContainer c = new PostgreSQLContainer(DockerImageName.parse(POSTGRES_IMAGE));
        label(c);
        c.withCommand("postgres", "-c", "fsync=off", "-c", "synchronous_commit=off", "-c", "max_connections=200");
        c.withCreateContainerCmdModifier(cmd -> cmd.getHostConfig()
                .withPublishAllPorts(false)
                .withPortBindings(new PortBinding(Ports.Binding.bindIp("127.0.0.1"), ExposedPort.tcp(5432))));
        return c;
    }

    /** NATS có JetStream (lệnh {@code -js}); lấy địa chỉ bằng {@link #natsUrl}. Port 4222 chỉ bind 127.0.0.1. */
    public static GenericContainer<?> nats() {
        GenericContainer<?> c = new GenericContainer<>(DockerImageName.parse(NATS_IMAGE));
        label(c);
        c.withCommand("-js");
        c.withExposedPorts(4222);
        c.waitingFor(Wait.forLogMessage(".*Server is ready.*", 1));
        c.withCreateContainerCmdModifier(cmd -> cmd.getHostConfig()
                .withPublishAllPorts(false)
                .withPortBindings(new PortBinding(Ports.Binding.bindIp("127.0.0.1"), ExposedPort.tcp(4222))));
        return c;
    }

    /** URL kết nối tới NATS đã khởi động; luôn là 127.0.0.1. */
    public static String natsUrl(GenericContainer<?> nats) {
        return "nats://127.0.0.1:" + nats.getMappedPort(4222);
    }

    /**
     * PostgreSQL ghi bền (fsync và synchronous_commit để mặc định: bật) cho đo tải. Chỉ dùng N lõi để không lấn các
     * dịch vụ khác trên máy dùng chung; dữ liệu nằm trong volume ẩn danh, bị xoá cùng container.
     */
    public static PostgreSQLContainer postgresDurable(int cpus, String sharedBuffers) {
        return postgresForLoad(cpus, sharedBuffers, true);
    }

    /**
     * Như {@link #postgresDurable}, nhưng {@code fsync=false} để đo đối chứng (xem phần trễ do ổ đĩa); commit vẫn chờ
     * ghi WAL (synchronous_commit bật). Không dùng để nghiệm thu.
     */
    public static PostgreSQLContainer postgresForLoad(int cpus, String sharedBuffers, boolean fsync,
                                                     String... extraSettings) {
        PostgreSQLContainer c = new PostgreSQLContainer(DockerImageName.parse(POSTGRES_IMAGE));
        label(c);
        java.util.List<String> args = new java.util.ArrayList<>(java.util.List.of("postgres",
                "-c", "max_connections=300", "-c", "shared_buffers=" + sharedBuffers,
                "-c", "max_wal_size=8GB", "-c", "checkpoint_timeout=15min", "-c", "track_wal_io_timing=on",
                "-c", "fsync=" + (fsync ? "on" : "off")));
        for (String setting : extraSettings) {
            args.add("-c");
            args.add(setting);
        }
        c.withCommand(args.toArray(String[]::new));
        c.withSharedMemorySize(512L * 1024 * 1024);
        // Ghim vào N lõi cuối (cpuset) thay vì hạn mức CFS (--cpus): hạn mức làm cả tiến trình dừng tới chu kỳ sau khi
        // dùng vượt, tạo đuôi trễ giả tới ~100 ms.
        int total = Runtime.getRuntime().availableProcessors();
        String cpuset = Math.max(0, total - cpus) + "-" + (total - 1);
        c.withCreateContainerCmdModifier(cmd -> cmd.getHostConfig()
                .withCpusetCpus(cpuset)
                .withPublishAllPorts(false)
                .withPortBindings(new PortBinding(Ports.Binding.bindIp("127.0.0.1"), ExposedPort.tcp(5432))));
        return c;
    }

    /**
     * TigerBeetle một replica (cluster 0), ghi bền (đọc/ghi trực tiếp O_DIRECT, không dùng {@code --development}). Dữ
     * liệu nằm trong volume ẩn danh, bị xoá cùng container. Ghim vào N lõi cuối như {@link #postgresForLoad}. Cổng chỉ
     * mở trên 127.0.0.1: cổng ngẫu nhiên do Docker cấp, hoặc (khi {@code stableHostPort}) một cổng trống ngẫu nhiên chọn
     * trước để container khởi động lại vẫn giữ cổng.
     * <p>
     * {@code seccomp=unconfined} là bắt buộc: hồ sơ seccomp mặc định của Docker chặn io_uring, TigerBeetle không chạy
     * được nếu thiếu (báo "io_uring is not available"). Không dùng thêm quyền nào khác.
     */
    public static GenericContainer<?> tigerbeetle(int cpus, String cacheGrid, boolean stableHostPort) {
        return tigerbeetle(cpus, cacheGrid, stableHostPort, false);
    }

    /**
     * Như trên; {@code memoryDisk = true} đặt tệp dữ liệu trên tmpfs (RAM) và dùng {@code --development} (tmpfs không hỗ
     * trợ O_DIRECT): chỉ để đo trần của chính TigerBeetle khi ổ đĩa không là nút cổ chai, không phải ghi bền, không dùng
     * để nghiệm thu.
     */
    public static GenericContainer<?> tigerbeetle(int cpus, String cacheGrid, boolean stableHostPort,
                                                  boolean memoryDisk) {
        GenericContainer<?> c = new GenericContainer<>(DockerImageName.parse(TIGERBEETLE_IMAGE));
        label(c);
        String file = "/data/0_0.tigerbeetle";
        // Khởi động lại container giữ nguyên tệp dữ liệu: chỉ format khi chưa có.
        c.withCreateContainerCmdModifier(cmd -> cmd.withEntrypoint("/bin/sh"));
        String dev = memoryDisk ? " --development" : "";
        c.withCommand("-c", "set -e; [ -f " + file + " ] || /tigerbeetle format --cluster=0 --replica=0 "
                + "--replica-count=1" + dev + " " + file + "; exec /tigerbeetle start --addresses=0.0.0.0:"
                + TIGERBEETLE_PORT + " --cache-grid=" + cacheGrid + dev + " " + file);
        c.withExposedPorts(TIGERBEETLE_PORT);
        c.waitingFor(Wait.forLogMessage(".*listening on.*\\n", 1));
        int total = Runtime.getRuntime().availableProcessors();
        String cpuset = Math.max(0, total - cpus) + "-" + (total - 1);
        Ports.Binding binding = stableHostPort
                ? Ports.Binding.bindIpAndPort("127.0.0.1", freeLoopbackPort())
                : Ports.Binding.bindIp("127.0.0.1");
        c.withCreateContainerCmdModifier(cmd -> {
            if (!memoryDisk) {
                cmd.withVolumes(new Volume("/data"));
            }
            cmd.getHostConfig()
                    .withTmpFs(memoryDisk ? java.util.Map.of("/data", "rw,size=3g") : java.util.Map.of())
                    .withCpusetCpus(cpuset)
                    .withSecurityOpts(List.of("seccomp=unconfined"))
                    .withPublishAllPorts(false)
                    .withPortBindings(new PortBinding(binding, ExposedPort.tcp(TIGERBEETLE_PORT)));
        });
        return c;
    }

    private static int freeLoopbackPort() {
        try (ServerSocket s = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            return s.getLocalPort();
        } catch (IOException e) {
            throw new IllegalStateException("no free loopback port", e);
        }
    }
}
