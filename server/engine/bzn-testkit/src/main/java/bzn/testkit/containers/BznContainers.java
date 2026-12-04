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
}
