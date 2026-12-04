package bzn.testkit.containers;

import com.github.dockerjava.api.model.ExposedPort;
import com.github.dockerjava.api.model.PortBinding;
import com.github.dockerjava.api.model.Ports;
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

    /** NATS có JetStream (lệnh {@code -js}); lấy địa chỉ bằng {@link #natsUrl}. Port 4222 chỉ bind 127.0.0.1. */
    public static GenericContainer<?> nats() {
        GenericContainer<?> c = new GenericContainer<>(DockerImageName.parse(NATS_IMAGE));
        c.withLabel("bzn.testcontainers", "true");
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
}
