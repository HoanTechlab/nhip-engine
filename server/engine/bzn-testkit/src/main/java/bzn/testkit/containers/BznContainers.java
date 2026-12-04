package bzn.testkit.containers;

import com.github.dockerjava.api.model.ExposedPort;
import com.github.dockerjava.api.model.PortBinding;
import com.github.dockerjava.api.model.Ports;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * Container cho test tích hợp. Port chỉ mở trên 127.0.0.1 (cổng ngẫu nhiên), không mở ra mọi giao diện mạng.
 * Ryuk bị tắt trong Gradle, nên test phải tự dừng container (try-with-resources hoặc @AfterAll).
 */
public final class BznContainers {

    /** Bản PostgreSQL trong ma trận hỗ trợ của CloudNativePG 1.30 (ADR-0012). */
    public static final String POSTGRES_IMAGE = "postgres:18.7";

    private BznContainers() {
    }

    public static PostgreSQLContainer postgres() {
        PostgreSQLContainer c = new PostgreSQLContainer(DockerImageName.parse(POSTGRES_IMAGE));
        c.withLabel("bzn.testcontainers", "true");
        c.withCommand("postgres", "-c", "fsync=off", "-c", "synchronous_commit=off", "-c", "max_connections=200");
        c.withCreateContainerCmdModifier(cmd -> cmd.getHostConfig()
                .withPublishAllPorts(false)
                .withPortBindings(new PortBinding(Ports.Binding.bindIp("127.0.0.1"), ExposedPort.tcp(5432))));
        return c;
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
        c.withLabel("bzn.testcontainers", "true");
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
}
